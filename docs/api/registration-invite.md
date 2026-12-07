# 注册邀请（平台级）

3 个接口，全部在 `/api/admin/registration-invites` 下，**仅管理员**（`ROLE_ADMIN`）。

```
POST   /api/admin/registration-invites             生成一条
GET    /api/admin/registration-invites             列表
DELETE /api/admin/registration-invites/{inviteId}  撤销
```

> **和 [invite.md](invite.md) 是两套东西**，别混：
> 这里管"**谁能成为用户**"（平台准入），那里管"**谁能进这个家庭**"（家庭邀请）。
> 权限主体也不同：这里要 `ROLE_ADMIN`，那里要家庭 owner。
> 合成一个码会让"家庭创建者"和"平台管理员"两个角色混在一起，撤销时也说不清该由谁撤。

## 两种载体，都是邀请

准入只由邀请控制。邀请有两种载体，是同一件事的两把钥匙：

| `channel` | 绑对象 | 对方怎么兑换 | 默认开放 |
|---|---|---|---|
| `code` | 无 | 登录页「输入邀请码」那一屏输 8 位码 | ✅ |
| `phone` | 手机号 | 登录页填这个号 → 收短信 → 直接进（不用输码） | ✅ |
| `email` | 邮箱 | 邮件通道没接 | ❌ |

能不能生成由配置 `registration_invite_channels`（逗号分隔）决定，当前 `code,phone`。
关掉的载体返回 `400/1030`，**不是 404**——接口是存在的，只是暂时不开放，
这个区别决定了运维该改配置还是改代码。

> **手机号不是"允许自助注册"的开关。** 它和邀请码一样，是一条"这个人是被允许进来的"的记录：
> 没有一条可用邀请的手机号，连验证码都发不出去（`403/3003`），建号也进不去（同码）。
> 手机号只是把"谁被邀请了"从一串码换成"一个号码"，兑换时省掉一次手输码。
>
> `email` 为什么不开：邮件通道要单独接（模板、发信域、退信处理），
> 为了"能选"而先接一条链路，是把一个能用两天的功能拖成两周。

多条邀请指向同一个号码时，兑换按 `expire_at` 升序取第一条：先到期的先用掉，
不让先发的那条白挂到过期。`maxUses` 对 `phone` 通常取 1——一个号码只能建一个账号。

## 1. 生成

```
POST /api/admin/registration-invites
Authorization: Bearer <token>
Content-Type: application/json

{ "channel": "code", "ttlHours": 24, "maxUses": 1 }

{ "channel": "phone", "targetValue": "13800001111", "ttlHours": 24, "maxUses": 1 }
```

`channel=phone` 时 `targetValue` 必填且必须是合法手机号——它就是"被邀请的那个号"。
`ttlHours` / `maxUses` 不传用配置默认（24 小时 / 1 次）。`ttlHours` 会被夹到 1–720，`maxUses` 夹到 1–50。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 邀请 ID（撤销时用） |
| `code` | string | 8 位，去掉了 `0O1IL` 这些念不清的字符 |
| `channel` | string | `code` / `phone` / `email` |
| `targetValue` | string \| null | `code` 渠道恒为 `null`——"不绑对象"正是它的语义 |
| `maxUses` / `usedCount` | number | |
| `status` | string | `pending` / `revoked` |
| `expireAt` / `createdAt` | number | UTC 毫秒 |
| `expired` | boolean | 派生值：`expire_at <= now`。**过期不改库** |
| `usable` | boolean | 派生值：`pending` 且未过期且还有名额 |

> 码空间：32^8 ≈ 1.1 万亿，配"一次性 + 24 小时"，爆破不现实。
> 字符集用大小写混排是刻意的：码要能口头念、也要能截图，纯数字 8 位只有 1 亿，太薄。

## 2. 列表

```
GET /api/admin/registration-invites
```

返回裸数组，最多 100 条，按 `createdAt` 倒序。含已撤销和已过期的——管理端要能看见"发过什么"。

## 3. 撤销

```
DELETE /api/admin/registration-invites/{inviteId}
```

无请求体、无响应体。

- 已用完 / 已撤销 / 已过期的再撤 → `409/5011`（重试不会成功，前端别给重试按钮）

## 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是管理员 | 403 | `3007` |
| `channel` 不认识 / 该途径未开放 / 绑定的手机号或邮箱格式不对 | 400 | `1030` |
| 撤销时码已失效或已用完 | 409 | `5011` |

## 首个管理员怎么来

不写死在 SQL 里（密码会进版本库），也不靠人工跑 SQL。启动时若一个管理员都没有，
`AdminBootstrapRunner` 会建一个 `admin` 账号并把**随机密码打到控制台**：

```
============================================================
 已创建管理员账号
   用户名：admin
   密码：  Xy7kM2pQrT9wLn4b
 密码只在这里出现一次，请立刻保存。
 登录后请：① 绑定微信（之后免密登录）② 修改密码
============================================================
```

- 密码 16 位，字符集同样去掉了 `0O1ILl`（要人手抄到另一个设备，可抄性比熵更重要）
- **只在首次启动出现一次**：已有管理员时不再生成，否则日志翻一遍就能拿到一堆有效密码
- **老管理员没有密码时会补一个**：升级路径，不补的话他一重启就登不进来了
- 日志里有明文密码，所以生产环境要把日志文件权限收紧；登录后立刻改密 + 绑微信

> 为什么不再用"一次性激活码"：激活码只能在小程序里用（要靠 `wx.login` 的票据），
> 而管理端要跑在 Web 上。密码是唯一一种"哪个端都能输"的凭证。
