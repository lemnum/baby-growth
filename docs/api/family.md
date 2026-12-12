# 家庭 · 成员 · 开关 · 转让 · 删除

20 个接口，都在 `/api/families` 下，都需要 `Authorization: Bearer <token>`。
邀请的"接受/拒绝"在 [invite.md](invite.md)——它跨家庭，不属于任何一个 `familyId`。

```
GET    /api/families                          我的家庭列表（含每家的宝宝与配额）
POST   /api/families                          建家庭（当前用户成为 owner）
GET    /api/families/{familyId}               家庭资料（名字 / 封面 / 我能不能改）
PUT    /api/families/{familyId}               改家庭名与封面（仅 owner）

POST   /api/families/{familyId}/children      加宝宝档案（仅 owner）
GET    /api/families/{familyId}/children/{childId}   档案详情（编辑页 + 称谓管理）
PUT    /api/families/{familyId}/children/{childId}   编辑档案（创建者，或 `child.edit` 权限）
PUT    /api/families/{familyId}/children/order     整包重排宝宝展示顺序（同 child.edit 权限）
DELETE /api/families/{familyId}/children/{childId}   删除档案（仅 owner，名下有日记则拒绝）
PUT    /api/families/{familyId}/children/{childId}/relations/{memberId}  设置称谓
DELETE /api/families/{familyId}/children/{childId}/binding              解绑小孩账号（仅 owner）

GET    /api/families/{familyId}/members       成员列表
DELETE /api/families/{familyId}/members/{memberId}  移除成员（仅 owner）
POST   /api/families/{familyId}/leave         主动退出（owner 没有这条路）

GET    /api/families/{familyId}/role-permissions  角色 × 权限矩阵读取（任意成员）
PUT    /api/families/{familyId}/role-permissions  逐格更新（仅 owner）
PUT    /api/families/{familyId}/members/{memberId}/role  改成员角色（仅 owner）

POST   /api/families/{familyId}/transfer      转让创建者（仅 owner，只能转给 parent）

GET    /api/families/{familyId}/deletion      删除状态（任意成员，冷静期横幅用）
POST   /api/families/{familyId}/delete-request  申请删除 → frozen（仅 owner）
POST   /api/families/{familyId}/delete-cancel   撤销删除 → active（仅 owner）
POST   /api/families/{familyId}/delete-confirm  二次确认 → purging（仅 owner，冷静期满）
```

> **本期仍缺**：邀请回执。见 [README](README.md) §7。

## 1. 我的家庭列表

前端**启动后第一个调的家庭接口**。小程序重启后没有任何本地状态能推出 `familyId`，
没有它就只能停在"创建家庭"页。

```
GET /api/families
Authorization: Bearer <token>
```

无查询参数，不分页：一个用户的家庭数是个位数，分页只会让前端多写一层循环。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `families` | array | 我所在的家庭。排序：`active` 优先，同类内按 `createdAt` 倒序（新建的在前） |
| `quotaLimit` | number | 我能创建的家庭数上限（会员 3 / 普通 1），`0` 表示不许创建只能被邀请，`-1` 表示不限 |
| `quotaUsed` | number | 我**已创建**的家庭数（不含被邀请加入的） |

`families[]` 的元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 家庭 ID |
| `name` | string | 家庭名 |
| `coverUrl` | string \| null | 封面**站内相对路径**（`/files/...`），前端拼基地址。`null` = 没设或封面图已失效 |
| `role` | string | 我的**权限档位**：`parent` / `relative` / `kid`。**没有 `owner`**——创建者身份看 `isOwner` |
| `isOwner` | boolean | 我是不是这个家庭的创建者。**判断"能不管这个家"一律用它**，不要用 `role === 'owner'` |
| `status` | string | `active` / `frozen` |
| `writable` | boolean | `status === 'active'` 的派生值，前端**用这个判断能不能写**，别硬编码状态串 |
| `memberCount` | number | 当前有效成员数（服务端实时数，不是缓存） |
| `maxMembers` | number | 成员上限（建家庭时的配置快照） |
| `capabilities` | object | 能力集，见下。**按钮置灰的唯一依据** |
| `children` | array | 该家庭的宝宝，按 `sortOrder` 升序（可拖动展示顺序）；可为空数组 |

`capabilities` 的字段（全部 boolean）：

| 字段 | 对应权限点 | 前端用途 |
|---|---|---|
| `canEditChild` | `child.edit` | 宝宝档案页：输入框只读 + 保存置灰 |
| `canEditGrowth` | `growth.edit` | 生长记录页：「增加记录」置灰 |
| `canEditVaccine` | `vaccine.edit` | 接种表：「添加疫苗」与每一剂的可写操作 |
| `canPost` | `diary.post` | 时间轴「＋」置灰 |
| `canComment` | `diary.comment` | 日记详情评论框置灰 |
| `canLike` | `diary.like` | 红心**仍可取消**，再点提示"已被家庭创建者关闭" |
| `canDeleteOwnDiary` | `diary.delete.own` | 「删除」按钮置灰 |
| `canDeleteOwnComment` | `comment.delete.own` | 自己评论上的「删除」置灰 |

**置灰而不是隐藏**：看不到按钮的家人会以为小程序坏了；灰着 + 点一下提示才能把"去请创建者开"说清楚。
登录态类（未登录、家庭冻结）仍然用隐藏——那不是家人能改的。

创建者的 `capabilities` 恒为全 `true`（不查表，直接短路），所以他自己关掉「家长·发日记」也照样能发。

`children[]` 的元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 宝宝档案 ID（注意是 `id`，不是 `childId`） |
| `familyId` | number | 所属家庭 |
| `name` | string | 姓名 |
| `gender` | string | `male` / `female` / `unknown` |
| `birthday` | string | `"YYYY-MM-DD"`，前端自己算年龄（服务端不算、不缓存） |
| `birthOrder` | number | "第几个宝宝"的稳定标识，从 1 开始；拖动排序不改它 |
| `sortOrder` | number | 展示顺序，从 1 开始；列表按它排 |
| `avatarFileId` / `backgroundFileId` | number \| null | 头像/背景的图 ID，整包提交时要用 |
| `avatarUrl` / `backgroundUrl` | string \| null | 站内相对路径，图已失效时为 null（前端画占位） |

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "families": [
      {
        "familyId": 7,
        "name": "朵朵的家",
        "coverUrl": "/files/2026/12/abc.jpg",
        "role": "parent",
        "isOwner": true,
        "status": "active",
        "writable": true,
        "memberCount": 3,
        "maxMembers": 20,
        "capabilities": {
          "canEditChild": true, "canEditGrowth": true, "canPost": true,
          "canComment": true, "canLike": true,
          "canDeleteOwnDiary": true, "canDeleteOwnComment": true
        },
        "children": [
          { "id": 3, "familyId": 7, "name": "朵朵", "gender": "female",
            "birthday": "2025-06-01", "birthOrder": 1, "sortOrder": 1,
            "avatarFileId": 12, "backgroundFileId": null,
            "avatarUrl": "/files/2026/12/abc.jpg", "backgroundUrl": null }
        ]
      }
    ],
    "quotaLimit": 1,
    "quotaUsed": 1
  }
}
```

### 三条语义边界

1. **没有家庭返回空数组，不是 404。** 新用户是这个接口的主要调用者之一，
   404 会让前端把"正常的新用户"和"接口挂了"混在一起。
2. **`frozen` 的家庭必须在列表里。** 冷静期内家庭仍对成员可见（只读），否则用户以为家庭凭空消失；
   此时 `writable=false`。`purging` 已进入清理，不再返回。
3. **`quotaUsed` 与 `families.length` 不是一个东西。** 前者只数 `family.owner_member_id = 我`，
   后者含被邀请加入的家庭。前端判断"能不能建家庭"要用 `quotaUsed >= quotaLimit`，
   不要用 `families.length`——被邀请进 3 个家庭的人依然可以有自己的家庭。
4. **`families[0]` 一定是 `active` 的**（排序里 active 优先）。所以"取第一个当当前家庭"是安全的；
   只有全部家庭都冻结时，第一个才会是 `frozen`。

### 实现口径

两次查询收工，不在循环里查宝宝：

```
1. SELECT family_member JOIN family  → 我所在的 active/frozen 家庭 + 我的角色
   （走 ix_member_user(user_id, status, deleted_seq)）
2. SELECT child WHERE family_id IN (...) AND deleted_seq = 0
   → 应用层按 familyId 分组
```

`memberCount` 用子查询实时数，**不读 `family.member_count`**：那个字段靠写路径维护，
本期没有加入/退出接口，很容易停在建家庭时的 1。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 无 token / token 过期 | 401 | `2001` |

只有这一种错误——查自己的家庭不需要任何家庭级鉴权。

## 2. 创建家庭

```
POST /api/families
Authorization: Bearer <token>
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 去空格后 1–20 个字 |

```json
{ "name": "朵朵的家" }
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 新家庭 ID |

```json
{ "code": 0, "message": "ok", "data": { "familyId": 7 } }
```

建完直接把这个家庭插到列表首位即可，不需要重新 `GET /api/families`
（列表按 `createdAt` 倒序，新家庭本来就在最前）。

### 一个事务里做的事

```
1. 校验名称（1–20）
2. 配额：已创建的家庭数 ≥ 上限 → 403/3008
3. INSERT family（status='active', member_count=1, max_members=配置值）
4. INSERT family_member（role='parent', status='active'）——role 只是权限档位，创建者身份不写这里
5. UPDATE family SET owner_member_id = 上一步的 member.id
6. INSERT family_role × 3 + family_role_permission × 21（从模板表整份拷贝，两条 INSERT ... SELECT）
```

四点说明：

- **第 3–5 步是循环引用的解法**：家庭指向 owner 成员、成员又需要 `family_id`。SQLite 没有延迟约束，
  所以 `family.owner_member_id` 必须可空，同事务"插家庭 → 插成员 → 回填"。
- **第 6 步不能漏，也不能只拷一半**。少拷的格子会在读取时落到模板兜底上，于是"管理员改默认值"
  就追溯到了这个老家庭——拷 0 行的整体失败（`500/9001`）比拷一半强。
- **第 6 步是快照，不是引用**。建完之后这个家庭与模板彻底解耦：管理员再改模板只影响此后新建的家庭。
- **创建者恒有全部权限，不进配置表**。格子只约束 `parent` / `relative` / `kid`。

### 配额

| 角色 | 默认上限 | 配置键 | 值域 |
|---|---|---|---|
| `ROLE_MEMBER`（会员） | 3 | `default_family_limit_member` | 1–50 |
| 其他（普通） | 1 | `default_family_limit_normal` | **0**–50 |

用户改配置即时生效（每次请求读 `system_config`，不缓存）。

**两种"0"必须分开看**：`quotaLimit === 0` 是"这个账号不许建家庭，只能被邀请加入"
（把普通用户配额设 0 就是这种）；`quotaLimit > 0 且 quotaUsed >= quotaLimit` 是
"有权限但建满了，得先解散一个"。前端按钮文案与提示不同，别合成一个判断。

**配额只数"自己创建的"家庭**（`family.owner_member_id` 指向我那条成员行，家庭未删除、未 `purging`）。
作为家长/小孩**被邀请加入**的家庭不占额度——否则"进了 3 个家庭"就等于"这个人再也建不了家"。

> 缺口：08 §7.7 还要求 `sys_user_capability.cap_value` 优先于角色默认值（给单个用户单独调额度），
> 这层没接。要调某个用户的配额，目前只能改角色或改 `system_config`（会影响所有人）。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 名称为空 / 超过 20 字 | 400 | `1005` |
| 名称命中本地敏感词表 | 400 | `1041` |
| 没有创建权限（配额 0）/ 配额已满 | 403 | `3008`，文案区分两种情况 |
| 无 token / token 过期 | 401 | `2001` |

家庭名称走本地敏感词表（`system_config.family_name_banned_words`，逗号分隔），
建家庭与改名共用同一套校验；词表可由运营改配置增删，不用发版。命中即拒，不进待审态。

## 2.1 家庭资料（名字 / 封面）

```
GET /api/families/{familyId}
PUT /api/families/{familyId}
Authorization: Bearer <token>
```

与 §1 的分工：列表回答"我有哪些家庭"（含每家的宝宝），这两个回答"这一家的门面长什么样、我能不能改"。
列表里也有 `coverUrl`，但不带 `coverFileId`——改名页需要它来高亮"当前用的是哪张图"。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 家庭 ID |
| `name` | string | 家庭名 |
| `coverFileId` | number \| null | 封面图的 `file_asset.id`。`null` = 没设过 |
| `coverUrl` | string \| null | 封面站内相对路径。**图失效时是 `null`，不是死链**（见下） |
| `status` | string | `active` / `frozen` |
| `canEdit` | boolean | 服务端算好的：我是创建者 **且** 家庭未冻结。前端用它决定输入框可不可写 |

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "familyId": 7, "name": "朵朵的家",
    "coverFileId": 12, "coverUrl": "/files/2026/12/abc.jpg",
    "status": "active", "canEdit": true
  }
}
```

### 请求（PUT）

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 去空格后 1–20 个字（与建家庭同一套校验） |
| `coverFileId` | number \| null | 否 | **不传或 `null` = 清除封面**。必须是本家庭名下、`status='normal'` 的图 |

```json
{ "name": "朵朵的家", "coverFileId": 12 }
```

> **这是整包替换，不是"只改传了的字段"。** 只想改名也必须把当前 `coverFileId` 带上，
> 否则封面会被清掉。不用 `PATCH` 的原因：封面是"能不能清空"有歧义的字段，
> 而 JSON 里"字段缺失"和"传了 null"分不清。

### 三条语义边界

1. **封面有两个来源。** 可以从家庭相册里挑已经绑在日记上的图，也可以先调
   `POST /families/{id}/files/images?purpose=profile` 直接上传一张，再把返回的 `fileId` 放进 `coverFileId`。
   后端只校验"本家庭名下 + `status='normal'`"，不要求 `biz_type='diary'`；
   直接上传、还没被任何日记认领的图也不会被 24h 孤儿清理收走（档案字段直接引用了它）。
   **直传必须带 `purpose=profile`**：上传时同步审、不过不落盘；上传得到的 `fileId` 在被保存
   为封面之前只是草稿，过一天没保存仍会被清掉。
2. **审核发生在上传那一刻，保存时不再重复审。** 封面是全家人看得到的门面，没有
   "仅作者可见"的中间态，所以 `purpose=profile` 上传时服务端在写盘前同步调用图片审核：
   驳回 `400/1048`、未出结果/审核不可用 `400/1049`、额度用尽 `429/6005`，
   **接口直接失败、磁盘不写、没有 fileId**。因此 `PUT` 保存封面时只校验归属与状态，
   不会再送审，只改名也不消耗审核额度。要求 `AUDIT_PROVIDER=tencent`。
3. **封面图失效时 `coverUrl` 为 `null`，`coverFileId` 保留。** 来自相册的图随日记进回收站后变
   `recycled`、30 天后被物理删除。读的时候按 `status='normal'` 过滤：
   前端画默认底图即可；文件还在保留期内被恢复，封面会自动回来——不需要任何写操作来修。
4. **只有创建者能改，且冷静期内不能改**（`403/3012`）。家长/小孩看得到资料，`canEdit=false`。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 名称为空 / 超过 20 字 | 400 | `1005` |
| 名称命中本地敏感词表 | 400 | `1041` |
| `coverFileId` 不存在 / 不属于这个家庭 / 已进回收站 | 400 | `1028` |
| 非创建者 | 403 | `3007` |
| 家庭已申请删除 | 403 | `3012` |
| 当天已经改过一次名称 | 403 | `3019` |
| 并发下家庭刚被删 | 409 | `5009` |
| 不是这个家庭的成员 | 404 | `4004` |

**改名频率**：东八区自然日一天一次。**只换封面不算改名**——整包提交时带上当前名字即可，
不会消耗次数；建家庭也不算改名，新家庭当天仍可改一次。CAS 写在 SQL 的 `name_changed_at` 上，
两个端同时点改名只有一个会成功。

## 3. 添加宝宝档案

```
POST /api/families/{familyId}/children
Authorization: Bearer <token>
Content-Type: application/json
```

### 路径参数

| 参数 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 家庭 ID |

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是 | 去空格后 1–12 个字 |
| `gender` | string | 否 | `male` / `female`；其他值或空 → 落库为 `unknown`（不报错） |
| `birthday` | string | 是 | **`"YYYY-MM-DD"`**，不能晚于今天 |

```json
{ "name": "朵朵", "gender": "female", "birthday": "2025-06-01" }
```

`birthday` 存字符串不存毫秒的原因：毫秒按 UTC 转换会偏一天，而生日本身不带时区语义（08 D2）。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `childId` | number | 新档案 ID |

```json
{ "code": 0, "message": "ok", "data": { "childId": 3 } }
```

### 鉴权顺序（三层都要过）

```
L1 拦截器：token → currentUserId            → 401/2001
L2 成员：查 family_member(familyId, me) active  → 404/4004（刻意不是 403）
L2' 家庭状态：frozen/purging 时拒绝写       → 403/3012
L3 身份：isOwner（family.owner_member_id）    → 403/3007
```

**加宝宝不在角色权限矩阵里**（7 项里没有 `child.create`），只有创建者可以加。家长想加只能让创建者操作（或后续做转让）。

> L3 这一层是**身份**判定，不是权限格子。`role` 里已经没有 `owner` 取值，所以这里只能查 `family.owner_member_id`；写成 `role = 'owner'` 会恒为假——那正是最坏的一种错：不报错、不崩，只是所有人都进不来。

`birthOrder` 由服务端取 `COUNT(child) + 1`，前端不传。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是该家庭成员 / 家庭不存在 | 404 | `4004` |
| 家庭已申请删除 | 403 | `3012` |
| 不是创建者 | 403 | `3007` |
| 姓名 0 或 >12 字 | 400 | `1006` |
| 生日缺失 / 不是 `YYYY-MM-DD` / 晚于今天 | 400 | `1007` |

### 3.1 档案详情

```
GET /api/families/{familyId}/children/{childId}
```

编辑页回填与"家人称谓"管理共用一包。**任意成员都能读**（冷静期也能）。

```json
{ "code": 0, "message": "ok", "data": {
  "id": 3, "familyId": 7, "name": "朵朵", "gender": "female", "birthday": "2025-06-01",
  "birthOrder": 1, "sortOrder": 1,
  "avatarFileId": 12, "avatarUrl": "/files/2026/12/abc.jpg",
  "backgroundFileId": null, "backgroundUrl": null,
  "boundAccount": false, "activeDiaryCount": 4,
  "pendingDelete": false, "purgeAt": null, "canCancelDelete": false,
  "canEdit": true, "canDelete": true, "canUnbind": false, "canSetRelation": true,
  "relations": [
    { "memberId": 11, "userId": 1, "nickname": "", "role": "owner", "isOwner": true,
      "relation": "妈妈", "mine": true, "editable": true },
    { "memberId": 12, "userId": 2, "nickname": "爸爸", "role": "parent", "isOwner": false,
      "relation": null, "mine": false, "editable": true }
  ]
} }
```

| 字段 | 说明 |
|---|---|
| `gender` | `male` / `female` / `unknown` |
| `sortOrder` | 展示顺序。`birthOrder` 是"第几个宝宝"，两者独立 |
| `avatarFileId` / `backgroundFileId` | 头像/背景的图 ID，编辑时整包提交用；`null` 表示没设 |
| `avatarUrl` / `backgroundUrl` | 站内相对路径，`null` 表示没设或图已失效 |
| `boundAccount` | 这个档案有没有被小孩账号绑定。删档案前要据此提醒 |
| `activeDiaryCount` | **活跃**日记数（不含回收站）。`>0` 时删档案会被 `403/3015` 拒绝 |
| `pendingDelete` | 是否处于 7 天删除倒计时。为 true 时这条档案仍可见、可读，但所有写操作被 `3020` 拦住 |
| `purgeAt` | 到期时间戳（毫秒）。申请时快照，不受后续规则变更影响；未待删除时为 `null` |
| `canCancelDelete` | 只有 owner 且 `pendingDelete=true`。**冷静期也能撤销**——数据保护优先于流程严格 |
| `canEdit` | owner 恒 true；家长/小孩看 `child.edit` 开关；冷静期或待删除时恒 false |
| `canDelete` | 只有 owner 且家庭非冷静期、档案非待删除 |
| `canUnbind` | `canDelete` **且** `boundAccount`。不复用 `canDelete`：一个是删档案、一个是把账号请出家庭，共用一位前端文案必然说错一件 |
| `canSetRelation` | 家庭非冷静期且档案非待删除 |
| `relations[].relation` | `null` 表示没设过（显示"家庭成员"）。**不会出现空串** |
| `relations[].editable` | **我**能不能改这一条：创建者恒 `true`（含自己那条），其他人恒 `false` |

`relations` 是**从成员表出发**的（`family_member LEFT JOIN 关系表`），所以新建家庭时它也返回
每个成员一行、`relation` 为 `null`。反过来从关系表出发会让"设置称谓"这个页面本身是空的，
而它恰恰是唯一能造出关系行的地方。

### 3.2 编辑档案

```
PUT /api/families/{familyId}/children/{childId}
```

请求体在新增的三项之外多两项（`avatarFileId` / `backgroundFileId`），**整包替换**：
不传的字段按"没填"处理，不是"保持原值"。返回最新的档案详情。

图片必须是**这个家庭**名下、状态正常的图，与家庭封面同一条规则；可以从相册里挑已经绑在日记上的图，
也可以先调 `POST /families/{id}/files/images` 直接上传一张，再把返回的 `fileId` 放进这里——这类图
没有被日记认领也**不会**被孤儿清理收走，因为档案字段直接引用了它。传别人的 `fileId` 报 `400/1028`。
**只改名字也要带上当前的两个 fileId**，否则等于清空图片。

| 谁能改 | 条件 |
|---|---|
| 创建者 | 恒可，不受开关约束 |
| 家长 / 小孩 | `child.edit` 开关（新建家庭默认家长开、小孩关） |

`birth_order` 不动——它是"第几个宝宝"的稳定标识，改名不该让顺序跳位。

改名后**所有读路径立即生效**（时间轴卡片与日记详情里的 `childName` 都是 join 出来的，
没有冗余到 `diary` 里）。这条是设计约束，不是巧合：一旦有人把名字存成快照，
改名后就会出现"同一屏里两个名字"。

| 场景 | HTTP | code |
|---|---|---|
| 不是该家庭成员 | 404 | `4004` |
| 档案不存在 / 不属于这个家庭 | 404 | `4005` |
| 家庭已申请删除 | 403 | `3012` |
| 宝宝正在删除中 | 403 | `3020` |
| 开关不允许 | 403 | `3007`（message 说"创建者已关闭编辑宝宝档案的权限"） |
| 姓名 0 或 >12 字 | 400 | `1006` |
| 生日非法 | 400 | `1007` |
| 头像/背景图不属于这个家庭或已失效 | 400 | `1028` |

### 3.2.1 调整宝宝顺序

```
PUT /api/families/{familyId}/children/order
```

请求体：`{ "childIds": [3, 1, 2] }` —— **完整有序 id 列表**，数组顺序就是新的展示顺序。

这是整包重排，不是"把 A 挪到 B 前面"：增量指令要先在服务端复现前端的拖动结果，
两端排序一漂移就越挪越乱。服务端先核对集合与本家庭活跃宝宝完全一致（不多不少、无重复），
再逐条 CAS 写 `sort_order`（从 1 起）；不"删掉全部再插回"，那会留下满屏 `0` 的中间态。

`birthOrder` 不动——它是"第几个宝宝"的稳定标识，拖动不该改写出生次序。
权限与编辑档案相同：创建者恒可，家长/小孩看 `child.edit` 开关。

| 场景 | HTTP | code |
|---|---|---|
| `childIds` 为空 | 400 | `1044` |
| 集合与家庭里的宝宝不一致（列表过期） | 409 | `5015` |
| 有宝宝正在删除中 | 403 | `3020`（期间连顺序也不能改） |
| 开关不允许 / 家庭已申请删除 | 403 | `3007` / `3012` |

### 3.3 申请删除档案（进入 7 天待删除）

```
DELETE /api/families/{familyId}/children/{childId}
```

**只有创建者能发起**（开关管不了这件事，`child.edit` 只管编辑）。

第一下点击**不是真删**：只把档案置为待删除（写 `pending_delete_at` 与 `purge_at = now + 7 天`），
返回最新的档案详情。前端据此立刻画成"删除中"——头像加灰罩、名字后加括号提示，
并把所有编辑入口收起来、给创建者一个撤销按钮。

- **期间档案仍在家里的宝宝列表中，全家可读**：7 天里要允许家人看这个孩子的记录，
  否则"删除中"只是一个没人能验证的界面标记
- **期间所有相关写操作只读**，统一 `403/3020`：编辑档案、调整顺序、解绑、设称谓、
  发日记、恢复回收站日记、绑定新小孩账号。服务端接口层强制，前端不能只靠隐藏按钮
- **到期自动清理**：后台每分钟扫 `purge_at <= now`，把档案 `deleted_seq = id`，
  并级联逻辑删除 `child_account_binding` 与 `family_member_child_relation`。
  只删档案会让 `isChildBound` 永远返回 true：那个孩子再也绑不上任何档案，
  别人也绑不上这个 id，而没有任何接口能修
- **撤销随时可以**，包括最后一刻（与清理 CAS 竞争时以撤销为准）

> 回收站里的日记不跟着清：它们走自己的保留期任务。申请时已经要求没有活跃日记，
> 期间又禁止新增与恢复，所以清理时不会留下"挂着一个已删孩子的活跃内容"。

#### 名下有活跃日记时拒绝（403/3015）

```
{ "code": 3015, "message": "「朵朵」名下还有 4 条记录，先删除这些记录再删档案", "data": null }
```

**不做静默级联**。日记的 `child_id` 是软引用，档案一删，那些日记就变成"首页没有入口、
只能靠回收站列表找到"的孤儿；而"把 4 条日记一次性扔进回收站"是一次点击删掉几十条内容
的另一种写法，且用户没有任何撤销入口。

**回收站里的日记不作为阻断条件**（这是刻意的）：

- 那些是用户**已经主动删过**的内容，再拿它们挡住"删掉这个已不存在的孩子"，
  会让档案永远删不掉。用户若真想把它们清掉，用「清空回收站」（`DELETE /diaries/deleted`），
  但那是独立的一次决定，不该由"删档案"顺手代做
- 这些日记的 `child_id` 仍指向已删的档案。详情页还能打开（`findRow` 不检查
  `child.deleted_seq`），但首页不会再出现这个孩子的入口

| 场景 | HTTP | code |
|---|---|---|
| 不是创建者 | 403 | `3007` |
| 名下有活跃日记 | 403 | `3015`（message 带条数） |
| 档案不存在 | 404 | `4005` |
| 已经在待删除中（重复申请） | 409 | `5016`（**不重置 7 天倒计时**） |
| 家庭已申请删除 | 403 | `3012` |

### 3.3.1 撤销删除

```
POST /api/families/{familyId}/children/{childId}/cancel-delete
```

**只有创建者能撤销**，返回最新的档案详情（三个待删除字段清空、`canCancelDelete=false`、
`canEdit` 等权限按正常规则恢复）。

这不是"恢复档案"接口——档案从没被移出家庭，撤销只是清掉状态。家庭本身处于冷静期时
也允许撤销（与家庭删除的撤销同一口径：数据保护优先于流程严格）。

| 场景 | HTTP | code |
|---|---|---|
| 不是创建者 | 403 | `3007` |
| 当前不在待删除状态 | 409 | `5017`（并发撤销/刚被清理时也会走到这里） |
| 档案不存在 | 404 | `4005` |
| 不是该家庭成员 | 404 | `4004` |

### 3.4 设置称谓

```
PUT /api/families/{familyId}/children/{childId}/relations/{memberId}
{ "relation": "妈妈" }
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `relation` | 否 | `null` 或空串 = **清除**（落库 `NULL`，显示"家庭成员"）。否则必须是固定候选之一：`爸爸` / `妈妈` / `爷爷` / `奶奶` / `外公` / `外婆` / `哥哥` / `姐姐` / `弟弟` / `妹妹` / `家人`（前端「其他」落库成 `家人`）；`本人` 仅供小孩绑定时系统写入，不开放给用户选 |

响应是最新的档案详情（整包），前端直接 `setData`，不用自己 merge。

**称谓是"成员 × 宝宝"的一条记录，不是成员字段**（02 §1）。一家两个孩子时，
"妈妈"对两个孩子各是一条；改一个不会影响另一个。

| 谁能改 | 范围 |
|---|---|
| 创建者 | 任何成员（含自己） |
| 家长 / 小孩 | **都不能改**，自己那条也不行 |

> 02 §S8 原文是"仅创建者"，中间落地时曾放宽成"家长可改自己"（F23）。现在收回来了：
> 编辑页的称谓区整块只对创建者渲染，普通成员页面上没有入口；服务端若还留着
> "自己那条能改"的旁路，就是"前端藏了、接口开着"，两处判定永远对不上。
> 代价是爸爸想把自己标成"爸爸"得找创建者设——这是当前产品选择，不是权限 bug。

写入是 **upsert**：先 `UPDATE` 活跃行、影响 0 行再 `INSERT`。不用 `REPLACE INTO`——
那是"删一行再插一行"，会把自增 id 换掉，`created_at` / `created_by` 也就丢了"谁先设的"。

**存量不屈从**：候选白名单只约束新写入；历史数据里已有的自定义称谓（如"干妈"）照常读出来显示，
只是不能改回这类值——路径是选一个候选或清除。

| 场景 | HTTP | code |
|---|---|---|
| 家长 / 小孩改称谓（含自己那条） | 403 | `3007` |
| 称谓 >10 字 | 400 | `1027` |
| 称谓不在候选里 | 400 | `1042` |
| `memberId` 不在该家庭 | 404 | `4008` |
| 档案不存在 | 404 | `4005` |
| 宝宝正在删除中 | 403 | `3020` |
| 家庭已申请删除 | 403 | `3012` |


### 3.5 解绑小孩账号

```
DELETE /api/families/{familyId}/children/{childId}/binding
```

**只有创建者能做**。响应是**最新的档案详情**（`boundAccount` 变 `false`，`canUnbind` 变 `false`）。

一次做三件事，必须在同一事务里：

1. 解除 `child_account_binding`（`deleted_seq = id`）
2. 清掉这个宝宝名下的 `family_member_child_relation`（含绑定自动写入的"本人"）
3. **把那个账号请出家庭**：成员行 `status='removed'`、`exit_reason='unbind'`，并重算 `member_count`

#### 为什么连带把人请出家庭

kid 加入这个家庭的全部意义就是"我是这个孩子"（02 §S7）。只解绑不移人，他会停在
"进了家庭但什么都没有"的状态里——而这正是 S7 的简化流程要消灭的中间态。
要回来就重新邀请，跟第一次一样。

#### 解绑不是删档

- **内容不跟着人走**：那个孩子发过的日记留在家庭里，作者仍是他，昵称照常显示。
  与「移除成员」同一口径。
- **档案还在**：解绑后可以重新绑定（可以是同一个账号）。`ux_binding_child` 与
  `ux_binding_user` 都在 `deleted_seq` 上，逻辑删除的行不挡路。
- 想连档案一起删，用 §3.3。

| 场景 | HTTP | code |
|---|---|---|
| 不是创建者 | 403 | `3007` |
| 这个档案没有绑定账号 | 409 | `5010` |
| 宝宝正在删除中 | 403 | `3020` |
| 家庭已申请删除 | 403 | `3012` |
| 档案不存在 | 404 | `4005` |
| 不是该家庭成员 | 404 | `4004` |

> `5010` 出现在并发下另一个端刚解过绑。前端拿到它应该重拉详情（那时 `boundAccount` 已经是 `false`），
> 不必当成失败提示。

## 4. 成员列表

```
GET /api/families/{familyId}/members
Authorization: Bearer <token>
```

无查询参数，不分页：一家最多 20 人（`maxMembers`）。

### 响应 `data`

裸数组，元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `memberId` | number | 成员行 ID，**移除时用它**（不是 `userId`） |
| `userId` | number | 账号 ID |
| `username` | string | 系统用户名（`user_12345678` 这种） |
| `nickname` | string \| null | 用户没设昵称就是 `null`，前端回退显示 `username` |
| `role` | string \| null | 权限档位 `parent` / `relative` / `kid`。**只有创建者看得到**，其他成员（含自己那一行）一律 `null` |
| `isOwner` | boolean | 是不是创建者。**所有人都看得到**——"谁是创建者"是家里人人都知道的事实，藏了反而解释不了"为什么他能删家庭" |
| `joinedAt` | number | 加入时间（UTC 毫秒） |
| `mine` | boolean | 是不是我 |
| `canRemove` | boolean | **服务端算好的**，false 的条目不要画移除按钮 |
| `relations` | array | 该成员与每个宝宝的身份关系，可为空数组 |

`relations[]` 的元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `memberId` | number | 属于哪个成员 |
| `childId` | number | 哪个宝宝 |
| `childName` | string | 宝宝名 |
| `relation` | string \| null | `"妈妈"` / `"外婆"` / `"本人"`……；`null` 表示没设，显示"家庭成员" |

### 规则

- **排序固定**：创建者第一（按 `isOwner`，不是 `role`），其余按 `joinedAt` 升序。前端不要自己排——
  "谁是创建者"在成员列表里必须一眼可见，排序漂移会让人以为创建者变了
- `canRemove` 的真相是：**我是创建者 且 对方不是创建者 且 不是我自己**。
  创建者不能移除自己（他要么转让、要么删除家庭），所以那一条恒为 `false`
- 一个成员对两个宝宝可以有两条关系（妈妈对两个孩子都是"妈妈"），所以 `relations` 是数组而不是字段
- 只读，**不要求家庭 `writable`**：冷静期里也要能看到"还有谁在这个家"
- 非成员 → `404/4004`

## 5. 移除成员 / 主动退出

### 移除

```
DELETE /api/families/{familyId}/members/{memberId}
Authorization: Bearer <token>
```

无请求体、无响应体（`data: null`）。

规则：

- 仅创建者。`parent`/`kid` 调 → `403/3007`
- **不能移除创建者**（包括自己）→ `403/3010`。文案是"请先转让或删除家庭"
- 只能移除 `active` 成员。成员已经不在列表里 → `404/4008`；
  两个人同时点移除时，后到的也拿到 `404/4008`（不是 409：人都查不到了，说"冲突"是错的口径）
- **不删行**：`status='removed'`、`exit_reason='kicked'`、`left_at` 落库。
  被移除者的日记全部保留——他写的内容不会因为被踢出家庭而消失
- 移除后 `family.member_count` 重算成实时值

### 退出

```
POST /api/families/{familyId}/leave
Authorization: Bearer <token>
```

无请求体、无响应体。

规则：

- **创建者不能退出** → `403/3010`。owner 没有退出路径（02 §4 S10），他只能转让或删家庭。
  这不是"还没做"，是设计：一个家庭不能没有主人
- **冷静期（`frozen`）里仍然可以退出**。退出是账号权利，不该被家庭状态锁住 7 天（02 §6）。
  这是全部写操作里唯一的例外——所以 `leave` 的家庭鉴权走的是 `writable=false`
- 已经是非成员（包括已退出过）→ `404/4004`
- 退出后行保留：`status='left'`、`exit_reason='left'`
- 重新加入 = **一条新的成员记录**，`ux_member(family_id, user_id, deleted_seq)` 靠
  `deleted_seq` 区分历史行

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是该家庭成员 / 家庭不存在 | 404 | `4004` |
| 家庭已申请删除（移除成员） | 403 | `3012` |
| 不是创建者（移除） | 403 | `3007` |
| 目标是创建者 / 创建者想退出 | 403 | `3010` |
| 成员不存在或已离开 | 404 | `4008` |

## 6. 角色 × 权限矩阵

家长的权限不再是一组"二元折叠"的开关（`allowParent` / `allowKid`），而是一张**角色 × 权限**的表：
角色来自本家庭的 `family_role`（名字固定、**不能增删**，家庭只能改权限），权限点以
`FamilyService.SWITCHABLE_PERMS` 为准（当前 8 项，与迁移里的 `family_role_template_permission` 行数一致）。

### 读取

```
GET /api/families/{familyId}/role-permissions
Authorization: Bearer <token>
```

**任意成员可读**（前端要据此渲染按钮），冷静期也能读。

```json
{
  "roles": [
    { "roleCode": "parent",   "roleName": "家长", "sortOrder": 1 },
    { "roleCode": "relative", "roleName": "亲友", "sortOrder": 2 },
    { "roleCode": "kid",      "roleName": "小孩", "sortOrder": 3 }
  ],
  "permissions": [
    { "roleCode": "parent",   "permCode": "child.edit",      "allow": true },
    { "roleCode": "parent",   "permCode": "growth.edit",     "allow": true },
    { "roleCode": "parent",   "permCode": "vaccine.edit",    "allow": true },
    { "roleCode": "parent",   "permCode": "diary.post",      "allow": true },
    { "roleCode": "parent",   "permCode": "diary.comment",   "allow": true },
    { "roleCode": "parent",   "permCode": "diary.like",      "allow": true },
    { "roleCode": "parent",   "permCode": "diary.delete.own","allow": true },
    { "roleCode": "parent",   "permCode": "comment.delete.own","allow": true },
    { "roleCode": "relative", "permCode": "child.edit",      "allow": false }
  ]
}
```

`permissions` 是**按「角色顺序 × 权限顺序」拍平的格子**，正常 3 × 8 = 24 行。顺序固定，前端整包渲染不会跳。

- `roles` 的顺序由 `family_role.sort_order` 决定，**前端不要写死 3 个**：角色是数据，将来加第 4 个不该改前端
- 角色名（`roleName`）**由服务端给**：它存在 `family_role` 里，前端硬编码一份中文就会和后台对不上
- `owner` **不在** `roles` 里：创建者恒有全部权限，不进配置表

### 更新

```
PUT /api/families/{familyId}/role-permissions
Authorization: Bearer <token>
Content-Type: application/json
```

```json
{ "permissions": [ { "roleCode": "kid", "permCode": "diary.post", "allow": false } ] }
```

响应是**更新后的全集**（同 GET），前端不必自己合并。

规则：

- 仅创建者 → 否则 `403/3007`
- **逐格覆盖**：只改传上来的格子，没传的保持原样。所以前端可以只提交改过的那几格
  （配置页一屏 21 格，整包回传会把并发下别人刚改的值覆盖掉）
- `roleCode` 不在本家庭 `family_role` 里 → `400/1020`（不是静默忽略）
- `permCode` 不在那 7 项里 → `400/1020`
- 一次提交里**有任何一格是空的** → `400/1020`，不做部分成功
- 创建者恒有全部权限，配置表里即使把「家长·发日记」关掉，他自己照样能发
- 家庭 `frozen` → `403/3012`

### 6.1 改成员角色

```
PUT /api/families/{familyId}/members/{memberId}/role
Authorization: Bearer <token>
Content-Type: application/json

{ "roleCode": "relative" }
```

响应 `data` 为空对象。

- 仅创建者 → 否则 `403/3007`
- `roleCode` 必须是本家庭 `family_role` 里有的 → 否则 `400/1020`。传 `owner` 也是 `1020`：没有这个角色
- **目标是创建者自己那一行 → `403/3011`**：创建者变更只能走转让（§7），改角色会把"谁是这个家的主人"变成可以随手改的字段
- 成员已离开 / 不存在 → `404/4008`
- 家庭 `frozen` → `403/3012`

改角色是**立即生效**的：同一秒内该成员的下一个写请求就按新档位判定。
不做"改完等对方确认"——那会让创建者以为改失败了。


## 7. 转让创建者

```
POST /api/families/{familyId}/transfer
Authorization: Bearer <token>
Content-Type: application/json
```

```json
{ "targetMemberId": 12 }
```

无响应体（`data` 为 `null`）。

**用 `memberId` 而不是 `userId`**：同一账号被移除后重新加入会有新的成员行，`userId` 相同而
`memberId` 不同，用 `userId` 转让会命中一条已离开的行（404）。

### 规则

| 项 | 规则 | 违反时 |
|---|---|---|
| 谁能发起 | 仅 `owner` | `403/3007` |
| 可转给谁 | **仅 `parent` 的 active 成员** | `relative` / `kid` → `403/3011`；不存在/已离开 → `404/4008` |
| 转给自己 | 不允许 | `400/1023` |
| 家庭状态 | 必须 `active` | frozen/purging → `403/3012` |
| 对方同意 | 不需要（家庭内信任），但**前端必须弹窗写清"你将失去管理权限"** | — |

### 一个 UPDATE 就完了

```
UPDATE family
   SET owner_member_id = 目标, updated_at = now
 WHERE id = :familyId AND owner_member_id = :当前owner AND deleted_seq = 0
```

创建者身份**只有 `family.owner_member_id` 一个来源**，成员行的 `role` 完全不动（转让后双方都还是 `parent`）。
早先的做法是「先降后升」两步改 `role`，那是被 `ux_member_owner`（`UNIQUE(family_id) WHERE role='owner'`）
逼出来的——而那个索引本身就是"两份事实"的产物，已随 V13 一并 DROP。

CAS 影响 0 行 → `409/5009`，说明期间家庭被删或创建者已被别人转走，前端刷新即可。

### 错误

| HTTP | code | 场景 |
|---|---|---|
| 400 | 1023 | 转给自己 |
| 403 | 3007 | 不是创建者 |
| 403 | 3011 | 目标是小孩 |
| 403 | 3012 | 家庭已进入冷静期（想转让就先撤销删除） |
| 404 | 4008 | 目标成员不存在或已离开 |
| 404 | 4004 | 非成员访问 |
| 409 | 5009 | 并发转让 / 目标刚被移除 |

## 8. 删除家庭：申请 → 冷静期 → 二次确认

删除**不是一个动作**，是两次确认加一段 7 天只读期。第一下点击之后数据一条都不动，
否则"7 天后才能删"就没有意义了（02 §1 · S11）。

```
active ──① delete-request──> frozen ──② 满 7 天 + delete-confirm──> purging ──③ 后台遍历──> 逻辑删除
   ↑                             │
   └────── delete-cancel ────────┘
```

| 阶段 | 谁看到什么 | 能做什么 |
|---|---|---|
| `active` | 正常 | 全部 |
| `frozen` | **全部成员仍可见**，`writable=false` | 创建者撤销/确认；**任何成员可以退出**（唯一例外） |
| `purging` | **所有人都看不到**（成员已被移出） | 无。所有接口 404 |

### 8.1 删除状态

```
GET /api/families/{familyId}/deletion
```

```json
{
  "familyId": 7, "name": "我们家", "status": "frozen",
  "freezeAt": 1797000000000, "purgeAvailableAt": 1797604800000,
  "remainingSeconds": 604800, "emptyFamily": false,
  "canCancel": true, "canConfirm": false
}
```

任何成员都能读（冷静期横幅对全家可见）。非成员 `404/4004`。

`remainingSeconds` / `canCancel` / `canConfirm` **都是服务端算的**，前端倒计时只是把这个数往下拨。
自己用 `status==='frozen' && 天数>=7` 重算一遍，就是同一条规则写两处，必有一处先漂移。

### 8.2 申请删除

```
POST /api/families/{familyId}/delete-request
```

```json
{ "confirmName": "我们家" }
```

响应同 8.1。

| 项 | 规则 | 违反时 |
|---|---|---|
| 谁能申请 | 仅 `owner` | `403/3007` |
| `confirmName` | 必须与家庭名**完全一致**（去首尾空白） | `400/1022`，message 里带正确名称 |
| 家庭状态 | 必须 `active` | 已冻结 → `409/5009`（**不刷新冷静期**） |
| 冷静期 | `family_purge_delay_days`，默认 7，强制夹在 7–30 | — |
| 空家庭 | 无日记 + 无档案 + 无其他 active 成员 → `purgeAvailableAt = now`，跳过冷静期 | — |

`purgeAvailableAt` 是**申请时快照写入**的，不在查询时用 `freeze_at + 当前配置` 现算。
现算的话，管理员把 7 天改成 3 天会让一批已冻结的家庭瞬间满足删除条件。

同一个事务里还要做：`UPDATE family_invite SET status='revoked' WHERE family_id=? AND status='pending'`。
漏了这一步，冷静期里还能有人接受邀请进来，一进门就看到"该家庭已申请删除"——邀请是创建者自己发的。

### 8.3 撤销

```
POST /api/families/{familyId}/delete-cancel
```

响应同 8.1（`status` 变回 `active`）。

- 仅 `owner`；必须处于 `frozen`
- **只要还没二次确认，任何时候都能撤销**，满了 7 天也能——数据保护优先于流程严格
- 清空 `freeze_at` / `freeze_by` / `purge_available_at` 三个字段
- **不恢复**被撤销的邀请：撤销后"一堆过期邀请突然复活"，比"重新邀请一次"更难解释

`status` 不是 `frozen` → `409/5009`。

### 8.4 二次确认

```
POST /api/families/{familyId}/delete-confirm
```

响应同 8.1（`status` 变 `purging`）。

同步部分只有一个短事务，**不做数据遍历**：

```
1. UPDATE family SET status='purging', purge_confirm_at=now
     WHERE id=? AND status='frozen' AND purge_available_at <= now     ← CAS
2. UPDATE family_member SET status='removed', exit_reason='family_purged'
     WHERE family_id=? AND status='active'                            ← 含创建者自己
3. UPDATE family SET member_count = 0
4. UPDATE family_invite SET status='revoked' WHERE status='pending'
```

第 1 步把「状态正确」和「已到期」放进**同一条 WHERE**。分开写会出现"检查时刚到期、
写入时被撤销"的窗口，而这个窗口的代价是"撤销了还是被删了"。

第 2 步是**「所有人都看不到」的确切时刻**：成员关系一断，所有访问都落到 404（含创建者自己）。
先移成员、再删数据——反过来的话，遍历期间成员还能进家庭，看到的是一条条消失的记录。

| HTTP | code | 场景 |
|---|---|---|
| 403 | 3007 | 不是创建者 |
| 403 | 3013 | 冷静期未满，message 带剩余秒数 |
| 404 | 4004 | 非成员，或已进入 `purging`（成员已被移出） |
| 409 | 5009 | 状态已变更（刚被撤销 / 并发确认） |

**重复确认**：家庭已在 `purging` 时，创建者已经不是成员了，所以是 `404/4004` 而不是幂等 200。
前端拿到 404 的含义是"这个家庭已经不在你名下了"。

### 8.5 后台遍历

`purging` 之后 `FamilyPurgeJob` 每分钟跑一轮，一次清一个家庭，每批 200 行：

```
loop（单家庭最多 200 轮）:
  1. diary        → deleted_seq = id（连带 diary_image 跟着日记走，不单独删）
  2. diary_like / diary_comment → deleted_seq = id
  3. file_asset   → status='recycled', purge_at = now + file_retention_days
  4. child / child_account_binding / family_member_child_relation / family_invite → deleted_seq = id
  5. 这一轮一行都没动？→ 校验无残留 → family.deleted_seq = id
```

- 每步都是「把 `deleted_seq=0` 的改成 `id`」，**天然幂等**。进程挂了重启后扫
  `status='purging' AND deleted_seq=0` 接着跑，不重不漏——**不需要进度表，状态本身就是进度**
- 图片进回收站而不是直接删盘：还要留 `file_retention_days`（默认 30 天）给客服兜底，
  物理删盘仍由回收站清理任务统一做
- `family_permission_switch` **不删**：它没有 `deleted_seq` 列，设计上就不参与逻辑删除
  （家庭都不可见了，开关留着无害），删它属于物理删除

### 8.6 前端接入

```
成员页 →「家庭管理」→ GET /api/families/{id}/deletion + GET /members
                      ├─ active：转让创建者（从 parent 成员里选）、删除家庭（输入家庭名）
                      ├─ frozen：倒计时 + 撤销删除；canConfirm 时才放开「永久删除」
                      └─ 非 owner：只显示"只有创建者可以管理"
首页横幅 →「去处理」只画给 `isOwner`（家人点进去只能看到置灰按钮）
```

四个坑：

1. **不要自己算剩余天数**。服务端给 `remainingSeconds`，前端每秒减 1 即可；
   倒到 0 时把 `canConfirm` 打开——服务端此刻也会允许确认，两边口径一致。
2. **空家庭的 `remainingSeconds` 恒为 0**（跳过冷静期），此时不要显示"还剩 0 天"。
3. **申请删除的 `confirmName` 不是可选的礼貌字段**。几年照片一次误触全没，
   输入名字足够慢到能让人反应过来。
4. **`delete-confirm` 成功后要 `reLaunch` 回首页**：这个家庭已经不在任何人的列表里了，
   `navigateBack` 回到的是成员页，那边下一次请求就是 404。

## 9. 前端接入顺序

```
0. GET  /api/families                      → families[]（空则进创建引导）
   ├─ 非空：取 families[0].familyId 当"当前家庭"，取 children[0].id 当"当前宝宝"
   └─ 空：  POST /api/families { name }     → familyId
1. POST /api/families/{familyId}/children   → childId（家庭没有宝宝时）
2. POST /api/families/{familyId}/diaries    → 见 diary.md
```

四个要点：

1. **"当前家庭/当前宝宝"要落本地缓存，但每次启动仍要 GET 一次**：用户可能在别的设备上
   被移出家庭，缓存的 `familyId` 会变成 404/4004。拿到列表后校验缓存 id 是否还在列表里，
   不在就重置为 `families[0]`。
2. **别用 `families.length` 判断配额**，用 `quotaUsed >= quotaLimit`。两者在"被邀请加入多个家庭"
   的用户身上会不一致。**再先判 `quotaLimit === 0`**：这时是"没权限"而不是"建满了"，
   按钮应显示「加入家庭」并说明需要创建者邀请，不是禁用态。
3. **`writable=false` 时禁用发布入口**（不是隐藏），并在页面顶部给"该家庭已申请删除，仅可查看"的横幅。
4. **宝宝的字段名是 `id`**，不是 `childId`；发日记时这个值要放进请求体的 `childId`。
   这处不对称照抄会拿到 400/1008。

`403/3008` 不要给"重试"按钮——重试永远不会成功。配额 0 引导"联系家人邀请你加入"，
配额已满引导"先解散一个家庭"（服务端文案已按两种情况分开，前端照 `quotaLimit` 提前拦截即可）。

### 成员与开关的接入顺序

```
成员页   GET  /api/families/{id}/members
         └─ 只给 canRemove=true 的条目画「移除」（false 的点了必然 403/3010 或 3007）
         └─ 移除成功后把这一条从本地列表摘掉，并更新 memberCount
设置页   GET  /api/families/{id}/role-permissions   → 角色 Tab + 7 行格子
         PUT  /api/families/{id}/role-permissions   → 只提交变过的格子
         └─ 返回的是全集，直接 setData，不要自己 merge
成员角色 PUT  /api/families/{id}/members/{memberId}/role  → 三选（家长/亲友/小孩，无 owner）
「退出家庭」只有在 !isOwner 时才渲染
         └─ 创建者看到的是「转让 / 删除家庭」，不是「退出」
家庭管理 GET /api/families/{id}/deletion            → status / 倒计时 / can*
         POST /api/families/{id}/delete-request    → 输入家庭名
         POST /api/families/{id}/delete-cancel     → 撤销
         POST /api/families/{id}/delete-confirm    → canConfirm 时才可点
```

三个坑：

1. **移除用 `memberId` 不用 `userId`**。同一个账号被移除后又重新加入，会有两条成员行，
   `userId` 相同而 `memberId` 不同——用 `userId` 删会命中旧行（不存在的 active 行），拿到 404。
2. **`canRemove` 不要自己算**。它包含"对方是不是创建者""是不是我"两个条件，
   前端重算一次就多一处会漂移的规则。
3. **开关关掉之后，前端要真的不画按钮**（不是点了报 403）。`403` 在小程序里的语义是
   "这个按钮本来就不该出现"，弹 toast 只会让用户以为 App 坏了。
