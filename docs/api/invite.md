# 邀请成员

6 个接口。前三个挂在家庭下（创建者管自己发出去的邀请），后三个挂在 `/api/invites` 下
（我收到的邀请，跨家庭）。都需要 `Authorization: Bearer <token>`。

```
POST   /api/families/{familyId}/invites                发起邀请（仅 owner）
GET    /api/families/{familyId}/invites                已发出、仍待处理（仅 owner）
DELETE /api/families/{familyId}/invites/{inviteId}     撤销（仅 owner）

GET    /api/invites/pending                            我收到的待处理（跨家庭）
POST   /api/invites/{inviteId}/accept                  接受
POST   /api/invites/{inviteId}/reject                  拒绝
```

> 为什么拆两个前缀：`/families/{id}/invites` 是**家庭视角**，`/invites` 是**个人视角**。
> 全塞进家庭路径的话，"我收到的邀请"就得先知道自己被哪些家庭邀请了——而那正是它要查的东西。

**没有"分享链接"**（02 §3）：邀请必须指定对象，一次一条，接受即作废。
家庭是私密的，链接一旦被转发就等于把家庭开放给外人。代价是发起方**没有任何回执**，
V1 也没有消息推送，只能线下告知——这是产品上明写的缺口，不是 bug。

---

## 1. 发起邀请

```
POST /api/families/{familyId}/invites
Authorization: Bearer <token>
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `inviteeType` | string | 是 | `phone` / `email` / `username` |
| `inviteeValue` | string | 是 | 手机号会被去空格、`-`、`+86` 前缀；邮箱与用户名**原样匹配** |
| `presetRole` | string | 是 | `parent` / `kid` |
| `childId` | number | 否 | **只有 `presetRole=kid` 时必填**，且必须属于这个家庭、未被绑定 |

```json
{ "inviteeType": "phone", "inviteeValue": "13412345678", "presetRole": "parent" }
```

```json
{ "inviteeType": "phone", "inviteeValue": "13412345678", "presetRole": "kid", "childId": 3 }
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `inviteId` | number | |
| `expireAt` | number | 过期时刻（UTC 毫秒），固定 7 天 |
| `presetRole` | string | 回显 |
| `childId` | number \| null | 回显 |

### 三种标识的可用性不同

| 类型 | 对方未注册时 | 说明 |
|---|---|---|
| `phone` | ✅ **允许预邀请** | `invitee_user_id` 留空，对方用该手机号注册后能自动看到邀请 |
| `username` | ❌ 直接 `400/1020` | 用户名是账号内生的标识，查不到就是没有这个人 |
| `email` | ❌ 直接 `400/1020` | 当前没有绑定邮箱的入口，实际只有后台建号时填过邮箱的账号可用 |

手机号预邀请能成立，靠的是**查询时的身份兜底匹配**（`invitee_user_id IS NULL` 且我的手机号
与该邀请的 `inviteeValue` 相同），不是"注册后回填"。回填失败意味着用户永远看不到邀请，
而这条 SQL 判断是幂等的、每次都算得对。

### 规则

- 仅创建者 → 否则 `403/3007`
- 家庭 `frozen` → `403/3012`
- **不能邀请自己** → `400/1020`
- 对方已是成员 → `409/5005`
- 同一家庭对同一标识已有 pending → `409/5007`（`ux_invite_pending` 兜底）
- 家庭已满员 → `403/3014`。**在创建时就挡住**，不留给对方一个"点了才失败"的邀请
- `presetRole=kid`：`childId` 必填（`400/1021`）、宝宝属于该家庭（`404/4005`）、
  未被绑定（`409/5008`）
- `presetRole=parent` 却传了 `childId` → `400/1021`。静默丢掉比报错更让人困惑——
  前端会以为"顺手指定了看哪个孩子"，结果什么都没发生

---

## 2. 已发出的邀请

```
GET /api/families/{familyId}/invites
```

只返回 `pending` 且**未过期**的（过期的留在列表里就是一个点了报 4007 的死按钮）。
排序：`createdAt` 倒序。

### 响应 `data`

裸数组，元素 `InviteView`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 邀请 ID |
| `familyId` / `familyName` | number / string | |
| `inviteeType` / `inviteeValue` | string | |
| `inviteeUserId` | number \| null | 已匹配到账号才有值 |
| `presetRole` | string | `parent` / `kid` |
| `childId` / `childName` | number / string \| null | kid 邀请才有 |
| `status` | string | 恒为 `pending`（这个接口只返回 pending） |
| `expireAt` / `createdAt` | number | UTC 毫秒 |
| `createdBy` / `inviterName` | number / string | 谁邀请的 |
| `expired` | boolean | 派生值，这里恒为 `false` |

> `inviterName` 是昵称，昵称为空时回退到 `username`——空字符串在列表里就是一行空白。

### 3. 撤销

```
DELETE /api/families/{familyId}/invites/{inviteId}
```

无请求体、无响应体。

- 仅创建者
- 已被对方处理（接受/拒绝）→ `409/5006`
- 不属于这个家庭的邀请 → `404/4007`（不泄漏"这个 id 真实存在"）

---

## 4. 我收到的邀请

```
GET /api/invites/pending
Authorization: Bearer <token>
```

全局接口，不分页。「我的」页红点数量就是 `data.length`。

字段同上面的 `InviteView`。`familyName` / `inviterName` / `childName` 就是给这个列表用的：
被邀请人只拿得到 `inviteId`，光看 id 不知道是谁邀请他进哪个家庭。

### 5. 接受

```
POST /api/invites/{inviteId}/accept
```

无请求体。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 加入的家庭 |
| `memberId` | number | 新成员行 ID |
| `role` | string | 实际角色（= `presetRole`） |

### 规则

- **不是发给我的邀请一律 `404/4007`**（不是 403）。`inviteId` 是自增的，
  说"这条存在但不是给你的"等于确认了一个可遍历的 id 有效
- 已处理（接受/拒绝/撤销）→ `409/5006`
- 已过期 → `404/4007`。判定用 `expire_at > now`，**不靠定时任务刷状态**——
  那会有延迟窗口，窗口里点"接受"还能成功
- 家庭 `frozen`/`purging` → `403/3012`
- 已经是该家庭成员 → `409/5005`
- 家庭满员 → `403/3014`
- `kid` 邀请：绑定宝宝账号 + 自动写一条 `relation="本人"` 的身份关系，
  并受两条唯一约束保护（一个宝宝只能绑一个账号、一个账号在一个家庭只能绑一个宝宝）→ `409/5008`
- 接受成功后 `family.member_count` 重算成实时值

### 四类并发（全部在这一处落地）

| 场景 | 处理 |
|---|---|
| 连点两次 | `acceptInvite` 的 CAS（`status='pending' AND expire_at > now`），第二次影响 0 行 → `409/5006` |
| 两个邀请同时接受，家庭刚好满员 | 插入成员后**再数一次**，超过上限就抛 `3014` 整体回滚——只靠插入前的读时校验会两个都过 |
| 同一宝宝被两个账号绑定 | `ux_binding_child` 兜底，捕获后 `409/5008` |
| 邀请过期但用户正好在点 | 判定与 CAS 都带 `expire_at > now` |

> 满员的"读时校验 + 写时再校验"是必须的双重检查。只在读时判断，两个并发请求都能通过，
> 最后人数超限。第二次校验放在插入之后（而不是 CAS 占座），是因为它顺带把
> `member_count` 也修正了——重算一条 SQL 比修漂移便宜。

### 6. 拒绝

```
POST /api/invites/{inviteId}/reject
```

无请求体、无响应体。

- 不校验家庭状态：拒绝不影响任何人，**冷静期也该能拒绝**
- 已处理 → `409/5006`
- 拒绝**不等于加入**：不建成员行，只把邀请置 `rejected`

---

## 错误码

| HTTP | code | 场景 |
|---|---|---|
| 400 | `1020` | 标识格式不对 / 邀请自己 / 用户名或邮箱不存在 / 不支持的 `inviteeType` |
| 400 | `1021` | 预设角色只能是家长或小孩 / kid 邀请缺 `childId` / parent 邀请带了 `childId` |
| 403 | `3007` | 不是家庭创建者 |
| 403 | `3012` | 家庭已申请删除（发起、撤销、接受） |
| 403 | `3014` | 家庭人数已满 |
| 404 | `4004` | 不是该家庭成员（家庭视角的三个接口） |
| 404 | `4005` | 宝宝档案不存在或不属于该家庭 |
| 404 | `4007` | 邀请不存在 / 已过期 / 不是发给我的 |
| 409 | `5005` | 对方已经是成员 / 我已经是成员 |
| 409 | `5006` | 该邀请已被处理（接受/拒绝/撤销） |
| 409 | `5007` | 同一家庭对同一标识已有待处理邀请 |
| 409 | `5008` | 宝宝档案已被绑定 / 我在该家庭已绑定其他宝宝 |

---

## 前端接入

```
成员页 →「邀请」
  ├─ 选类型（手机号 / 用户名 / 邮箱）→ 填值 → 选角色（家长 / 小孩）
  ├─ 选「小孩」时要选一个宝宝档案（从 families[].children 里挑，未绑定的）
  ├─ 提交成功：toast「邀请已发出」+ 文案说明「对方登录后会在『我的』里看到」
  │           —— 没有推送，不说清楚会被当成"发了但没到"
  └─ 409/5007：说明「已经邀请过了，等对方处理」，不要当失败重试

「我的」页 → 待处理邀请（红点 = GET /invites/pending 的长度）
  ├─ 列表项：家庭名 + 邀请人 + 角色（小孩邀请要显示"将绑定 朵朵"）
  ├─ 接受成功：刷新 GET /api/families，并把新家庭设为当前家庭
  ├─ 3009？不，是 5008：说明宝宝已被绑定，把这条从列表摘掉
  ├─ 4007：邀请已过期或已被撤销，摘掉并提示「邀请已失效」
  └─ 409/5005：我已经在这个家庭里了，摘掉即可，不用报错
```

三个坑：

1. **接受成功要重新拉一次 `GET /api/families`**，不能只把家庭塞进本地列表：
   `role`、`memberCount`、`children` 都要以服务端为准。
2. **`inviteeValue` 别自己格式化**。手机号带 `+86` 或空格由服务端归一化，
   前端再加工一次就可能变成"服务端归一化后不匹配"。
3. **邀请列表的 `expireAt` 要显示成"还剩 N 天"**，不要显示绝对时间——
   用户不关心毫秒时间戳，只关心"还来不来得及"。
