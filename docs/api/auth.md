# 登录相关接口

9 个接口，全部在 `/api/auth` 下。前 7 个免鉴权（登录本身就是为了拿凭证，入口配置是未登录访客也要读的），后 2 个要 token。

```
① POST /api/auth/login/silent     小程序打开就调，能登录就登录
② GET  /api/auth/captcha          发短信前先拿一次性凭证
③ POST /api/auth/sms/send         发验证码
④ POST /api/auth/sms/verify       校验验证码 → 拿 token（或建号）
⑤ POST /api/auth/register/invite  凭注册邀请码建号并登录
⑥ POST /api/auth/login/password   用户名 + 密码（Web 端 / 换设备 / 管理员）
⑦ GET  /api/auth/entry-config     入口配置（公开只读）：当前是否开启示例模式
⑧ GET  /api/auth/me               当前用户（等价于 GET /api/me，保留为兼容入口）
⑨ POST /api/auth/token/refresh    续期：换一张新的 token（滑动过期）
```

**核心设计：`ticket` 串起 ①→③→④（以及 ①→⑤）。** 前端全程不接触 `openid`——openid 一旦由前端传
就可伪造，伪造者能把自己的微信绑到别人账号上。票据有效期 10 分钟（`app.login.ticket-ttl-seconds=600`）。

**三条入口的关系**：微信静默登录是日常路径（点一下就进）；密码是"换了设备 / 微信没绑上"时的备选；
邀请码是"注册没开放时怎么成为用户"。三者最终都签发同一套 token，没有主次之分。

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
| `needPhone` | boolean | `true` = 待激活账号（管理员建的），要验手机号才能进 |
| `needInvite` | boolean | `true` = 这个微信还没有账号（准入只由邀请控制）。前端据此进登录页：默认手机号屏，邀请码是备选 |
| `ticket` | string \| null | 两个 need 为 `true` 时返回，后续 ③④⑤ 必须带；已登录时为 `null` |
| `token` | string \| null | 已登录时返回 |
| `userId` | number \| null | 同 `token`，一起返回或一起为 `null` |

三种情况，**互斥**：

```json
// A. 还没有账号：等一条邀请（邀请码，或管理员按你的手机号发的邀请）
{ "code": 0, "message": "ok",
  "data": { "needPhone": false, "needInvite": true, "ticket": "8f2c...", "token": null, "userId": null } }

// B. 需要手机号（账号是 pending 未激活）
{ "code": 0, "message": "ok",
  "data": { "needPhone": true, "needInvite": false, "ticket": "8f2c...", "token": null, "userId": null } }

// C. 已登录
{ "code": 0, "message": "ok",
  "data": { "needPhone": false, "needInvite": false, "ticket": null, "token": "12.1765...==.abc", "userId": 12 } }
```

> **前端别写 `if (!needPhone) saveSession(...)`**：A 情况下 `needPhone` 也是 `false`，
> 那样会把 `token` 存成 `null`，等于把刚拿到的票据和已有登录态一起清掉——
> 表现是"每次打开都让你输邀请码"。判据只能是 **`token` 有没有值**。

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
       └─ 都不命中 → 建 ticket
            ├─ registration_open = true  → 直接建号（应急开关，生产恒关）→ 发 token
            └─ registration_open = false → needInvite（等邀请：输码，或用被邀请的手机号收短信）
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

| identity(phone) | user.status | 该号有有效邀请 | 结果 |
|---|---|---|---|
| 不存在 | — | 有 | 发（走注册） |
| 不存在 | — | 没有 | 403/`3003 这个手机号还没有被邀请` |
| 存在，`allow_login=false` | 任意 | 任意 | 403/`3004` |
| 存在，`allow_login=true` | `disabled` | 任意 | 403/`3005` |
| 存在，`allow_login=true` | `active` / `pending` | **任意** | 发 |

> **邀请只拦"新建账号"**，绝不拦已存在的账号。把 `if (!有邀请) reject` 写在最前面，
> 会把所有老用户和 `pending` 待激活用户一起挡在门外——这是这条链路最容易写错的一行。
>
> 这里判的是**这个手机号有没有一条可用的注册邀请**（`registration_invite` 里 `channel=phone`、
> `target_value=该号`、没撤没过期还有名额）。手机号是邀请的载体，不是"允许自助注册"的开关：
> 没有邀请的号连验证码都不该收到。真正占名额在 §4 的建号事务里，用 CAS 兜并发。
> **不是** `registration_open`——后者管"静默登录没有账号时直接建号"，默认 `false`（种子数据）。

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
| `bindWechat` | boolean | 否 | 是否把当前微信绑到账号上，**缺省按 `true`**，见下 |

```json
{ "phone": "13800001111", "code": "482913", "ticket": "8f2c...", "bindWechat": true }
```

### `bindWechat`：登录时顺带绑定当前微信

服务端已经有这个微信的 openid——`ticket` 就是 `login/silent` 建的，里面存着它。
所以这里只要一个布尔，**不需要前端再取一次 `wx.login` 的 code**（多一次微信往返、
多一个"取不到 code 就登不进去"的失败分支）。

| 取值 | 行为 |
|---|---|
| `true` / 不传（默认） | 验证码校验通过后，把当前微信绑到这个账号上。**换绑语义**：旧微信失去入口、旧 token 立刻失效 |
| `false` | 纯手机号登录，不动任何绑定关系，也不递增 `token_version`（不踢任何设备） |

三个刻意的决定：

1. **绑定放在验证码校验之后**。放前面等于"验证码都没过的人也能改别的账号的绑定"。
2. **只对老账号生效**。新建账号（D 分支）无论如何都会绑当前微信——不绑它下次打开就再也进不来，
   这一条不能做成开关。所以「用本微信直接进入」这个勾选在注册场景里不生效。
3. **撞号整次失败**（`409/5013`），不静默跳过。静默跳过会让用户以为绑上了，下次打开又回登录页。

> **这里不查 1038**（"必须先有密码才能换绑"）。手机号本身就是这个账号的凭证，
> 换掉微信人还能用手机号进来，不存在 `rebindWechat` 要防的那种永久锁死。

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

| # | identity(phone) | user.status | 该号有有效邀请 | 动作 |
|---|---|---|:--:|---|
| A | 存在，`allow_login=true` | `active` | 任意 | 登录（`bindWechat` 为真时顺带绑定当前微信） |
| B | 存在，`allow_login=true` | `pending` | **任意** | 激活为 `active` → 登录 |
| C | 存在 | `disabled` | 任意 | 403/`3005` |
| D | 不存在 | — | 有 | **建号**（见下），并消费这次邀请 |
| E | 不存在 | — | 没有 | 403/`3003` |
| F | 不存在，但本次 ticket 的 openid 已绑在别的账号上 | — | 任意 | 403/`3006` |

> **D/E 判的是"这个手机号有没有被邀请"，不是任何注册开关。** 准入只由邀请控制，邀请有两种载体：
> 邀请码（输码兑换）与手机号（收短信兑换）。`registration_open` 管的是"静默登录没有账号时
> 直接建号"，一旦用它来管手机号注册，任何微信点开小程序自动就有账号，两种邀请都成了摆设。
> 见 [README](../README.md) 的配置说明与 `08-数据库表设计` §8.11。

### 建号事务（D 分支，单事务）

```
1. INSERT sys_user(username='user_'+8位随机, status='active', register_source='invite')
2. INSERT identity(phone, phone, allow_login=1)
3. INSERT identity(miniapp, appid_openid, allow_login=1)   ← 必须绑
4. INSERT identity(wechat_union, unionid)                 ← unionid 为空则跳过
5. INSERT sys_user_role(user, ROLE_NORMAL)
6. consume 手机号邀请（used_count + 1，CAS）；失败则整笔回滚 ← 见下
```

第 3 条**漏了就是事故**：这个用户下次打开小程序仍然静默登录失败，又要发一次短信——
这是短信成本翻倍的头号原因，且测试账号只登一次几乎发现不了。

第 6 条**放在建号之后**：占名额是 CAS，失败会抛异常、整笔事务回滚，刚建的账号也就不存在了。
顺序反过来（先占名额再建号）则要在建号失败时补偿退回一次，那是自找的分支。
`register_source` 记 `invite` 而不是 `self`：这条路的前提就是这个号被邀请过。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| ticket 过期 | 401 | `2002` |
| 没有可用验证码（含串行重放） | 400 | `1003` |
| 验证码错 | 400 | `1004` |
| 并发双发导致 CAS 失败 | 409 | `5001` |
| 勾了 `bindWechat` 但这个微信已绑其他账号 | 409 | `5013` |
| 各类账号状态 | 403 | `3003` / `3004` / `3005` / `3006` |

> **串行重放和并发双发是两回事**：同一条码连验两次（串行），第二次走"找不到未使用的码" → `400/1003`；
> 只有两个请求同时挤进 CAS 窗口，才会有一个拿到 `409/5001`。写前端断言时别搞反。

## 5. 当前用户

```
GET /api/auth/me
Authorization: Bearer <token>
```

### 响应 `data`

返回 `MeView`（与 `GET /api/me` 完全一致，字段说明见 [me.md](me.md)）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 用户 ID |
| `username` | string | 系统生成，形如 `user_04183321`；可通过 `PUT /api/me` 改一次 |
| `nickname` | string | 建号时置空串 `""`，不是 `null` |
| `status` | string | `active` / `pending` / `disabled` |
| `usernameChangeable` | boolean | 是否还能改用户名（`usernameChangeCount < 1`） |
| `hasPassword` | boolean | 有没有设过密码 |
| `wechatBound` | boolean | 有没有绑微信 |
| `isAdmin` | boolean | 是否 `ROLE_ADMIN`（决定前端画不画管理员专区） |

```json
{ "code": 0, "message": "ok",
  "data": { "id": 12, "username": "user_04183321", "nickname": "", "status": "active",
            "registerSource": "invite", "registeredAt": 1764700000000,
            "usernameChangeCount": 0, "usernameChangeable": true,
            "hasPassword": false, "wechatBound": true, "isAdmin": false } }
```

**不返回**：家庭列表、角色全集、权限点。要"我有哪些家庭、在里面什么角色"就调 `GET /api/families`
（整包返回家庭 + 角色 + 派生的 `writable`）。别指望 `/me` 带上这些：`/me` 回答"我是谁"，
家庭回答"我在哪个家是谁"，一个人可能同时在多个家、角色各不相同，塞进 `/me` 等于每次登录都全量 join
（见 [README](README.md) §7 第 13 条）。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 无 token / 格式错 / 过期 | 401 | `2001` |
| token 有效但用户行不存在（被硬删） | 401 | `2001` |
| token 有效但账号 `disabled`（自助注销 / 后台停用） | 401 | `2001` |
| token 有效但版本号落后（换绑微信之前签发的） | 401 | `2003` |

> **`status='disabled'` 会让已签发的 token 立即失效。** 拦截器每个请求都调一次
> `AuthService.requireActive(claims)`，读到 `disabled` 就抛 `401` + `2001`，前端据此清本地会话回首页。
> 之所以不是 `403`：`403` 的语义是"登录有效但没权限"，页面只会弹一句提示，人还留在原地反复重试。
> 代价是每个请求多一次用户行查询——token 无状态、签发出去撤不回，只能这样把注销变成真动作。
>
> **`2003` 是同一个闸门的另一条分支**：token payload 里签着签发时的
> `sys_user.token_version`，换绑微信会把它 `+1`，旧微信上还留着的那张 token 因此在下个请求即被拒。
> 两条分支共用同一次用户行查询，没有额外开销。前端处理方式与 `2001` 完全一样：清会话回首页。

## 6. 续期

```
POST /api/auth/token/refresh
Authorization: Bearer <token>
```

无请求体。返回与登录成功完全相同的 `LoginResult`（`{ token, userId, needPhone: false, needInvite: false }`）。

**为什么需要它。** token 有效期 7 天且没有刷新机制，到期后只能重新走静默登录，而静默登录认的是
微信 `openid`——**用用户名密码登录、又没绑微信的账号（运维用的管理员号就是）第 8 天起每次打开都要重输密码**，
它没有任何自愈路径。续期把"还在用的人"和"换了设备的人"分开：只要 7 天内打开过一次，登录态就一直续着；
新设备手上没有这张 token，仍然要重新登录。

| 行为 | 说明 |
|---|---|
| 换一张新 token | 到期时间从**续的这一刻**重算（滑动过期）。返回同一张等于什么都没做 |
| 旧 token 不作废 | 续期不是"踢旧票"，那是换绑的语义。旧 token 到期前仍可用（多设备各自续各自的） |
| 版本号取库里的当前值 | 拦截器已经比对过，这里按现值重签。否则一张被换绑作废的旧票能续出新的来 |
| 不写审计、不动 `last_login_at` | 续期不是一次登录，把它记成登录会让"最后登录"变成"最后打开" |

### 错误

| 场景 | HTTP | code | 前端处理 |
|---|---|---|---|
| 无 token / 过期 / 签名不符 | 401 | `2001` | 清会话 → 走静默登录 |
| 账号 `disabled` | 401 | `2001` | 同上 |
| 版本号落后（换绑前签发的） | 401 | `2003` | 同上 |

> 前端只在**冷启动**续一次（`globalData.tokenRenewed` 守着），不是每个请求都续：
> 续期是"把 7 天往后推"，不是"每次调用刷新一次"。网络失败时**保留旧 token 继续用**——
> 它可能还没过期，为了续不上就把人踢下线是最差的选择。

## 7. 密码登录

```
POST /api/auth/login/password
Content-Type: application/json

{ "username": "admin", "password": "Xy7k...", "bindWechatCode": "可选：wx.login 拿到的 code" }
```

给三种场景用：**Web 管理端**、将来接的其他客户端（Kuikly 等）、以及"手机不在身边时用电脑看一眼"。
小程序里它只是备选——正常路径仍是微信静默登录（点一下就进，不用记密码）。

### `bindWechatCode`：登录时顺带绑定当前微信

登录页有一个默认勾选的「绑定当前微信」。勾上时前端先 `wx.login()` 拿 code，随密码一起提交。

- **传了**：密码校验通过之后，把这个微信绑到账号上（语义是**换绑**——之前绑过的微信失去入口），
  并 `token_version + 1`。下次打开小程序静默登录直接命中，不用再输密码。
- **没传**：纯密码登录，不碰任何微信绑定，也不递增版本号。

三条约束：

1. **绑定在密码校验之后执行**。放前面等于"输错密码就能把别人的微信号抢走"。
2. **这个微信已绑在别的账号上 → 整次登录失败 `409/5013`**，不静默跳过。跳过的话用户以为绑上了，
   下次打开又回登录页，而那时他已经记不清自己勾没勾。
3. **因为刚刚验过密码，不需要 `1038`（"必须先设置密码"）那道前置检查**——条件天然满足。

响应与普通密码登录同形（`token` 已按新版本号签发），不需要额外取一次 `/api/me`。

### 响应 `data`

与静默登录的成功分支同形：`{ needPhone: false, needInvite: false, ticket: null, token, userId }`。

### 校验顺序（不可调换）

```
节流检查（同用户名 5 次/5 分钟，同 IP 20 次/1 小时）→ 超限 429/6004
  ↓
按用户名查 password 凭证
  ├─ 查不到（用户名不存在 / 没设过密码）→ 陪跑一次哈希 → 400/1034
  └─ 查到了 → 比密码
       ├─ 不匹配 → 记一次失败 → 400/1034
       └─ 匹配 → allow_login=0 → 403/3004
                  status=disabled → 403/3005
                  status=pending  → 激活后登录
                  其他 → 发 token
                          └─ 带 bindWechatCode？
                                ├─ 否 → 用当前 token_version 签 token
                                └─ 是 → 绑定微信（换绑语义）→ token_version + 1 → 用新版本号签 token
                                        └─ 该微信已属别人 → 409/5013（整次登录失败）
```

三个刻意的选择：

1. **所有失败都报 1034「用户名或密码不正确」**，不区分用户名不存在 / 密码错 / 没设过密码。
   分开报等于给爆破者一个"这个用户名存在"的确认信号。
2. **用户名不存在时也跑一次哈希**（`AuthService` 里的 `dummyCredential`）。
   不跑的话两者差着几十毫秒，响应时间本身就是枚举器，统一文案就白写了。
3. **状态判断放在密码校验之后**。提前判"账号已停用"，等于不用密码就能探到账号状态。

### 密码存储

`sys_user_identity` 里 `provider='password'` 的那一行，`credential` 存 PBKDF2-HMAC-SHA256 哈希：

```
pbkdf2$210000$<盐 hex>$<哈希 hex>
```

- **迭代次数写在串里**：将来调高成本，老密码还能验通，不用全员改密
- `identifier` 存 **userId 的文本形式**，不是用户名。密码属于账号，用户名允许改一次；
  挂在用户名下的话改名就得同步两处，漏一处就是"改名后密码失效"
- 不用 Spring Security 的 `PasswordEncoder`：构建是离线的，加依赖要先解决依赖本身。
  PBKDF2 是 JDK 自带的、OWASP 明确接受的选项

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 用户名或密码不正确（含用户名不存在、没设过密码） | 400 | `1034` |
| 密码登录被停用（`allow_login=0`） | 403 | `3004` |
| 账号已停用 | 403 | `3005` |
| 尝试过于频繁 | 429 | `6004` |
| 勾了绑定，但这个微信已绑其他账号 | 409 | `5013` |
| 勾了绑定，但 `code` 换 openid 失败 | 502 | `9002` |

> **限流是进程内实现**，前提是单实例部署。SQLite + 单机是这个项目的既定形态；
> 将来多实例时这里必须换成 Redis 或库表，否则各实例各算各的，等于没有。
> 另外它**只限速、不锁账号**——锁账号会让攻击者用别人的用户名故意输错把人锁在门外。

## 8. 凭邀请码注册

```
POST /api/auth/register/invite
Content-Type: application/json

{ "code": "ABCD2345", "ticket": "8f2c..." }
```

`ticket` 来自静默登录的 `needInvite` 分支——它记着"这次是哪个微信"，所以注册与绑定微信是同一件事，
不用再让用户点一次授权。

### 执行顺序

```
校验 ticket（过期 → 401/2002）
  ↓
这个 openid 已经建过号？→ 直接登录（重复提交、响应超时重试都会走到这里）
  ↓
建号（register_source=invite）+ 写 miniapp 凭证 + 授 ROLE_NORMAL
  ↓
占用邀请码名额（CAS，失败抛 409/5011 → 整个事务回滚，刚建的账号也就没了）
  ↓
发 token
```

**先建号再占名额**是有意的：名额占用是 CAS，失败会抛异常回滚整个事务，
所以不需要"先占名额再建号、失败补偿"那套。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 邀请码不存在 / 拼错 | 400 | `1031` |
| 邀请码已被用完、已撤销、已过期 | 409 | `5011` |
| ticket 过期 | 401 | `2002` |

## 9. 入口配置（示例模式开关）

```
GET /api/auth/entry-config
```

**公开只读**，不需要 token：这时访客还没有 token，而它要回答的正是"未登录的访客能看什么"。
不依赖微信 `code2session`（静默登录失败时也能读到它），所以单独一个轻接口，不塞进静默登录响应。

```json
{ "code": 0, "message": "ok", "data": { "demoEnabled": true } }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `demoEnabled` | boolean | 是否开启示例模式。取系统配置 `demo_mode_enabled` 的当前值（默认 `false`）；只有管理员能在 `PUT /api/admin/config` 改（权限码 `config.registration.write`），改完立即生效 |

前端判据：`demoEnabled=true` 且静默登录返回 `needInvite` / `needPhone` 时，
**不强制弹登录页**，直接展示只读示例内容（示例数据由客户端内置，不来自后端）；
登录页同时提供「先看示例」入口。`demoEnabled=false` 时保持原来的"去登录页"路径。
示例内容必须明确标注"示例 / 虚构"，且不发送任何真实业务请求。

## 前端接入顺序（照着抄）

```
小程序 onLaunch
  ├─ 本地有 token → 直接带 token 调 /api/me 验证
  │    ├─ 200 → 进首页
  │    └─ 401/2001 → 清 token，走下面
  └─ wx.login() → POST /api/auth/login/silent { code }
       ├─ data.token 有值 → 存 token → 进首页
       ├─ needInvite=true → 存 ticket → 登录页「邀请码」模式
       │     POST /api/auth/register/invite { code, ticket }
       │       ├─ 400/1031 → 提示"邀请码不正确"
       │       ├─ 409/5011 → 弹窗"已被使用或已过期"（重试不会成功）
       │       └─ 200 → 存 token → 进首页
       └─ needPhone=true  → 存 ticket → 登录页「手机号」模式
            登录页：
              1. GET /api/auth/captcha → captchaToken（每次发短信前重新取）
              2. POST /api/auth/sms/send { phone, ticket, captchaToken }
                 ├─ 429/6001 → 显示 message 里的秒数倒计时
                 └─ 403/3003 → 提示"账号未开通"，不给重试按钮
              3. 用户输 6 位码 → POST /api/auth/sms/verify { phone, code, ticket }
                 ├─ 400/1004 → 提示"验证码不正确"，留在页面（5 次后码作废，需重发）
                 └─ 200 → 存 token → 进首页

登录页的第三个入口（备选，随时可切）：
  POST /api/auth/login/password { username, password }
    ├─ 400/1034 → 提示"用户名或密码不正确"（不要按码分支，服务端有意不区分）
    ├─ 429/6004 → 弹窗"尝试次数过多"，别让用户继续点
    └─ 200 → 存 token → 进首页
```

四个前端容易踩的点：

1. **判据是 `token` 有没有值**，不是 `needPhone`。`needInvite` 时 `needPhone` 也是 `false`，
   写 `if (!needPhone) saveSession(...)` 会把 token 存成 null，表现为"每次打开都让你输邀请码"。
2. `ticket` **只在两个 need 为 true 时返回**，且 10 分钟过期。用户在登录页停留太久再点发送 →
   `401/2002`，此时必须重新走静默登录拿新 ticket，**不是重试发短信**。
3. `captchaToken` **一次性**，重发短信必须重新调 `/api/auth/captcha`，复用会拿到 `400/1001`。
4. `403` 不要弹 toast（按 07 §0.5 的约定是"按钮不该渲染"）。只有 `3003` 例外，那个确实要告知用户。
