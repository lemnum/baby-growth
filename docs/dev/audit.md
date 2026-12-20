# 内容审核接入（腾讯云 TMS + IMS）

审核在业务里是 `AuditPort`（`application/port`），有两个实现：

| `AUDIT_PROVIDER` | 实现 | 用途 |
|---|---|---|
| `mock`（默认） | `MockAuditClient` | 本地开发与自动化测试。裁决由 `app.audit.mock-verdict` 控制（`pass`/`reject`/`auditing`），三态分支都跑得出来 |
| `tencent` | `TencentAuditClient` | 真审核。文本走 TMS、图片走 IMS，**付费** |
| `wechat` | `WechatAuditClient` | 微信 `msgSecCheck`，**免费**。文本可用，**图片未接入**（§8.4） |

**`mock` + `pass` 就是"关闭审核"**，而它恰好是默认值：所有文本和图片直接通过，只打一条启动 WARN
（`内容审核处于关闭状态`）。这条 WARN 是刻意的——"没审"不该是一个安静的状态，
否则上线几周后才发现的成本比买套餐高得多。开发和内测用这套组合完全够，不需要额外加开关。
真上线要过微信审核（UGC 必须有审核机制），见 §7。

**两个调用点，时序不同**：发日记走 `AuditDispatcher` 异步审（落库后只有作者看得见，
等结论回来再放开）；档案图（头像/背景/封面）上传走 `ProfileImageAudit` **同步审**
（写盘前必须拿到 PASS，没过连 `file_asset` 行都不插、客户端拿不到 `fileId`）。
后者没有"仅作者可见"的中间态——一旦写进 `child.*_file_id` / `family.cover_file_id`
全家人都看到了。`PENDING` 同样拒绝：把"没结论"当通过等于审核从来没生效。
上传接口用 `purpose=profile|diary` 分流，服务端不猜用途——档案图传成 `diary` 等于绕过审核。
因此档案图要求 `AUDIT_PROVIDER=tencent`；`wechat` 的图片实现恒为 PENDING（§8.4），
该 provider 下档案图上传一律报 `400/1049`，`mock` 的 `reject`/`auditing` 档位同理。
不为"一时能用"开一个"没审就放"的口子。

## 1. 用了哪两个接口

| | 文本 | 图片 |
|---|---|---|
| 域名 | `tms.tencentcloudapi.com` | `ims.tencentcloudapi.com` |
| Action | `TextModeration` | `ImageModeration` |
| Version | `2020-12-29` | `2020-12-29` |
| 入参 | `Content`（UTF-8 文本的 Base64，≤10000 字符）、`BizType`、`Type=TEXT` | `FileContent`（图片 Base64，<10MB；上传的原图超限时先压缩成 JPEG 再送，见 §6）、`BizType` |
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
内容保持仅作者可见，落一条 WARN 供抽样。

> **"10 分钟后放行"已经取消了**（2026-12）。那是给微信 `mediaCheckAsync` 回调超时设计的，
> 现在已经没有异步回调链路，代码里也从来没有这个定时任务。现在 `PENDING` 就是一直待审——
> 安全方向，宁可不可见也不误放。堆着的那批由后续补审任务处理（本期未做）。

想真正处理 `Review`，得先有复审台：一张 `audit_review_queue` 表 + 后台页面 + 处置动作，
那是另一个需求，不是换个 provider 就能有的。

### 2.1 审核时机：发布即返回，结论后台回填

发布 / 编辑 / 发评论都是**先落库、再排队、立刻返回**（`AuditDispatcher`，单线程池）。

| 入口 | 接口返回 | 后台做什么 |
|---|---|---|
| 发日记 | `200` + `auditStatus=auditing` | 审标题、正文、每张图，逐段回填 |
| 编辑重提 | 同上 | 只审**变了**的段；未变的分段（含上次 `reject`）保留原结论不重发；图没换不重审；人工通过仅在文本改动 / 新增图片时清回 `none`，纯调图片顺序不重审也不清人工结论 |
| 发评论 | `200` + `comment.auditStatus=auditing` | 审文本，通过变 `normal`、驳回变 `reject` |
| 传图片 | `200`，**不审** | 无（审核在发布那一刻做） |

为什么不在上传时审图：用户在编辑阶段会反复选图删图，上传即审等于为最终没发出去的照片付费；
而且配额会分成两个池子、两个时机，永远说不清"今天还剩几次"。

为什么单线程：SQLite 只有一个写者，并发回填只会和用户请求抢锁；审核本身是外部 HTTP 调用，
多线程只能让我们发得更快，不能让结论出来得更快。队列满（200）时任务被丢弃，内容停在待审——
安全方向。

驳回后用户怎么知道改哪儿：`diary.title_audit_status` / `text_audit_status` /
`file_asset.audit_status` 各记一份，详情接口原样下发，前端据此列出"标题 / 正文 / 第 3 张图"。

**图片只审原图，不审缩略图与预览图。** 三档是服务端用 ffmpeg 从同一张原图转出来的
（见 `docs/api/file.md §5.1`），内容同源——审过原图就等于审过副本。
只有一种情况需要三份都审：副本由客户端压好再上传，那时服务端无法确认副本真是原图的缩小版，
"审的"与"看的"可能是两张图。这里不是那种情况，所以每张图仍然只花一次调用。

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

图片分两种用途，由上传接口的 `purpose` 决定（服务端不猜）：

- `purpose=diary`（默认）：日记配图可以停在待审——落库后只有作者看得见，`PENDING` 照常入库，
  由 `AuditDispatcher` 后台补结论。
- `purpose=profile`：头像/背景/封面存进去全家立刻可见，没有"仅作者可见"的中间态。
  `FileService` 在 `storage.store()` **之前**走 `ProfileImageAudit` 同步审，
  `PENDING` 与 `REJECT` 一样拒绝：接口报错、不写盘、不记 `file_asset` 行、不给 `fileId`。
  所以这条路径下 `TencentAuditClient` 里那几处 `return Result.pending()`（超时/超限）
  会直接让上传失败，而不是放行——这正是"没审过不落盘"的要求。

## 4. 配置

```yaml
app:
  audit:
    provider: tencent            # AUDIT_PROVIDER
    daily-text-limit: 500        # AUDIT_DAILY_TEXT_LIMIT，<=0 不限
    daily-image-limit: 100       # AUDIT_DAILY_IMAGE_LIMIT，<=0 不限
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
- **每日配额是唯一的预算刹车**（`AuditQuota`）。内容安全产品没有
  "用量封顶"功能，后付费日结是调多少算多少、超额不报错只出账单，所以超限只能自己拦。
  **配额决定的是"送不送审"，不是"让不让发"**：超限时内容照常落库、停在待审、
  一次外部 API 都不发。这条改过一次——最早是超限直接 `429/6005` 拒绝发布，
  结果是用户写完一整段内容什么都没存下，代价远大于那点审核费。
  扣减点在**送审之前**（`AuditDispatcher.submitDiary/submitComment`），一次预占整批：
  一条日记 = 标题 1 + 正文 1 + N 张图，整批不够就一条都不审，避免"标题审了、正文没审"的半截状态。
  日界线按东八区，与容器时区无关；重启会清零（内存计数，不为它给 SQLite 加写锁）。
  被打满一天的损失上限约 `500×0.0025 + 100×0.0025 ≈ 1.5 元`。

### 4.1 运行期热开关（不重启）

选型（mock / tencent / wechat）和密钥仍是**启动期**决定，但"审不审"可以在线改：

| `system_config` key | 值域 | 默认 | 作用 |
|---|---|---|---|
| `audit_text_mode` | `enforce` / `off` | `enforce` | 日记标题与正文 |
| `audit_image_mode` | `enforce` / `off` | `enforce` | 日记配图 + 档案图（头像/背景/封面） |

- 改法：管理端 `PUT /api/admin/config`，或直接改 `system_config` 后下一次请求即生效
  （`PolicyAuditPort` 每次审核都读一行，不加缓存）。改完自动写 `config.write` 审计。
- **分域而不是一个总闸**：宝宝照片被 IMS 判成 `Teenager/Minors` 是图片侧的误杀，
  而小程序提审要求 UGC 有内容安全机制（§7）。测试期只关图片、保留文本，两边都不丢。
- `off` 时 `AuditQuota` 仍会预占额度但不发请求（测试量级可忽略）；
  要连额度都不占，得把闸门提到 `AuditDispatcher` / `ProfileImageAudit` 最前面。
- **不回溯**：已经 `reject` 的日记与图片不会因为开关关闭自动恢复，需要作者重新编辑提交。
- fail-safe：库里读到 `null`、空串或任何非 `off` 的值，一律按 `enforce` 处理。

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
| 2026-12-02 | 主账号 / 子账号（uin 已隐去） | **签名通过**（`sts:GetCallerIdentity` 返回该账号 ARN，反证也成立：换错密钥立刻 `AuthFailure.SignatureFailure`）；**TMS/IMS 均返回 `UnauthorizedOperation.Unauthorized`**——服务未开通，两条审核都落 `PENDING`，发布返回 200 + `auditing`。5.2 的 1–3 步无法执行，待开通后补 |

这次实测的收获不在"审核可用"，而在两件更要紧的事：`Tc3Signer` 与 `TencentCloudApi`
在真实网关上被接受了（此前只有官方向量与 Python 基线），以及**服务不可用时用户流程确实没被拖垮**
——这两条恰好是离线测试覆盖不到、也最容易在上线首日翻车的地方。

## 6. 已知盲区

- **单张图片 Base64 后超过 10MB（原图约 7.5MB）**：`TencentAuditClient` 会先用
  `FfmpegAuditImageShrinker` 把图缩成 JPEG（长边 1920/q3 起，逐档降到 1280/960）再送审，
  目标原始字节 ≤ 7.5MB（`AUDIT_IMAGE_MAX_RAW_BYTES`）。只有压缩失败（ffmpeg 不可用、
  图片损坏、三档后仍超）才回到 `PENDING` 放行并记 ERROR。注意审核看到的是压缩图
  （内容语义不变，但极小字的 OCR 识别会弱于原图）；存 COS 用 `FileUrl`（30MB 上限）
  的方案仍可作后续优化。档案图上传同步审核同样走这条压缩兜底。
- **切段会漏跨段违规**：TMS 单次上限 10000 字符，超过就切段分别送审，
  违规点若正好被切在句子中间可能漏。当前调用方限死标题 60 + 正文 2000，永远是单段。
- **native 镜像未验证**：镜像只在 `AUDIT_PROVIDER=mock` 下编过。条件装配的 Bean
  在 AOT 阶段不满足条件就不会被分析，切到 `tencent` 跑 `nativeCompile` 可能缺 hints
  （`java.net.http` 与 `tools.jackson.databind` 的树模型），要重新编一次并补 hints。
- **服务端不做频率控制**：一个用户短时间内连发多条会按条计费。限频目前靠
  `diary.post` 开关 + 前端节流，真要防刷得在网关或 `IdempotencyStore` 附近加计数器。

## 7. 免费方案：微信自家的内容安全接口

腾讯云 TMS/IMS 是按量付费的。如果目标只是"能过审、内容有人管"，微信自己提供了免费的
`security.msgSecCheck`（文本，同步）与 `security.mediaCheckAsync`（图片，异步）。

**这已经不是"未实现"了**：`AUDIT_PROVIDER=wechat` 已接好文本那一半，见 §8。
图片那一半没做，原因不是偷懒——微信的图片审核只有异步接口，且要求图片有公网可下载的 URL，
与"先审后存"直接冲突，详见 §8.4。

另外记住：**UGC 小程序提审必须接内容安全接口**，不接会以"平台内容存在风险"驳回。
这不是"要不要审"的选择题，只是"用哪个实现"的选择题。

## 8. 微信小程序内容安全（免费）

`AUDIT_PROVIDER=wechat`。选它的理由只有两条：**免费**，且它是 UGC 小程序提审时微信认的
那个机制。代价是图片那一环做不了（§8.4）。

配额：上线后文本 4000 次/分、200 万次/日；**未上架**的小程序只有 **100 次/天**——
内测够用，但别拿它压测，超了是 `45009`。

### 8.1 文本：`security.msgSecCheck` v2（已实现）

```
POST https://api.weixin.qq.com/wxa/msg_sec_check?access_token=ACCESS_TOKEN
{ "openid": "...", "scene": 4, "version": 2, "content": "明文文本" }
→ { "errcode": 0, "result": { "suggest": "pass|review|risky", "label": 100 }, "trace_id": "..." }
```

**与腾讯云 TMS 的三处不同，照着上一个实现抄必挂**：

| | 腾讯云 TMS | 微信 msgSecCheck |
|---|---|---|
| 文本编码 | Base64 | **明文** |
| 单次上限 | 10000 字 | **2500 字** |
| 鉴权 | 每次请求自己签 TC3 | 先换 `access_token`，再拼在 query 上 |
| 身份 | 不需要 | **必须带 openid**，且用户近两小时访问过小程序 |

`version` 要显式传 2：1.0 与 2.0 的判定口径不同，不传会随历史版本漂移。

### 8.2 `access_token` 用 `stable_token` 换

```
POST https://api.weixin.qq.com/cgi-bin/stable_token
{ "grant_type": "client_credential", "appid": "...", "secret": "...", "force_refresh": false }
```

老接口 `cgi-bin/token` 每调一次就让上一个 token 失效：两个实例同时刷新会互相顶掉，
表现为**随机** `40001 invalid credential`，越并发越频繁。`stable_token` +
`force_refresh=false` 返回同一个有效 token，多实例各自持有也不冲突。

这一条不能用加锁代替——进程内的锁管不了另一个实例。缓存提前 5 分钟换（7200 秒里取 300），
避免"取出时有效、送达时过期"。

### 8.3 openid 从哪来

登录时已经存进 `sys_user_identity`：`provider='miniapp'`、`identifier='{appid}_{openid}'`。
`AuditSubjectResolver` 按当前 `app.wechat.appid` 切前缀取出。

**取不到时落 `PENDING`，不能当通过**。手机号注册/后台建的账号没有小程序身份，这是正常状态；
但把"调不通"翻译成"通过"，就等于审核从来没生效——而这在业务层看起来完全正常
（发布 200、内容可见）。这类静默失效是本系统最需要防的故障形态。

### 8.4 图片：没有接入，这是已知缺口

微信的图片审核只有一个异步接口 `security.mediaCheckAsync`：

```
POST https://api.weixin.qq.com/wxa/media_check_async?access_token=...
{ "media_url": "https://...（公网可下载）", "media_type": 2, "version": 2, "scene": 4, "openid": "..." }
→ { "errcode": 0, "trace_id": "..." }        # 只是"任务已接收"
```

结果不返回给调用方，而是**30 分钟内推送到"消息推送"配置的回调地址**
（`Event=wxa_media_check`，带 `trace_id` 与 `result.suggest`）。

两条硬约束与现有设计直接冲突：

1. **`media_url` 必须公网可下载**，检测服务器没有小程序的登录态；
2. **结果只能靠回调拿到**。

而我们做的是"先审后存"：上传时文件还没落库、没有 id、也没有公网 URL。旧版同步接口
`imgSecCheck` 已被官方下线（社区 2025-10 答复"已不可用"，文档页 404），没有同步替代。

现在的行为：`judgeImage` 一律返回 `PENDING` → 上传按通过放行，并在**第一条**记一条 ERROR
（`图片审核未接入…图片实际未被检测`）。**这意味着图片是裸奔的，上架前必须补。**

补齐要动五处，工作量明显大于文本：

1. 一个公网可达的图片地址（`app.file.public-base-url` 指向本服务，或改用 COS）；
2. `file_asset` 加 `audit_status` / `audit_trace_id` / `audited_at`（迁移脚本从 08 生成）；
3. 上传落库后异步提交 `mediaCheckAsync`，把 `trace_id` 写回那一行；
4. 回调接口 `/api/wechat/events`：先按 `sha1(sort(token, timestamp, nonce))` 验签，
   再按 `trace_id` 回填；`errcode=-1008` 表示微信拉不到图（多半是公网地址不对，
   **不会报错，只会永远 pending**，这是最容易卡住的一步）；
5. 引用未通过图片的日记，在图片 `pass` 之前不对家人可见——`diary.audit_status` 与图片状态
   需要合并判定，不能各看各的；
6. 超时兜底：30 分钟没等到回调的任务要有个终态，否则永远卡在待审。

想一步到位就用 `AUDIT_PROVIDER=tencent`：图片是同步的，代价是按量付费。

### 8.5 配置

```yaml
app:
  wechat:
    appid:  ${WECHAT_APPID}      # 与登录共用，只有一个真相
    secret: ${WECHAT_SECRET}     # 小程序 AppSecret，审核换 token 用
  audit:
    provider: wechat             # AUDIT_PROVIDER
    wechat:
      scene: 4                   # 1 资料 / 2 评论 / 3 论坛 / 4 社交日志（日记取 4）
      timeout-ms: 3000
```

- 两个密钥缺一个就**启动失败**，不留到第一次发日记——否则体验版一切"正常"（全部 fail-open）。
- `scene` 填错会被拒成 `40129`；它影响判定严格程度，不是随便填的。
- AppSecret 泄露等于小程序身份被接管。它与腾讯云子账号密钥是两套东西，别混。

### 8.6 与腾讯云怎么选

| | 微信 `wechat` | 腾讯云 `tencent` |
|---|---|---|
| 费用 | 免费 | 按调用次数买套餐包 |
| 文本 | 同步 | 同步 |
| 图片 | **异步、需公网 URL + 回调** | 同步 |
| 判定明细 | `label` 数字码、无 `Score` | `Label`/`SubLabel`/`Score`，可直接抽样 |
| 额外依赖 | 小程序 AppSecret、消息推送回调 | 子账号密钥 |
| 适合 | 先上线、成本敏感 | 要图片、要更细的判定信息 |

建议：先用 `wechat` 过审上线（文本立即可用），图片那一环补齐或直接换 `tencent`。
两者不能混用——一个进程只有一个 `AuditPort`。

### 8.7 实测（2026-12-02）

`WechatAuditWiringE2ETest` 用假 appid 起真容器，4 个用例全绿：

- 装配到 `WechatAuditClient`；
- 登录写入的 `miniapp` 身份能按 `app.wechat.appid` 切成 openid（这条防的是"两边 appid 不一致
  → 永远缺 openid → 永远待审"的静默退化）；
- 真调到微信服务器，拿到 `errcode=40013 invalid appid` → 落 `PENDING` → 发布 200 + `auditing`；
- 图片上传照常成功（缺口不影响上传）。

**没做到**：真实 openid 的端到端（需要真 AppID/AppSecret + 一个近两小时访问过小程序的用户），
以及真 `risky` 样本的驳回验证。这两条要等真机联调，见 §8.1 的契约自行核对。
