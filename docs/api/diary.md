# 成长日记与时间轴

2 个接口，都挂在 `/api/families/{familyId}/diaries` 下，都需要 token。

```
POST /api/families/{familyId}/diaries  发布（childId 在 body）
GET  /api/families/{familyId}/diaries  时间轴（childId 在 query，游标分页）
```

> **familyId 在路径里，`childId` 在参数里，两个都必须属于同一家。** 服务端会反查
> `child.family_id == 路径 familyId`，不相等直接 `404/4005`。
> 不信任"前端各传一个"是硬规则：否则我是 A 家成员，用 A 的 familyId + B 的 childId 就能往别人家孩子名下写日记。

## 1. 发布日记

```
POST /api/families/{familyId}/diaries
Authorization: Bearer <token>
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `childId` | number | 是 | 必须属于路径里的 `familyId` |
| `title` | string | 否 | 去空格后 ≤ 60 字 |
| `content` | string | 否 | 去空格后 ≤ 2000 字。**注意出参里叫 `textContent`** |
| `imageCount` | number | 否 | 0–9，默认 0。本期只记数量，没有图片上传 |
| `postTime` | number | 否 | UTC 毫秒，不能晚于当前时间；空则取服务端当前时间 |
| `requestId` | string | 否 | 幂等键，8–64 位字母/数字/`_`/`-`。**强烈建议传**，见 §3 |

`title` / `content` / `imageCount` **至少有一项非空**（`imageCount > 0` 也算）。

```json
{
  "childId": 3,
  "title": "第一次自己拿勺子",
  "content": "今天午饭时她自己抢过勺子",
  "imageCount": 0,
  "postTime": 1764580000000,
  "requestId": "9f1c2a7e-4b3d-4c88-a1f0-2d6e5b7c8a91"
}
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaryId` | number | 新日记 ID |

```json
{ "code": 0, "message": "ok", "data": { "diaryId": 21 } }
```

### `postTime` 的两个用途

| 场景 | 传什么 |
|---|---|
| 正常发布 | 不传（服务端取 `now`） |
| **补录**（"三个月前的照片"） | 传当时的时间戳 |

业务时间（`post_time`）与创建时间（`created_at`）是**两列**。混用会让补录彻底打乱时间线——
把三个月前的日记按"今天创建"排序，用户会以为丢了一条。

`postTime` 晚于当前时间一律拒（`1012`），不留"5 分钟时钟漂移"窗口：客户端时钟不可信。

### 鉴权与校验顺序

```
L1 拦截器 token                        → 401/2001
L2 家庭成员(familyId, me)              → 404/4004
L2' 家庭 frozen/purging                → 403/3012
L2'' childId 属于 familyId             → 404/4005
L3 家庭开关 diary.post（创建者恒通过） → 403/3007
   内容校验                            → 1008 / 1009 / 1010 / 1011 / 1012
```

`role='parent'` / `role='kid'` 受 `family_permission_switch.diary.post` 约束，创建者不受约束。

### 审核状态（本期是桩）

落库时 `audit_status` 直接写 `'pass'`。

真实实现要接腾讯云文本/图片审核，四态（提交中 / 通过 / 拒绝 / 超时转异步）：
提交时先写 `'auditing'`，审核回来再 CAS 回填。**表已经支持 `auditing` 中间态，接的时候不用改表**，
但那时"发布接口是否同步等审核结果"会变成一个契约变更（当前是同步返回 `diaryId`）。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是家庭成员 | 404 | `4004` |
| 宝宝档案不存在或不属于该家庭 | 404 | `4005` |
| 家庭已申请删除 | 403 | `3012` |
| 被关闭发日记权限 | 403 | `3007` |
| 标题/正文/图片全空 | 400 | `1008` |
| 标题超长 / 正文超长 / 图片超 9 张 | 400 | `1009` / `1010` / `1011` |
| `postTime` 在未来 | 400 | `1012` |
| `requestId` 格式非法 | 400 | `1013` |
| 幂等键被另一请求占用（结果未回填） | 409 | `5002` |

## 2. 时间轴（游标分页）

```
GET /api/families/{familyId}/diaries?childId=3&limit=10&cursorTime=1764580000000&cursorId=21
Authorization: Bearer <token>
```

### 查询参数

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `childId` | number | 是 | — | 必须属于该家庭 |
| `limit` | number | 否 | 10 | 上限 50，超过按 50 算；≤0 按 10 算 |
| `cursorTime` | number | 否 | — | 上一页最后一条的 `postTime` |
| `cursorId` | number | 否 | — | 上一页最后一条的 `id` |

`cursorTime` / `cursorId` **要么都不传（第一页），要么都传**。

### 响应 `data`

`data` 是**裸数组**，元素结构（`DiaryCard`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 日记 ID，下一页的 `cursorId` |
| `title` | string \| null | |
| `textContent` | string \| null | **请求里叫 `content`，这里叫 `textContent`** |
| `imageCount` | number | 图片数量。本期没有图片 URL |
| `likeCount` | number | 恒 0（点赞未实现） |
| `commentCount` | number | 恒 0（评论未实现） |
| `postTime` | number | UTC 毫秒，排序键，下一页的 `cursorTime` |

```json
{ "code": 0, "message": "ok", "data": [
  { "id": 21, "title": "第一次自己拿勺子", "textContent": "今天午饭时她自己抢过勺子",
    "imageCount": 0, "likeCount": 0, "commentCount": 0, "postTime": 1764580000000 },
  { "id": 18, "title": "补录：满月", "textContent": "三个月前的照片",
    "imageCount": 0, "likeCount": 0, "commentCount": 0, "postTime": 1756800000000 }
]}
```

### 排序与翻页

```sql
ORDER BY post_time DESC, id DESC
LIMIT #{limit}

-- 非第一页时追加：
AND (post_time < #{cursorTime} OR (post_time = #{cursorTime} AND id < #{cursorId}))
```

- **不用 OFFSET**。翻到第 20 页时 OFFSET 要扫 200 行，且期间有新日记插入会重复/漏条。
- **`id` 是第二排序键**，必须有：同一毫秒发两条（补录很容易撞），只按 `post_time` 翻页会漏。
- **是否到底**靠"返回条数 < `limit`"判断，**没有 `hasMore` 字段，也没有 `total`**。
  返 10 条就继续翻，返 9 条就是到底了。

前端的下一页请求：

```
cursorTime = 本页最后一条.postTime
cursorId   = 本页最后一条.id
```

### 可见性

```sql
WHERE child_id = #{childId}
  AND deleted_seq = 0
  AND status = 'normal'
  AND (audit_status = 'pass' OR author_user_id = #{me})
```

审核未通过的日记**只有作者自己看得到**。本期审核是桩（全 `pass`），这条 `OR` 是为接入审核后准备的，
不是死代码——写反了会导致"审核中被拒的内容对全家可见"。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是家庭成员 | 404 | `4004` |
| 宝宝档案不存在或不属于该家庭 | 404 | `4005` |
| 无 token / 过期 | 401 | `2001` |

> 时间轴**不校验 `frozen`**：家庭申请删除后进入只读期，成员仍可翻看历史（`writable=false` 只拦写操作）。

## 3. 幂等（`requestId`）

**同一个 `requestId` 只会产生一条日记。** 前端进发布页时生成一个 UUID（8–64 位），
重试、自动重发、用户手点"再试一次"都复用**同一个**值，直到发布成功离开页面。

服务端行为：

| 情况 | 结果 |
|---|---|
| 首次提交 | 正常建日记，`requestId` 与 `diaryId` 一起记进 `idempotency_key`（保留 24h） |
| 再次提交，首次已成功 | **不新建**，直接返回首次的 `diaryId`（`200`，body 与首次完全一致） |
| 并发提交，对方结果还没回填 | `409/5002`，前端隔 1–2 秒重试一次；重试会命中上一种情况 |
| 不传 `requestId` | 每次都是新日记（兼容老客户端，但**不推荐**） |

三条语义边界，前端不要理解错：

1. **不是"内容去重"**：换个 `requestId`，同样的标题正文可以发两条。刻意如此——用户就是想发两条一样的，也是他的权利。
2. **24 小时后失效**：过期后再用同一个 key 会当成新请求（正常建一条）。所以不要拿固定字符串当 key
   （比如用 `childId` 拼一个），否则第二天就"失效"了。每次进页面生成一次是对的。
3. **命中幂等时返回的是首次的 `diaryId`**，即使那条日记之后被删了。前端拿到 id 后如果查不到内容，刷新时间轴即可，
   不要重发。

实现细节（给维护者）：判断靠 `idempotency_key` 的唯一索引 `ux_idem(user_id, idem_key)`，
插入成功 = 首次，插入失败 = 重复；后续写入放在事务最后一条，撞键时前面那条日记随之回滚，
不会留下孤儿数据。用例层用一个内部异常把"撞键"从 `TransactionTemplate` 里带出来再回查——
因为 Spring 对 SQLite 的唯一键冲突没有统一异常类型（错误码 19 会落成 `UncategorizedSQLException`）。

## 4. 前端接入要点

```
时间轴页 onLoad
  ├─ 首屏：GET .../diaries?childId=3&limit=10
  ├─ 上拉：带 cursorTime + cursorId 再请求，返回 < 10 条 → 显示"没有更多了"
  └─ 下拉刷新：清空游标，重新拉第一页（不要用 cursor 反着翻）
发布页
  ├─ onLoad 生成一次 requestId（UUID），整个页面生命周期内不变
  ├─ 本地草稿先存（弱网/审核失败会丢内容）
  ├─ POST .../diaries（带 requestId）
  ├─ 409/5002 → 隔 1-2 秒用同一个 requestId 重试（不要换 key）
  └─ 200 → 拿 diaryId 回时间轴并插到首位（不要整页重拉）
```

四个坑：

1. **请求字段 `content`，响应字段 `textContent`**。照抄出参去发请求会得到"标题、正文、图片至少填一项"（`1008`）。
2. **`requestId` 每次进发布页生成一次，重试必须复用**。换了 key 就是新请求，弱网连点照样出两条。
   同时按钮仍要做防抖 + 请求中禁用——服务端幂等是兜底，不是替代。
3. **补录要用 `postTime`，不要靠"以后排序"**。列表严格按 `post_time` 排，补录的日记会插到历史位置，
   不会出现在顶部——这是设计行为，不是 bug。
4. `imageCount` 只是数字。**本期没有图片上传接口**，也没有 `imageIds`，列表里拿不到图片地址。
   要显示图片得等文件模块（`POST /api/files/upload` + `diary_image` 绑定）落地。
