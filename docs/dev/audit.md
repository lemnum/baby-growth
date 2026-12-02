# 内容审核接入（腾讯云 TMS + IMS）

审核在业务里是 `AuditPort`（`application/port`），有两个实现：

| `AUDIT_PROVIDER` | 实现 | 用途 |
|---|---|---|
| `mock`（默认） | `MockAuditClient` | 本地开发与自动化测试。裁决由 `app.audit.mock-verdict` 控制（`pass`/`reject`/`auditing`），三态分支都跑得出来 |
| `tencent` | `TencentAuditClient` | 真审核。文本走 TMS、图片走 IMS |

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

代价要说清楚：**审核服务静默宕机期间，所有内容等于放行**。所以这条日志必须是 ERROR 级别，
监控要盯 `文本审核调用失败` / `图片审核调用失败` 两个关键字。反过来，若哪天要求 fail-closed，
改的是 `TencentAuditClient` 里那几个 `return Result.pending()`，不是调用方。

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

自动化测试全离线（`Tc3SignerTest` 验签名、`TencentAuditClientTest` 验映射与降级），
**没有一条用例会真的调腾讯云**——那需要真密钥和真计费。所以首次接生产密钥时必须人工过一遍：

1. `AUDIT_PROVIDER=tencent` + 真密钥起服务，日志出现「内容审核接入腾讯云 region=... 密钥=AKIDxx***」
2. 发一条正常日记 → 200，`audit_status='pass'`
3. 发一条确定会被拦的内容（如"办证 加微信 xxx"）→ 400/1014，`audit_status='reject'`，日志有 `审核驳回 label=xxx`
4. 传一张正常照片 → 上传成功，日志 `ImageModeration 完成`
5. 故意把 `AUDIT_SECRET_KEY` 改错一位重启 → 启动仍成功（密钥非空），但发日记时日志出现
   `文本审核接口报错 code=AuthFailure.SignatureFailure`，接口返回 200 + `auditing`。
   **这一步是在验证"错了也不会炸"，请务必跑一次**——它是 fail-open 的实证
6. 把 `AUDIT_SECRET_ID` 清空重启 → 启动失败，报 `AUDIT_PROVIDER=tencent 时必须配置 ...`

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
