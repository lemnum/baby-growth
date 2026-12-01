# 家庭与宝宝档案

2 个接口，都在 `/api/families` 下，都需要 `Authorization: Bearer <token>`。

```
POST /api/families                     建家庭（当前用户成为 owner）
POST /api/families/{familyId}/children 加宝宝档案（仅 owner）
```

> **本期没有"查家庭"的接口**：既没有 `GET /api/families`（我加入了哪些家庭），也没有
> `GET /api/families/{id}`（家庭详情）、成员列表、邀请、权限开关读写。
> 建完家庭拿到 `familyId` 只能自己存着——见 [README](README.md) §7 第 4 条，接小程序前必须先补。

## 1. 创建家庭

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

### 一个事务里做的事

```
1. 校验名称（1–20）
2. 配额：已加入的有效家庭数 ≥ 上限 → 403/3008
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

## 2. 添加宝宝档案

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

## 3. 前端接这两个接口的顺序

```
1. POST /api/families { name }            → familyId
2. POST /api/families/{familyId}/children → childId
3. POST /api/families/{familyId}/diaries  → 见 diary.md
```

第 1 步在服务端不返回家庭详情，第 2 步不返回宝宝详情。新用户引导流程里如果需要展示刚建好的家庭名，
**用请求里的 `name` 自己回填**，不要造一个"再查一次"的轮询。

`403/3008`（配额满）应当引导"联系管理员"，不要给"重试"按钮——重试永远不会成功。
