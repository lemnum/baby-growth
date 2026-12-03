# 「我的」：账号资料与凭证

4 个接口，全部在 `/api/me` 下，都要 token。

```
GET  /api/me               读资料
PUT  /api/me               改用户名 / 昵称（只传要改的）
PUT  /api/me/password      设置或修改密码
POST /api/me/bind-wechat   绑定微信（之后免密登录）
```

三个写接口返回的都是**最新的 `MeView`**，不是空响应——改完之后 `hasPassword` / `wechatBound`
会变，前端拿返回值直接重绘，不必再补一次 GET。

> `GET /api/auth/me` 是同一个东西的旧路径，保留为兼容入口（老测试和旧前端在用），行为完全一致。

## 为什么这一页必须存在

不是"看看我是谁"的装饰页，它解决两个具体的洞：

1. **用户名要能看到**。注册时它是自动生成的（`user_` + 8 位数字），而家庭邀请按用户名定向。
   看不到就没法念给家人，也就没法被邀请进来——这是邀请链路的必要一环，不是锦上添花。
2. **要能补一条腿**。微信注册的人没密码，密码注册的人没绑微信。
   **两个都没有 = 换设备就再也进不来**，而这个项目没有任何找回手段（没接短信通道）。

## 1. 读资料

```
GET /api/me
Authorization: Bearer <token>
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 用户 ID |
| `username` | string | 4–20 位小写字母/数字/下划线 |
| `nickname` | string | 空串表示未设置（不是 `null`） |
| `status` | string | `active` / `pending` / `disabled` |
| `registerSource` | string | `self`（自助）/ `invite`（邀请码）/ `admin`（管理员建） |
| `registeredAt` | number | UTC 毫秒 |
| `usernameChangeCount` | number | 改过几次（≥1 不能再改） |
| `usernameChangeable` | boolean | 派生值：`usernameChangeCount < 1` |
| `hasPassword` | boolean | 有没有设过密码 |
| `wechatBound` | boolean | 有没有绑微信（`miniapp` 或 `wechat_union` 凭证） |

```json
{ "code": 0, "message": "ok",
  "data": { "id": 12, "username": "duoduo_mama", "nickname": "朵朵妈",
            "status": "active", "registerSource": "invite",
            "registeredAt": 1764700000000,
            "usernameChangeCount": 0, "usernameChangeable": true,
            "hasPassword": true, "wechatBound": true } }
```

> `hasPassword` 与 `wechatBound` 是**一对逃生通道的指示器**，两个都为 `false` 时页面必须提示
> "换设备就进不来了"。前端不要自己推——凭证存在性只有服务端知道。

## 2. 改资料

```
PUT /api/me
Authorization: Bearer <token>
Content-Type: application/json

{ "username": "duoduo_mama" }     // 只改用户名
{ "nickname": "朵朵妈" }           // 只改昵称
```

两个字段都可选，`null` / 不传表示"这次不动"。用 PUT 而不是 PATCH，是因为前端只有两个独立入口
（改用户名、改昵称），各自只提交自己那一项；要求整包提交会把"改昵称"变成"顺带把用户名也提交一遍"。

### 用户名规则

- 4–20 位，**只能小写字母、数字、下划线**（大写不允许：用户名是标识，大小写混排会让"找错人"）
- 提交时会 `trim()` + 转小写
- **只能改一次**。CAS 写在 SQL 里（`username_change_count = 0`），两个端同时点保存也不会改两次

### 昵称规则

- 最多 20 个字，`trim()` 后存

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 用户名格式不对 | 400 | `1032` |
| 昵称超过 20 字 | 400 | `1033` |
| 用户名已被占用 | 409 | `5012` |
| 用户名已经改过一次 | 403 | `3016` |

## 3. 设置 / 修改密码

```
PUT /api/me/password
Authorization: Bearer <token>
Content-Type: application/json

{ "oldPassword": "Old12345", "newPassword": "New12345" }
```

- **没设过密码**（微信注册的账号）→ `oldPassword` 传 `null` 或不传，直接设
- **已经设过** → 必须带对的 `oldPassword`，否则 `400/1035`

> 为什么必须校验旧密码：否则拿到别人登录态的人可以直接改密，把真正的所有者锁在外面。
> 这是这个接口唯一的防线，不能省。

### 密码规则

| 规则 | 说明 |
|---|---|
| 长度 8–64 | |
| 不能全是数字 | `12345678` 这类挡掉 |
| 不能是常见弱密码 | `password` / `admin123` / `qwertyui` 等 |
| 不能等于用户名 | 等于没设，而且最容易被猜到 |

**不强制大小写 + 符号组合**：那只会让人写 `Password1!` 然后贴在显示器上。挡掉"一眼可猜"的，
剩下的靠长度和登录限流。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 原密码不正确 | 400 | `1035` |
| 新密码不符合规则 | 400 | `1036` |

## 4. 绑定微信

```
POST /api/me/bind-wechat
Authorization: Bearer <token>
Content-Type: application/json

{ "code": "wx.login 拿到的临时 code" }
```

绑完之后，**这个微信号打开小程序直接进入本账号**，不用再输密码——`silentLogin` 会命中
`miniapp` 凭证。所以它同时是"第二因素"和"日常入口"。

`code` 必须由前端**现场**调 `wx.login` 取得。让前端直接传 openid 等于让它能把自己绑到任意账号。

### 三条判定

| 情况 | 结果 |
|---|---|
| 这个微信还没绑 | 绑上，返回 `wechatBound: true` |
| 已经绑的就是本账号 | 幂等成功，不算错 |
| 已经绑在**别的**账号上 | `409/5013`，**不静默覆盖** |

> 不覆盖的理由很具体：家庭里一台平板全家用，妈妈点"绑定微信"时绑的往往是爸爸已经绑过的那个微信号。
> 静默覆盖会让爸爸下次打开直接进了妈妈的账号，而且没有任何提示。

### 不做解绑

解绑后如果账号没有密码，这个人就永久进不来了，而我们没有任何找回手段（没接短信）。
"不能解绑"是一个刻意的不对称：**绑错可以改密码后重新登录，解错就再也回不来**。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| `code` 为空 | 400 | `1037` |
| 微信侧换 openid 失败 | 502 | `9002` |
| 这个微信已绑其他账号 | 409 | `5013` |

## 前端接入建议

```
「我的」页 onShow → GET /api/me
  ├─ 渲染 username（旁边按 usernameChangeable 决定画不画「修改」）
  ├─ hasPassword=false → 密码行显示"未设置 · 去设置"
  ├─ wechatBound=false → 微信行显示"未绑定 · 去绑定"
  └─ 两个都 false → 顶部警告条："换设备就进不来了，建议补一个"
```

**按钮要不要画，由服务端的布尔字段决定**（`usernameChangeable` / `hasPassword` / `wechatBound`），
前端不要自己拿 `usernameChangeCount` 去比阈值——阈值一改就要改两个端。
