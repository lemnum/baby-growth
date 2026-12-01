# 家庭与宝宝档案

3 个接口，都在 `/api/families` 下，都需要 `Authorization: Bearer <token>`。

```
GET  /api/families                     我的家庭列表（含每家的宝宝与配额）
POST /api/families                     建家庭（当前用户成为 owner）
POST /api/families/{familyId}/children 加宝宝档案（仅 owner）
```

> **本期仍缺**：`GET /api/families/{id}`（家庭详情）、成员列表、邀请、权限开关读写。
> 家庭设置页、成员管理页做不了——见 [README](README.md) §7。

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
| `quotaLimit` | number | 我能创建的家庭数上限（会员 3 / 普通 1），`-1` 表示不限 |
| `quotaUsed` | number | 我**已创建**的家庭数（不含被邀请加入的） |

`families[]` 的元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `familyId` | number | 家庭 ID |
| `name` | string | 家庭名 |
| `role` | string | 我在这个家庭的角色：`owner` / `parent` / `kid` |
| `status` | string | `active` / `frozen` |
| `writable` | boolean | `status === 'active'` 的派生值，前端**用这个判断能不能写**，别硬编码状态串 |
| `memberCount` | number | 当前有效成员数（服务端实时数，不是缓存） |
| `maxMembers` | number | 成员上限（建家庭时的配置快照） |
| `children` | array | 该家庭的宝宝，按 `birthOrder` 升序；可为空数组 |

`children[]` 的元素：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 宝宝档案 ID（注意是 `id`，不是 `childId`） |
| `familyId` | number | 所属家庭 |
| `name` | string | 姓名 |
| `gender` | string | `male` / `female` / `unknown` |
| `birthday` | string | `"YYYY-MM-DD"`，前端自己算年龄（服务端不算、不缓存） |
| `birthOrder` | number | 家庭内序号，从 1 开始 |

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "families": [
      {
        "familyId": 7,
        "name": "朵朵的家",
        "role": "owner",
        "status": "active",
        "writable": true,
        "memberCount": 3,
        "maxMembers": 20,
        "children": [
          { "id": 3, "familyId": 7, "name": "朵朵", "gender": "female",
            "birthday": "2025-06-01", "birthOrder": 1 }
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
3. **`quotaUsed` 与 `families.length` 不是一个东西。** 前者只数 `role='owner'`，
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
4. INSERT family_member（role='owner', status='active'）
5. UPDATE family SET owner_member_id = 上一步的 member.id
6. INSERT family_permission_switch × 5（默认 allow_parent=1, allow_kid=1）
```

三点说明：

- **第 3–5 步是循环引用的解法**：家庭指向 owner 成员、成员又需要 `family_id`。SQLite 没有延迟约束，
  所以 `family.owner_member_id` 必须可空，同事务"插家庭 → 插成员 → 回填"。
- **第 6 步不能漏**。不初始化开关，建家庭后设置页是空的，看着像坏了。5 个开关写死在代码里
  （`child.edit`、`diary.post`、`diary.comment`、`diary.delete.own`、`comment.delete.own`），
  不进 `sys_permission` 表——加列等于允许运行时改开关机制本身。
- **创建者恒有全部权限，不参与开关**。开关只约束 `parent` / `kid`。

### 配额

| 角色 | 默认上限 | 配置键 |
|---|---|---|
| `ROLE_MEMBER`（会员） | 3 | `default_family_limit_member` |
| 其他（普通） | 1 | `default_family_limit_normal` |

用户改配置即时生效（每次请求读 `system_config`，不缓存）。

**配额只数"自己创建的"家庭**（`family_member.role='owner'` 且 `status='active'`，家庭未删除、未 `purging`）。
作为家长/小孩**被邀请加入**的家庭不占额度——否则"进了 3 个家庭"就等于"这个人再也建不了家"。

> 缺口：08 §7.7 还要求 `sys_user_capability.cap_value` 优先于角色默认值（给单个用户单独调额度），
> 这层没接。要调某个用户的配额，目前只能改角色或改 `system_config`（会影响所有人）。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 名称为空 / 超过 20 字 | 400 | `1005` |
| 配额已满 | 403 | `3008` |
| 无 token / token 过期 | 401 | `2001` |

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
L3 角色：role = 'owner'                     → 403/3007
```

**加宝宝不是开关能开的权限**，只有创建者可以加。家长想加只能让创建者操作（或后续做转让）。

`birthOrder` 由服务端取 `COUNT(child) + 1`，前端不传。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是该家庭成员 / 家庭不存在 | 404 | `4004` |
| 家庭已申请删除 | 403 | `3012` |
| 不是创建者 | 403 | `3007` |
| 姓名 0 或 >12 字 | 400 | `1006` |
| 生日缺失 / 不是 `YYYY-MM-DD` / 晚于今天 | 400 | `1007` |

## 4. 前端接入顺序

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
   的用户身上会不一致。
3. **`writable=false` 时禁用发布入口**（不是隐藏），并在页面顶部给"该家庭已申请删除，仅可查看"的横幅。
4. **宝宝的字段名是 `id`**，不是 `childId`；发日记时这个值要放进请求体的 `childId`。
   这处不对称照抄会拿到 400/1008。

`403/3008`（配额满）应当引导"联系管理员"，不要给"重试"按钮——重试永远不会成功。
