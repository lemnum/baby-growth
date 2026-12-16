# 管理员专区

8 个接口，全部在 `/api/admin` 下，**仅管理员**（`ROLE_ADMIN`，否则 `403/3007`）。

```
GET    /api/admin/overview                 概览数字
GET    /api/admin/users                    用户列表（搜索 / 筛选 / 分页）
GET    /api/admin/users/{id}               用户详情（角色 + 所属家庭）
PATCH  /api/admin/users/{id}/status        启停账号
PUT    /api/admin/users/{id}/roles         全量替换角色
GET    /api/admin/config                   配置白名单 + 当前值
PUT    /api/admin/config                   改一项配置
GET    /api/admin/audit-logs               操作记录
```

> 权限在每个用例方法里判，**不在拦截器里按路径前缀拦**。"管理端"不是一条路径而是一组能力：
> 将来若出现"会员也能看的数据"，放进同一个前缀却要求不同权限时，路径级拦截要么放开过头，
> 要么得写例外表。

## 概览

`GET /api/admin/overview`

```json
{
  "userCount": 12, "activeUserCount": 10, "disabledUserCount": 2, "todayNewUsers": 3,
  "familyCount": 4, "childCount": 6, "todaySmsCount": 9, "usableInviteCount": 2
}
```

| 字段 | 口径 |
|---|---|
| `userCount` | 全部未删账号（含 `pending`、`disabled`） |
| `activeUserCount` | `status = active`。与上一项的差额就是"注册了但没进来 / 被停用" |
| `todayNewUsers` | 今天 0 点之后注册的（按**服务器时区**，不是 UTC） |
| `todaySmsCount` | 今天**发送成功**的短信条数。失败不算——算进去会掩盖"通道在报错但接口看着正常" |

8 个数字由一条 SQL 的 8 个子查询取齐：这是管理端首页的每次进入都会拉的数，拆成 8 次往返没有必要。

## 用户列表

`GET /api/admin/users?keyword=&status=&page=1&pageSize=20`

| 参数 | 说明 |
|---|---|
| `keyword` | 同时匹配**用户名 / 昵称 / 手机号**，超过 40 字符会截断 |
| `status` | `active` / `disabled` / `pending`，空 = 全部；不认识的值按"不过滤"处理 |
| `page` / `pageSize` | 从 1 开始；`pageSize` 默认 20，上限 50 |

```json
{
  "total": 12, "page": 1, "pageSize": 20,
  "items": [{
    "id": 5, "username": "user_30264198", "nickname": "妈妈", "status": "active",
    "registerSource": "invite", "registeredAt": 1796305821704, "lastLoginAt": 1796640189084,
    "phone": "13800001111", "hasPassword": true, "wechatBound": true,
    "isAdmin": false, "lastAdmin": false, "self": true
  }]
}
```

`isAdmin` / `lastAdmin` / `self` **由 SQL 算好**：

- `lastAdmin`：这个人是 active 管理员，且全站只剩他一个 → 停用/降级会让人永远进不去管理端
- `self`：这条是当前操作人自己

前端据此把按钮画灰，**服务端仍会再拦一次**——这两个值随时会因为别人同时操作而过期。

`phone` 是登录凭证里的号码，管理端显示**完整号码**（内部页面，脱敏反而挡住核对）。
列表页经常被截图转发，前端展示时自行脱敏（小程序端显示 `138****1111`）。

## 用户详情

`GET /api/admin/users/{id}`

在列表字段基础上多：

| 字段 | 说明 |
|---|---|
| `activatedAt` | 首次激活时间（`pending → active` 的那一刻） |
| `roleCodes` | 全部有效角色，顺序固定 `ROLE_ADMIN → ROLE_MEMBER → ROLE_NORMAL` |
| `families` | `[{familyId, name, memberRole, memberStatus}]`，`memberStatus` 区分 active 与已退出 |

不存在 → `404/4010`。

## 启停账号

`PATCH /api/admin/users/{id}/status` — `{"status": "disabled"}` / `{"status": "active"}`

三条规则：

1. **不能停用自己** → `403/3017`。一次误点，这个账号立刻需要重新登录，而解封的人正是他自己。
2. **不能停用最后一个 active 管理员** → `403/3018`。之后没人能再解禁，只能进库手改。
3. **禁用会递增 `token_version`** → 该账号所有旧 token 立刻作废，且**解禁后也不复活**。
   只改 `status` 的话，解禁后旧会话会"一键复活"——对"账号被盗"这种场景不能接受。

幂等：目标状态与当前一致时直接返回详情，不报错、不写审计。重复点两下不该在审计里留下两条记录。

| 场景 | 结果 |
|---|---|
| 禁用后，该账号任一请求 | `401/2001`（`requireActive` 先判 status） |
| 解禁后，旧 token 再用 | `401/2003`（status 已恢复，卡在版本号） |
| 解禁后，重新登录 | 正常 |

## 分配角色

`PUT /api/admin/users/{id}/roles` — `{"roleCodes": ["ROLE_ADMIN"]}`

**全量替换**，不是增删单个角色：增量会让"这个账号到底有哪些角色"出现中间态，而角色直接决定权限，
中间态就是越权窗口。

| 情况 | 结果 |
|---|---|
| `roleCodes` 为空或缺省 | `400/1040` —— 没有角色的账号还能登录却什么都做不了，比停用更隐蔽 |
| 未知角色代码 | `400/1040` |
| 取消自己的 `ROLE_ADMIN` | `403/3017` —— 自己把自己锁在门外 |
| 取消最后一个 active 管理员的 `ROLE_ADMIN` | `403/3018` |

> **`3018` 是并发兜底。** 串行情况下，能取消最后一位管理员的人只有他自己（先被 `3017` 拦住）。
> 它真正防的是"A 和 B 同时互相降级"：两个请求都读到 `countActiveAdmins() = 2`，都通过，
> 结果是 0 个管理员。这个数在事务内实时查，不用缓存。

角色变更**同一个 token 立即生效**，不需要重新登录：权限是每个请求查库，不签在 token 里。

## 系统配置

`GET /api/admin/config` → `[{key, value, valueType, label, hint, options, updatedBy, updatedAt}]`

`options` 只对 `enum` 非空，形如 `[{"value":"enforce","label":"送审"},{"value":"off","label":"直接通过"}]`；
其余类型为 `null`。值域文案由服务端下发，前端不维护副本。

`PUT /api/admin/config` — `{"key": "file_retention_days", "value": "15"}`

**只放行白名单**。不在白名单的键返回 `400/1039`（不是 404：接口存在，只是这一项不允许在线改）。
每项带类型与值域，越界在写库前就被拒：

| key | 类型 | 值域 | 说明 |
|---|---|---|---|
| `registration_open` | bool | `true` / `false` | 静默登录自动建号。**打开等于任何微信点开小程序就有账号** |
| `demo_mode_enabled` | bool | `true` / `false` | 示例模式：无账号访客直接看只读示例（虚构数据），登录页提供「先看示例」。默认 `false`。走 `config.registration.write`，见下 |
| `registration_invite_channels` | list | `code` / `phone` / `email` 的子集 | 邀请载体 |
| `registration_invite_ttl_hours` | int | 1–720 | 邀请默认有效期 |
| `registration_invite_max_uses` | int | 1–50 | 邀请默认次数 |
| `default_family_limit_normal` | int | **0**–50 | 普通用户家庭配额，`0` = 不许创建、只能被邀请加入 |
| `default_family_limit_member` | int | 1–50 | 会员家庭配额 |
| `max_family_members` | int | 2–50 | 家庭人数上限 |
| `file_retention_days` | int | **7**–365 | 回收站保留天数。下限 7：再小会让清理任务删掉刚上传的图 |
| `family_purge_delay_days` | int | 7–30 | 家庭删除冷静期 |
| `sms_interval_seconds` | int | 30–600 | 同号发送间隔 |
| `sms_daily_per_phone` | int | 1–50 | 同号 24h 上限 |
| `sms_hourly_per_ip` | int | 1–200 | 同 IP 小时上限 |
| `sms_daily_total_alert` | int | 10–100000 | 全站日发送告警线 |
| `audit_text_mode` | enum | `enforce` / `off` | 文本审核策略。`off` = 标题正文不再送审，**改完立即生效** |
| `audit_image_mode` | enum | `enforce` / `off` | 图片审核策略。`off` = 日记配图与档案图都不再送审，**改完立即生效** |

`demo_mode_enabled`（`demo_` 前缀）按入口/准入配置归到 `config.registration.write`：
能改"谁能进"的人才该能决定"未登录能看什么"。公开读取在 `GET /api/auth/entry-config`（见 [auth.md](auth.md) §9）。

两个 `audit_*` 开关走独立权限码 `config.audit.write`，不并进其它配置项：关审核是安全相关动作，
应该能只授给少数人。配错值（`false` / `disable` / 大小写花式写法）在写库前返回 `400/1039`；
库里读到非 `off` 的未知值一律按 `enforce` 处理，不会静默裸奔。

`label` / `hint` 由服务端给，**不存库**：文案跟着代码版本走，改一句说明不该跑一次迁移。

`file_retention_days` 只影响**此后新进回收站**的文件，已经进了的按进站时的天数走。

幂等：值没变直接返回，不写审计。

## 家庭角色默认模板

新建家庭时**整份拷贝**的那张表。改这里**不影响已存在的家庭**——实例层是快照，读取时不回落模板。

`GET /api/admin/family-role-defaults` → 与成员端的权限矩阵同结构：

```json
{
  "roles": [
    { "roleCode": "parent",   "roleName": "家长", "sortOrder": 1 },
    { "roleCode": "relative", "roleName": "亲友", "sortOrder": 2 },
    { "roleCode": "kid",      "roleName": "小孩", "sortOrder": 3 }
  ],
  "permissions": [ { "roleCode": "kid", "permCode": "growth.edit", "allow": false } ]
}
```

`PUT /api/admin/family-role-defaults` — `{"permissions": [{"roleCode": "kid", "permCode": "growth.edit", "allow": true}]}`

- 仅管理员（用例层判 `ROLE_ADMIN`，否则 `403/3007`）
- **逐格覆盖**：只改传上来的格子，返回更新后的全集
- `roleCode` / `permCode` 不在模板里 → `400/1020`
- 写审计，目标类型 `family_role_template`

**只影响此后新建的家庭**，这一点必须写在页面上：管理员很容易以为自己在给老家庭打补丁。
真要修正存量家庭只能逐个家庭去改，或写一次性的运维脚本——不要把这个"顺手同步"做进接口，
一次手滑就是几千个家庭的既有配置被改掉。

## 操作记录

`GET /api/admin/audit-logs?page=1&pageSize=20` → `{total, page, pageSize, items}`

```json
{
  "id": 7, "operatorId": 2, "operatorName": "admin",
  "targetType": "config", "targetId": null, "action": "config.write",
  "beforeJson": "{\"key\":\"file_retention_days\",\"value\":\"30\"}",
  "afterJson": "{\"key\":\"file_retention_days\",\"value\":\"15\"}",
  "createdAt": 1796640189314
}
```

| `action` | `targetType` | 触发 |
|---|---|---|
| `user.status.update` | `user` | 启停账号 |
| `user.role.update` | `user` | 分配角色 |
| `config.write` | `config` | 改配置 |

三条纪律：

1. **审计与业务同事务**。写不进去一起回滚，避免出现"角色改了、日志没记"的静默缺口。
2. **前后值都记**。只记"改成了什么"回答不了"原来是什么"。
3. **操作人被删也保留记录**：`operatorName` 走 `LEFT JOIN`，人没了名字显示为空，行不删。

只提供追加与按页读，没有删改——审计行一旦能被编辑，它就不再是证据。

## 错误码

| code | HTTP | 文案 | 触发 |
|---|---|---|---|
| `1039` | 400 | 这个配置不支持在线修改 / 值不合法 / 状态只能是 active 或 disabled | 管理端入参不合法：白名单外的键、越界、非整数、未知载体、`status` 拼错。**一码多用**，文案由服务端给 |
| `1040` | 400 | 角色不存在 / 至少要给这个账号留一个角色 | 角色分配 |
| `3007` | 403 | 只有管理员可以进入管理端 | 非管理员调用任一接口 |
| `3017` | 403 | 不能停用自己 / 不能取消自己的管理员角色 | 自锁 |
| `3018` | 403 | 这是最后一个管理员 | 最后一位 active 管理员被停用或降级 |
| `4010` | 404 | 用户不存在 | 详情 / 启停 / 改角色 |
| `5014` | 409 | 账号状态刚被其他人改过，请刷新后重试 | 并发改状态，CAS 影响 0 行 |

## 已知边界（契约层面，不是 bug）

1. **只能停用，没有"删除用户"**。停用会让 token 立刻作废（`bumpTokenVersion`），但行还在——
   家庭里的历史记录、点赞、审计都要靠它。真要抹掉一个账号得走后台逻辑删，本期不给入口。
2. **改配置不追溯**。`file_retention_days` 从 30 改成 7，已经在回收站里的文件仍按进站时的 30 天走。
   想让它们提前消失，只能等或手工清。
3. **审计只能整页读**：没有按操作人 / 时间区间 / 动作类型的筛选，也没有导出。
   数据量到需要它的时候再加索引与筛选，现在加等于为几十行写一套查询 DSL。
4. **概览的"今天"按服务器时区算**，而业务时间一律 UTC 毫秒（见 `README.md` §3）。这两个口径
   在部署到 UTC 机器上会差 8 小时——管理端只用来判断"今天有没有人在用"，不参与计费或对账。
5. **角色只有三个且是锁定的**（`ROLE_ADMIN` / `ROLE_MEMBER` / `ROLE_NORMAL`，V2 种子 `is_locked=1`）。
   管理端做的是**分配**，不是**新建角色**；`sys_role_permission` 里那套权限点本期没有界面。
6. **用户列表不能按家庭筛**。按家庭找人得从"我的家庭 → 成员"进，管理端只按关键词 / 状态。
   加"按家庭查用户"要一个跨 `family_member` 的连接与索引，而运营目前问的都是"这个号是谁"。
