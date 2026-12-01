# 登录相关接口

5 个接口，全部在 `/api/auth` 下。前 4 个免鉴权（静默登录本身就是为了拿凭证）。

```
① POST /api/auth/login/silent   小程序打开就调，能登录就登录
② GET  /api/auth/captcha         发短信前先拿一次性凭证
③ POST /api/auth/sms/send        发验证码
④ POST /api/auth/sms/verify      校验验证码 → 拿 token（或建号）
⑤ GET  /api/auth/me              当前用户
```

**核心设计：`ticket` 串起 ①→③→④。** 前端全程不接触 `openid`——openid 一旦由前端传就可伪造，
伪造者能把自己的微信绑到别人账号上。票据有效期 10 分钟（`app.login.ticket-ttl-seconds=600`）。

## 1. 静默登录

```
POST /api/auth/login/silent
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `code` | string | 是 | 小程序 `wx.login()` 拿到的 code，一次性，5 分钟内有效 |

```json
{ "code": "0a3Xy1..." }
```

> 本地联调（`app.wechat.mock=true`）用假 code：`mock:openid-abc`（模拟个人主体，无 unionid）
> 或 `mock:openid-abc|unionid-xyz`（用来验证 unionid 补写/比对分支）。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `needPhone` | boolean | `true` = 这个微信还没绑手机号，前端跳登录页；`false` = 已登录 |
| `ticket` | string \| null | `needPhone=true` 时返回，后续 ③④ 必须带；`false` 时为 `null` |
| `token` | string \| null | `needPhone=false` 时返回 |
| `userId` | number \| null | 同 `token`，一起返回或一起为 `null` |

两种情况，字段**互斥**：

```json
// A. 需要手机号（首次进小程序、或账号是 pending 未激活）
{ "code": 0, "message": "ok",
  "data": { "needPhone": true, "ticket": "8f2c...", "token": null, "userId": null } }

// B. 已登录
{ "code": 0, "message": "ok",
  "data": { "needPhone": false, "ticket": null, "token": "12.1765...==.abc", "userId": 12 } }
```

### 判定顺序（不是可以随便调换的 if 顺序）

```
code2session → openid / unionid
  │ openid 为空 → 502/9002
  ├─ identity(miniapp, appid_openid) 命中
  │    ├─ user.status = disabled → 403/3001
  │    ├─ user.status = pending  → needPhone（必须验手机号才能激活，注册开关不拦）
  │    └─ 其他 → 补/比对 unionid → 发 token
  │         └─ unionid 与库里不一致 → 403/3002
  └─ 未命中
       ├─ unionid 非空 且 identity(wechat_union, unionid) 命中
       │    → 补一条 miniapp 凭证指向该 user → 发 token
       └─ 都不命中 → 建 ticket → needPhone
```

两个容易写错、已经写进代码注释的点：

1. **unionid 是"库里没有就补、有才比对"**，不是"必须一致"。个人主体拿不到 unionid（字段为 NULL），
   将来主体升级后第一批用户会全部被判不一致踢出去。
2. **`miniapp` 的 `identifier` 必须拼 appid**（`appid + "_" + openid`），`wechat_union` 的**绝不能拼**
   （拼了就失去跨应用识别能力）。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| code 无效 / 微信侧失败 | 502 | `9002` |
| 凭证命中但账号已停用 | 403 | `3001` |
| 该微信已绑其他账号 | 403 | `3002` |

## 2. 图形验证凭证

```
GET /api/auth/captcha
```

无参数，无鉴权。

```json
{ "code": 0, "message": "ok", "data": { "captchaToken": "3b9f..." } }
```

| 项 | 说明 |
|---|---|
| 有效期 | 5 分钟 |
| 次数 | **一次性**，消费即作废（成功或失败都作废） |
| 存储 | 本期进程内 `Map`，重启即清空；多实例部署必须换 Redis |
| 本期形态 | **只发 token、不画图**——"图形"这一层还没接，但"后端必须校验"这条已经生效 |

> 这一层不是装饰。如果后端不校验，攻击者直接打 `/sms/send`，一夜能烧掉几百块短信费。
> 接滑块/图形服务时**只换 `InMemoryCaptchaService` 一个实现**，接口形状不变。

## 3. 发送验证码

```
POST /api/auth/sms/send
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `phone` | string | 是 | 11 位，`^1[3-9]\d{9}$` |
| `ticket` | string | 是 | ① 返回的票据 |
| `captchaToken` | string | 是 | ② 返回的一次性凭证 |

```json
{ "phone": "13800001111", "ticket": "8f2c...", "captchaToken": "3b9f..." }
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `retryAfterSeconds` | number | 前端重发倒计时，当前 60 |

```json
{ "code": 0, "message": "ok", "data": { "retryAfterSeconds": 60 } }
```

### 执行顺序（不可调换）

```
1. 消费 captchaToken        → 1001
2. 校验 ticket（10 分钟）    → 2002
3. 手机号格式               → 1002
4. 账号分流                 → 3003 / 3004 / 3005
5. 三道频控（查库，不查内存）→ 6001 / 6002 / 6003
6. 生成 6 位码，存 hash     （明文不落库）
7. 调运营商（事务外）        → 9001
8. 写 sms_send_log + 票据置 sms_sent
```

### 账号分流（顺序敏感）

| identity(phone) | user.status | `registration_open` | 结果 |
|---|---|---|---|
| 不存在 | — | `true` | 发（走注册） |
| 不存在 | — | `false` | 403/`3003` |
| 存在，`allow_login=false` | 任意 | 任意 | 403/`3004` |
| 存在，`allow_login=true` | `disabled` | 任意 | 403/`3005` |
| 存在，`allow_login=true` | `active` / `pending` | **任意** | 发 |

> **注册开关只拦"新建账号"**，绝不拦已存在的账号。把 `if (!registration_open) reject` 写在最前面，
> 会把所有老用户和 `pending` 待激活用户一起挡在门外——这是这条链路最容易写错的一行。
>
> 注意：`registration_open` 默认是 `false`（种子数据），**本地首次联调必须先在 `system_config` 里打开**，
> 否则任何新手机号都会拿到 3003。

### 频控（参数全在 `system_config`，改配置不用重启）

| 维度 | 默认阈值 | code |
|---|---|---|
| 同号间隔 | 60 秒 1 条 | `6001`（message 里带秒数） |
| 同号日累计 | 24h ≤ 5 条 | `6002` |
| 同 IP 小时 | 1h ≤ 10 条 | `6003` |

IP 取 `X-Forwarded-For` 第一段，没有则取 `remoteAddr`。**反代必须设置这个头**，否则全站共用一个 IP 额度。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 图形验证过期/已用/为空 | 400 | `1001` |
| ticket 缺失或过期 | 401 | `2002` |
| 手机号格式错 | 400 | `1002` |
| 未开通 / 登录停用 / 账号停用 | 403 | `3003` / `3004` / `3005` |
| 频控 | 429 | `6001` / `6002` / `6003` |
| 短信通道异常 | 500 | `9001` |

## 4. 校验验证码并登录

```
POST /api/auth/sms/verify
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `phone` | string | 是 | 与 ③ 一致 |
| `code` | string | 是 | 6 位数字 |
| `ticket` | string | 是 | ① 返回的票据（同一个 ticket 走完 ③④） |

```json
{ "phone": "13800001111", "code": "482913", "ticket": "8f2c..." }
```

### 响应 `data`

与 ① 的 `LoginResult` **同一个结构**，但这里恒为已登录：

```json
{ "code": 0, "message": "ok",
  "data": { "needPhone": false, "ticket": null, "token": "12.1765...==.abc", "userId": 12 } }
```

前端拿到 `token` 后存本地，后续所有请求带 `Authorization: Bearer <token>`。

### 校验顺序

```
1. 校验 ticket               → 401/2002
2. 取该手机号最新未用未过期码 → 400/1003
3. 比对 hash（失败计数 +1）   → 400/1004；累计 5 次把码置已用
4. CAS 消费码（used_at IS NULL）→ 409/5001
5. identity(phone) 分流 → 登录 / 激活 / 建号
6. touchLogin + 票据置 done → 签发 token
```

### 分流（07 §1.4 的 A–F，顺序必须照这个来）

| # | identity(phone) | user.status | `registration_open` | 动作 |
|---|---|---|:--:|---|
| A | 存在，`allow_login=true` | `active` | 任意 | 登录 |
| B | 存在，`allow_login=true` | `pending` | **任意** | 激活为 `active` → 登录 |
| C | 存在 | `disabled` | 任意 | 403/`3005` |
| D | 不存在 | — | `true` | **建号**（见下） |
| E | 不存在 | — | `false` | 403/`3003` |
| F | 不存在，但本次 ticket 的 openid 已绑在别的账号上 | — | 任意 | 403/`3006` |

### 建号事务（D 分支，单事务）

```
1. INSERT sys_user(username='user_'+8位随机, status='active', register_source='self')
2. INSERT identity(phone, phone, allow_login=1)
3. INSERT identity(miniapp, appid_openid, allow_login=1)   ← 必须绑
4. INSERT identity(wechat_union, unionid)                 ← unionid 为空则跳过
5. INSERT sys_user_role(user, ROLE_NORMAL)
```

第 3 条**漏了就是事故**：这个用户下次打开小程序仍然静默登录失败，又要发一次短信——
这是短信成本翻倍的头号原因，且测试账号只登一次几乎发现不了。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| ticket 过期 | 401 | `2002` |
| 没有可用验证码（含串行重放） | 400 | `1003` |
| 验证码错 | 400 | `1004` |
| 并发双发导致 CAS 失败 | 409 | `5001` |
| 各类账号状态 | 403 | `3003` / `3004` / `3005` / `3006` |

> **串行重放和并发双发是两回事**：同一条码连验两次（串行），第二次走"找不到未使用的码" → `400/1003`；
> 只有两个请求同时挤进 CAS 窗口，才会有一个拿到 `409/5001`。写前端断言时别搞反。

## 5. 当前用户

```
GET /api/auth/me
Authorization: Bearer <token>
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 用户 ID |
| `username` | string | 系统生成，形如 `user_04183321`，可改但本期无接口 |
| `nickname` | string | 本期建号时置空串 `""`，不是 `null` |
| `status` | string | `active` / `pending` / `disabled` |

```json
{ "code": 0, "message": "ok",
  "data": { "id": 12, "username": "user_04183321", "nickname": "", "status": "active" } }
```

**不返回**：家庭列表、角色、权限点。前端需要"我有哪些家庭"时必须再调列表接口——
目前**没有这个接口**（见 [README](README.md) §7 第 4 条），接小程序前要先补。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 无 token / 格式错 / 过期 | 401 | `2001` |
| token 有效但用户行不存在（被硬删） | 401 | `2001` |

> **注意：`status='disabled'` 不会让已签发的 token 失效。** 无状态 token 只校验签名和过期，
> 拦截器也只查用户行是否存在。停用账号在登录入口被拦（`3001`/`3005`），但已经拿到 token 的还能继续调用，
> 最长 7 天（`app.token.ttl-seconds`）。要做"停用立即生效"必须补 `token_version` 或服务端 token 表。
> 前端可以靠 `/api/auth/me` 返回的 `status` 做软拦截（`disabled` 就清 token 跳登录页），但这只是体验层。

## 前端接入顺序（照着抄）

```
小程序 onLaunch
  ├─ 本地有 token → 直接带 token 调 /api/auth/me 验证
  │    ├─ 200 → 进首页
  │    └─ 401/2001 → 清 token，走下面
  └─ wx.login() → POST /api/auth/login/silent { code }
       ├─ needPhone=false → 存 token → 进首页
       └─ needPhone=true  → 存 ticket → 登录页
            登录页：
              1. GET /api/auth/captcha → captchaToken（每次发短信前重新取）
              2. POST /api/auth/sms/send { phone, ticket, captchaToken }
                 ├─ 429/6001 → 显示 message 里的秒数倒计时
                 └─ 403/3003 → 提示"账号未开通"，不给重试按钮
              3. 用户输 6 位码 → POST /api/auth/sms/verify { phone, code, ticket }
                 ├─ 400/1004 → 提示"验证码不正确"，留在页面（5 次后码作废，需重发）
                 └─ 200 → 存 token → 进首页
```

三个前端容易踩的点：

1. `ticket` **只在 `needPhone=true` 时返回**，且 10 分钟过期。用户在登录页停留太久再点发送 →
   `401/2002`，此时必须重新走静默登录拿新 ticket，**不是重试发短信**。
2. `captchaToken` **一次性**，重发短信必须重新调 `/api/auth/captcha`，复用会拿到 `400/1001`。
3. `403` 不要弹 toast（按 07 §0.5 的约定是"按钮不该渲染"）。只有 `3003` 例外，那个确实要告知用户。
