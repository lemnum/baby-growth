# 内容审核接入（腾讯云 TMS + IMS）

审核在业务里是 `AuditPort`（`application/port`），有两个实现：

| `AUDIT_PROVIDER` | 实现 | 用途 |
|---|---|---|
| `mock`（默认） | `MockAuditClient` | 本地开发与自动化测试。裁决由 `app.audit.mock-verdict` 控制（`pass`/`reject`/`auditing`），三态分支都跑得出来 |
| `tencent` | `TencentAuditClient` | 真审核。文本走 TMS、图片走 IMS，**付费** |

**`mock` + `pass` 就是"关闭审核"**，而它恰好是默认值：所有文本和图片直接通过，只打一条启动 WARN
（`内容审核处于关闭状态`）。这条 WARN 是刻意的——"没审"不该是一个安静的状态，
否则上线几周后才发现的成本比买套餐高得多。开发和内测用这套组合完全够，不需要额外加开关。
真上线要过微信审核（UGC 必须有审核机制），见 §7。

## 1. 用了哪两个接口

| | 文本 | 图片 |
|---|---|---|
| 域名 | `tms.tencentcloudapi.com` | `ims.tencentcloudapi.com` |
| Action | `TextModeration` | `ImageModeration` |
| Version | `2020-12-29` | `2020-12-29` |
| 入参 | `Content`（UTF-8 文本的 Base64，≤10000 字符）、`BizType`、`Type=TEXT` | `FileContent`（原图 Base64，<10MB）、`BizType` |
| 出参关键字段 | `Suggestion` / `Label` / `SubLabel` / `Score` / `RequestId` | 同左 |

两者都是**同步**接口，也是**收费**接口（按调用次数，控制台有套餐包）。默认限流 1000 QPS，
本产品量级碰不到。

### 为什么自己签而不用官方 SDK

官方 Java SDK 是个 10MB+ 的包（还带 okhttp），只为两个接口不划算。TC3-HMAC-SHA256
是多年不变的稳定契约，`Tc3Signer` 60 行就够，而且**可以用官方文档的示例向量做单元测试**
（`Tc3SignerTest` 把规范请求串、它的 SHA256、作用域日期逐字比对）——引 SDK 反而没有这种锚点。

两个必须记住的坑：

1. 派生密钥的日期取 **UTC+0**。用东八区的话凌晨 0–8 点会多算一天，表现为"白天能调通、凌晨必失败"。
2. 时间戳与服务器相差超过 5 分钟直接被拒（`AuthFailure.SignatureExpire`）。

签名里只有 `content-type` / `host` / `x-tc-action` 三个头参与，别把 `X-TC-Timestamp` 之类漏了或多了。

## 2. `Suggestion` 怎么变成三态

| 云端 | 本系统 | 依据 |
|---|---|---|
| `Pass` | `PASS` | 直译，内容对家人可见 |
| `Block` | `REJECT` | 直译。记录保留、仅作者可见、可改写重提（`400/1014`） |
| `Review` | `PENDING` | **没有人工复审队列**，见下 |
| 未知 / 空 | `PENDING` | 不认识的值不能当通过 |

`Review` 落不了地：本产品没有运营复审台。判 `REJECT` 是拿模型的边界判断冤枉用户
（还说不清改哪儿），判 `PASS` 等于把该拦的也放过去。`PENDING` 才是它的本意——"还没结论"：
内容保持仅作者可见，落一条 WARN 供抽样，再由 07 §3.4 的超时任务在 10 分钟后放行。

想真正处理 `Review`，得先有复审台：一张 `audit_review_queue` 表 + 后台页面 + 处置动作，
那是另一个需求，不是换个 provider 就能有的。

## 3. 失败一律 fail-open，这是取舍不是疏忽

网络超时、5xx、密钥无权、响应解析不了 → 全部 `PENDING` + `log.error`。

理由与 07 §3.4 一致：家庭私密场景（内容不公开、只有家人可见），宁可放过一条未审内容，
也不能让用户的内容因为第三方抖动而永久卡住或被无理由驳回。

代价要说清楚：**审核服务静默宕机期间，所有内容等于放行**。所以这条日志必须是 ERROR 级别。

监控要盯**两类**关键字，只配一个会漏：

| 关键字 | 覆盖什么 | 漏了会怎样 |
|---|---|---|
| `审核调用失败` | 网络超时、非 200、连接被拒 | 第三方抖动没人知道 |
| `审核接口报错` | HTTP 200 但 `Response.Error` 非空：密钥错、服务未开通、超限、图片解码失败 | **这次踩的就是它**——服务从未开通也能"正常发布"几周不被发现 |

两者都在 `TencentAuditClient` 里，日志带 `code=` 与一句可操作提示（见 §5.0 的表）。
`Result.pending()` 本身不区分来源，所以别指望在业务层捞。

反过来，若哪天要求 fail-closed，改的是 `TencentAuditClient` 里那几个 `return Result.pending()`，不是调用方。

图片还有一层：上传接口没有"待审"返回态，`PENDING` 会被 `FileService` 按通过处理并打 WARN，
即图片审核失败时图片照常入库。

## 4. 配置

```yaml
app:
  audit:
    provider: tencent            # AUDIT_PROVIDER
    tencent:
      secret-id:  ...            # AUDIT_SECRET_ID
      secret-key: ...            # AUDIT_SECRET_KEY
      region: ap-guangzhou       # AUDIT_REGION
      biz-type:                  # AUDIT_BIZ_TYPE，留空用服务端默认策略
      image-biz-type:            # AUDIT_IMAGE_BIZ_TYPE
      timeout-ms: 3000           # AUDIT_TIMEOUT_MS，文本同步等 3 秒（07 §3.3）
      image-timeout-ms: 5000     # AUDIT_IMAGE_TIMEOUT_MS，图片还要 OCR + 截帧
```

几条约定：

- **密钥用子账号**，只授 `QcloudTMSFullAccess` / `QcloudIMSFullAccess`，别图省事用主账号。
- **密钥缺失时启动直接失败**（`IllegalStateException`），不留到第一次发日记才暴露。
  否则体验版一切正常（全部 fail-open 放行），上线后才发现审核从没生效过。
- 密钥只打前 6 位进日志，够在控制台比对是哪把 key。
- `BizType` 要在内容安全控制台先建策略；留空则用 `TencentCloudDefault`。

## 5. 上线冒烟清单

### 5.0 先确认服务已开通（否则后面每一步都是假的）

`TencentAuditClient` 在服务未开通时的表现**看起来像成功了**：接口 200、日记照常发布、
只是内容停在"审核中"。所以接真密钥的第一件事不是发日记，是看这行日志有没有 `ERROR`。

| 拿到的错误码 | 含义 | 怎么修 |
|---|---|---|
| `UnauthorizedOperation.Unauthorized`（"未开通权限/无有效套餐包/账号已欠费"） | **账号级**：内容安全服务没开通，或套餐包为空 | 控制台 →「内容安全」（`cloud.tencent.com/product/tms` / `.../ims`）开通 TMS 与 IMS 并购买套餐包。新账号通常有 3000 条文本免费试用包（15 天），图片套餐包另算。账户余额需 > 0 |
| `UnauthorizedOperation.CamNoAuth` | **子账号级**：服务是开着的，但这个子账号没有 CAM 策略 | 给子账号附加 `QcloudTMSFullAccess` / `QcloudIMSFullAccess`。**不要**去买套餐 |
| `AuthFailure.SignatureFailure` | 密钥错、被禁用，或本机时钟偏 >5 分钟 | 核对 `AUDIT_SECRET_ID` / `AUDIT_SECRET_KEY`；`date -u` 对时 |

这三条在代码里已经各自有可操作提示（`TencentAuditClient.hint()`），日志会直接告诉你该找谁。
`UnauthorizedOperation.Unauthorized` 与 `UnauthorizedOperation.CamNoAuth` 长得像但修法相反，
别混。

### 5.1 能自动跑的部分

```bash
TENCENT_AUDIT_LIVE=1 \
TENCENT_AUDIT_SECRET_ID=AKID... \
TENCENT_AUDIT_SECRET_KEY=... \
./gradlew :server:bootstrap:test --tests "*TencentAuditLiveE2ETest*" --offline --no-daemon
```

`TencentAuditLiveE2ETest`（默认跳过，只在 `TENCENT_AUDIT_LIVE=1` 时执行）验证三件事：

1. **凭据与签名在真实服务上可用**——用 `sts:GetCallerIdentity` 自证。它是免费接口，
   不需要开通任何套餐，能把"签名对不对"和"套餐买没买"干净地分开。
   **这条失败说明代码有问题，后面两条失败说明账号有问题**，先分清再动手。
2. 文本审核调用得通，且失败绝不变成 `REJECT`。
3. 审核不可用时发布仍 200、日记落库、`audit_status` 与接口返回一致。

`--no-daemon` 不能省：Gradle 测试进程的环境变量继承自构建进程，复用的 daemon 是上次启动时
抓的 env，会表现为"密钥明明 export 了却报缺密钥"。

### 5.2 只能人工看的部分

自动化能证明"没坏"，证明不了"判得准"。以下仍需人眼过一遍：

1. 发一条正常日记 → 200，`audit_status='pass'`
2. 发一条确定会被拦的内容（如"办证 加微信 xxx"）→ 400/1014，`audit_status='reject'`，
   日志有 `审核驳回 label=xxx`
3. 传一张正常照片 → 上传成功，日志 `ImageModeration 完成`
4. **故意把 `AUDIT_SECRET_KEY` 改错一位重启** → 启动仍成功（密钥非空），发日记时日志出现
   `code=AuthFailure.SignatureFailure`，接口 200 + `auditing`。这是 fail-open 的实证，务必跑
5. 把 `AUDIT_SECRET_ID` 清空重启 → 启动失败，报 `AUDIT_PROVIDER=tencent 时必须配置 ...`

### 5.3 实测记录

| 日期 | 账号 | 结果 |
|---|---|---|
| 2026-12-02 | 主账号 `100014271630` / 子账号 `solxlxx`（uin `100055927208`） | **签名通过**（`sts:GetCallerIdentity` 返回该账号 ARN，反证也成立：换错密钥立刻 `AuthFailure.SignatureFailure`）；**TMS/IMS 均返回 `UnauthorizedOperation.Unauthorized`**——服务未开通，两条审核都落 `PENDING`，发布返回 200 + `auditing`。5.2 的 1–3 步无法执行，待开通后补 |

这次实测的收获不在"审核可用"，而在两件更要紧的事：`Tc3Signer` 与 `TencentCloudApi`
在真实网关上被接受了（此前只有官方向量与 Python 基线），以及**服务不可用时用户流程确实没被拖垮**
——这两条恰好是离线测试覆盖不到、也最容易在上线首日翻车的地方。

## 6. 已知盲区

- **单张图片 Base64 后超过 10MB（原图约 7.5MB）送不出去**，直接按 `PENDING` 放行并记 ERROR。
  手机直出 JPG 大多 2–5MB，超的是 HEIC 原图或截图拼接长图。要治得在客户端压缩、
  或把图片先传 COS 再用 `FileUrl`（30MB 上限）。
- **切段会漏跨段违规**：TMS 单次上限 10000 字符，超过就切段分别送审，
  违规点若正好被切在句子中间可能漏。当前调用方限死标题 60 + 正文 2000，永远是单段。
- **native 镜像未验证**：镜像只在 `AUDIT_PROVIDER=mock` 下编过。条件装配的 Bean
  在 AOT 阶段不满足条件就不会被分析，切到 `tencent` 跑 `nativeCompile` 可能缺 hints
  （`java.net.http` 与 `tools.jackson.databind` 的树模型），要重新编一次并补 hints。
- **服务端不做频率控制**：一个用户短时间内连发多条会按条计费。限频目前靠
  `diary.post` 开关 + 前端节流，真要防刷得在网关或 `IdempotencyStore` 附近加计数器。

## 7. 不想付腾讯云的钱：微信自家接口（免费，未实现）

腾讯云 TMS/IMS 是付费产品（按调用次数买套餐包，新账号通常有 3000 条文本试用包、15 天）。
如果目标只是"小程序能过审、内容有人管"，微信自己提供了免费替代：

| | 文本 | 图片 |
|---|---|---|
| 接口 | `security.msgSecCheck` | `security.mediaCheckAsync` |
| 形态 | **同步**，一次往返拿结论 | **异步**，提交后由微信推送结果 |
| 计费 | 免费 | 免费 |
| 配额 | 4000 次/分、200 万次/日 | 2000 次/分、20 万次/日 |

两件事要说清楚：

1. **UGC 小程序提审必接**。凡用户能发文本/传图的，没接内容安全接口会以"平台内容存在风险"
   驳回。所以这不是"要不要审"的选择题，是上架的前置条件——只是可以有免费的实现。
2. **接法是加一个 `AuditPort` 实现，不是改调用方**。文本可同步（`msg_sec_check` v2 要
   `openid` + `scene`，`openid` 在 `sys_user` 里有）；图片只能异步，结果要经消息推送回调回来再
   回填 `audit_status`——现有的 `PENDING` 三态 + 07 §3.4 的 10 分钟超时放行正好接得上，
   不需要为此改表。

两者不冲突：可以先用微信免费接口跑通上线，量大了再切腾讯云（判得更准、有 `Label`/`Score`
可直接抽样）。差别在图片那条：微信是异步，腾讯云是同步，`AuditPort` 的三态把这两种都容得下。
