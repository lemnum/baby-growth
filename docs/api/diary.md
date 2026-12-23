# 成长日记：发布、详情、编辑、删除、回收站、时间轴、点赞、评论

21 个接口，都挂在 `/api/families/{familyId}/diaries` 下，都需要 token。

```
POST   /api/families/{familyId}/diaries              发布（childIds 在 body，兼容单个 childId）
GET    /api/families/{familyId}/diaries              时间轴（childId 在 query，游标分页，可按月/日筛选；按关联过滤）
GET    /api/families/{familyId}/diaries/calendar     归档日历（有记录的本地日 + 条数）
GET    /api/families/{familyId}/diaries/search       关键词搜索（标题/正文，游标分页）
GET    /api/families/{familyId}/diaries/on-this-day  历史上的今天（同月日；可选 diaryId 锚定某一天的日记）
GET    /api/families/{familyId}/diaries/{diaryId}    详情（可选 childId 决定称谓/生日口径；返回 children[]）
PUT    /api/families/{familyId}/diaries/{diaryId}    编辑（标题正文整包替换，可换图、可改时刻/地点、可改关联宝宝 childIds）
DELETE /api/families/{familyId}/diaries/{diaryId}    删除（进回收站，可恢复）
GET    /api/families/{familyId}/diaries/deleted      最近删除（回收站列表）
DELETE /api/families/{familyId}/diaries/deleted      清空回收站（仅创建者，不可恢复）
POST   /api/families/{familyId}/diaries/{diaryId}/restore   从回收站恢复

POST   /api/families/{familyId}/diaries/{diaryId}/like              点赞（幂等）
DELETE /api/families/{familyId}/diaries/{diaryId}/like              取消点赞（幂等）
GET    /api/families/{familyId}/diaries/{diaryId}/likes             点赞人列表
GET    /api/families/{familyId}/diaries/{diaryId}/comments          评论列表（升序游标）
POST   /api/families/{familyId}/diaries/{diaryId}/comments          发评论 / 表情
DELETE /api/families/{familyId}/diaries/{diaryId}/comments/{id}     删评论

GET    /api/families/{familyId}/diaries/album/months               相册月份索引
GET    /api/families/{familyId}/diaries/album                      相册图片流
GET    /api/families/{familyId}/diaries/album/on-this-day/summary  相册·历史上的今天摘要
GET    /api/families/{familyId}/diaries/album/on-this-day          相册·历史上的今天图片流
```

> `deleted` 是**字面量路径**，不会被当成 `diaryId` 去解析（Spring 字面量优先于变量段）。
> `like` / `likes` / `comments` 同理：它们比 `/{diaryId}` 多一段，不会互相抢路由。

> **familyId 在路径里，`childId` 在参数里，两个都必须属于同一家。** 服务端会反查
> `child.family_id == 路径 familyId`，不相等直接 `404/4005`。
> 不信任"前端各传一个"是硬规则：否则我是 A 家成员，用 A 的 familyId + B 的 childId 就能往别人家孩子名下写日记。

> **一条日记可以关联多个宝宝（V26，`diary_child` 关联表）。**
> 发布 / 编辑里传 `childIds`（数组），老的单值 `childId` 仍然兼容并被归一化成单元素数组。
> 关联关系是**多对多**：一条日记写几个宝宝，就在这几个宝宝各自的时间轴 / 日历 / 搜索 / 相册里各出现一次，
> 但全家相册（不传 `childId`）里仍然只有一份——`diary` 表只有一行，绝不复制成多条。
> 每个宝宝都维护一个**主归属**（`childIds` 第一个元素），只用于老字段兼容与称谓缺省；
> 客户端约定：从某个宝宝首页进来发布时把入口宝宝放第一位（只要它仍被勾选就一直是主宝宝），
> 从没有入口宝宝的入口发布时放默认宝宝（家庭宝宝顺序第一个）；编辑时原主宝宝仍勾选就保持它在第一位。
> 卡片与详情里的单个 `childId` / `childName` / `myRelation` 等字段仍然保留，语义见各处说明。

三个接口的权限**不是同一套**，先看这张表再往下读：

| 操作 | 谁能做 |
|---|---|
| 看详情 | 家庭成员即可（`frozen` 冷静期也能看）；看不到的返回 404 而不是 403 |
| 编辑 | **只有作者本人**。创建者能删别人的记录，但不能改别人的措辞 |
| 改关联宝宝 | 随编辑：只有作者本人（`childIds` 只能选家庭内非待删除宝宝） |
| 删除 | 作者本人（受 `diary.delete.own` 开关约束）或家庭创建者 |
| 恢复 | 与删除**严格对称**：能删的人才能恢复 |
| 清空回收站 | **只有创建者**。它一次永久删掉全家删过的东西，包括别人删的 |
| 点赞 | **全体成员，不受任何开关约束**，`frozen` 期间除外（只读） |
| 评论 | 受 `diary.comment` 开关约束 |
| 删评论 | 创建者删任何；其他人只能删自己的，且受 `comment.delete.own` 开关约束 |

详情响应里的 `canEdit` / `canDelete` / `canLike` / `canComment` / `likedByMe` 都是**服务端算好的**，
前端直接用，别自己再判一遍。

## 1. 发布日记

```
POST /api/families/{familyId}/diaries
Authorization: Bearer <token>
Content-Type: application/json
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `childIds` | number[] | 是 | 关联的宝宝（至少 1 个），去重后逐个校验属于路径里的 `familyId` 且不在待删除期。**保持传入顺序，第一个即主归属**（客户端把入口宝宝放第一位；取消勾选入口宝宝或没有入口宝宝时把默认宝宝放第一位），服务端不按家庭顺序重排 |
| `childId` | number | 否（兼容） | 老客户端专用：等价于 `childIds: [childId]`。同时传 `childIds` 时以 `childIds` 为准 |
| `title` | string | 否 | 去空格后 ≤ 60 字 |
| `content` | string | 否 | 去空格后 ≤ 2000 字。**注意出参里叫 `textContent`** |
| `fileIds` | number[] | 否 | 已上传图片的 ID，**顺序即展示顺序**，≤ 9 张、不可重复。先调 [file.md](file.md) 上传拿 `fileId` |
| `postTime` | number | 否 | UTC 毫秒（可精确到秒/毫秒），不能晚于当前时间；空则取服务端当前时间 |
| `location` | object \| null | 否 | 地点，见下。不传 / 各项全空 = 不标地点 |
| `requestId` | string | 否 | 幂等键，8–64 位字母/数字/`_`/`-`。**强烈建议传**，见 §3 |

`location` 对象字段（来自微信 `wx.chooseLocation`，服务端不生成地图图片）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `name` | string | 是* | 地点名称，trim 后 ≤ 100 字。为空但地址非空时用 `address` 顶替 |
| `address` | string | 否 | 详细地址，trim 后 ≤ 200 字 |
| `latitude` | number | 是 | 纬度 [-90, 90] |
| `longitude` | number | 是 | 经度 [-180, 180] |

*有地点时名称（或地址）与经纬度必须齐全：只有坐标没有名称、或经纬度只传一个，一律 `400/1000`。
`location` 为 `null` 或四个字段都空表示不标地点。

`title` / `content` / `fileIds` **至少有一项非空**。

> **`imageCount` 已从请求里移除**（破坏性变更）：数量由 `fileIds.length` 决定，服务端从图里数。
> 让前端报数量，就会出现"说 3 张、实际 0 张"的记录——列表显示三个图位，点进去一张图都没有，
> 且没有任何接口能修。老客户端继续传 `imageCount` 会被忽略（不报错），日记会变成纯文字。

```json
{
  "childIds": [3, 5],
  "title": "第一次自己拿勺子",
  "content": "今天午饭时她自己抢过勺子",
  "fileIds": [41, 42],
  "postTime": 1764580000000,
  "location": {
    "name": "人民公园",
    "address": "某某路 100 号",
    "latitude": 31.2304,
    "longitude": 121.4737
  },
  "requestId": "9f1c2a7e-4b3d-4c88-a1f0-2d6e5b7c8a91"
}
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaryId` | number | 新日记 ID |
| `auditStatus` | string | 几乎总是 `auditing`：审核在后台跑，接口不等结论 |

```json
{ "code": 0, "message": "ok", "data": { "diaryId": 21, "auditStatus": "auditing" } }
```

**驳回不走这里**。异步化之后，发布接口不会返回 `400/1014`——审核结果稍后由后台回填，
用户在时间轴/详情里看到 `auditStatus=reject` 与分段原因。

### `postTime` 的两个用途

| 场景 | 传什么 |
|---|---|
| 正常发布 | 不传（服务端取 `now`） |
| **补录**（"三个月前的照片"） | 传当时的时间戳 |
| **日期选错了** | 用 [§3 编辑](#3-编辑) 的 `postTime` 改，不传就是不动 |

业务时间（`post_time`）与创建时间（`created_at`）是**两列**。混用会让补录彻底打乱时间线——
把三个月前的日记按"今天创建"排序，用户会以为丢了一条。

`postTime` 晚于当前时间一律拒（`1012`），不留"5 分钟时钟漂移"窗口：客户端时钟不可信。

### 鉴权与校验顺序

```
L1 拦截器 token                        → 401/2001
L2 家庭成员(familyId, me)              → 404/4004
L2' 家庭 frozen/purging                → 403/3012
L2'' childIds 非空且逐个属于 familyId   → 400/1000、404/4005、403/3020
L3 家庭开关 diary.post（创建者恒通过） → 403/3007
   内容校验                            → 1008 / 1009 / 1010 / 1011 / 1012 / 1018
   绑定图片（CAS，失败整条回滚）        → 1017
```

`role='parent'` / `role='kid'` 受 `family_permission_switch.diary.post` 约束，创建者不受约束。

### 审核状态（三态已落地，审核方是假实现）

流程是**事务内落库、提交后排队、接口立刻返回、后台逐步回填**：

```
事务内：INSERT diary(audit_status='auditing', title_audit_status, text_audit_status) + 绑图 + 幂等键
提交后：AuditDispatcher.submitDiary(...) → 单线程池排队
接口：  200 + auditStatus='auditing'   ← 用户可以去干别的了
后台：  审标题 → 回填 title_audit_status
        审正文 → 回填 text_audit_status
        逐张审图 → 回填 file_asset.audit_status
        最后 refreshAudit → 聚合出 audit_status（任一 reject → reject）
```

分段结论让用户知道改哪儿：详情响应带 `titleAuditStatus` / `titleAuditReason` /
`textAuditStatus` / `textAuditReason`，`images[]` 里每张图带自己的 `auditStatus` / `auditReason`。

审核调用**必须在事务外**：真实实现是一次 HTTP 往返，SQLite 单写者，塞进事务会把整库写锁住。

本地裁决由 `app.audit.mock-verdict` 控制（`pass` 默认 / `reject` / `auditing`）。
`AUDIT_PROVIDER=wechat` 时换成微信 `msgSecCheck`（免费）：`risky` → `reject`、`review` → `auditing`。
`AUDIT_PROVIDER=tencent` 时换成腾讯云 TMS：`Block` → `reject`、`Review` → `auditing`
（没有人工复审队列，先扣着，10 分钟后由超时任务放行）、调用失败一律 `auditing` 而不是驳回。
细节与配置见 [../dev/audit.md](../dev/audit.md)。

可见性三态（时间轴与详情用的是**同一条 SQL**）：

| `auditStatus` | 作者见 | 其他成员见 |
|---|:--:|:--:|
| `pass` | ✅ | ✅ |
| `auditing` | ✅（带"审核中"角标） | ❌ 404 |
| `reject` | ✅（带"未通过"角标 + 原因） | ❌ 404 |

### 图片地址分三档

`images[]` 里每张图返回三个地址（详见 [file.md §5.1](file.md)）：

| 字段 | 档位 | 用在哪 |
|---|---|---|
| `url` | 原图 | 「查看原图」、保存到相册 |
| `previewUrl` | 1280 | 详情页单图/九宫格、全屏浏览 |
| `thumbUrl` | 400 | 时间轴封面、相册宫格、编辑态宫格 |

回退链在服务端做完：缺副本时 `previewUrl` / `thumbUrl` 都等于 `url`，前端直接渲染，
**不要**再写 `thumb || preview || url` —— 漏一处，那一处就会在这张图没有副本时白屏。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是家庭成员 | 404 | `4004` |
| 宝宝档案不存在或不属于该家庭（任一 `childIds` 元素） | 404 | `4005` |
| `childIds` 缺失 / 为空数组 / 含空或非正 id | 400 | `1000` |
| 关联了正在删除中（待删除冷静期）的宝宝 | 403 | `3020` |
| 家庭已申请删除 | 403 | `3012` |
| 被关闭发日记权限 | 403 | `3007` |
| 标题/正文/图片全空 | 400 | `1008` |
| 标题超长 / 正文超长 / 图片超 9 张 | 400 | `1009` / `1010` / `1011` |
| `postTime` 在未来 | 400 | `1012` |
| `requestId` 格式非法 | 400 | `1013` |
| 内容未通过审核 | 400 | `1014`（仅**幂等重放**时：首次已判 reject，重试直接报） |
| `fileIds` 里有不存在/别人家/别人传/已被占用的图 | 400 | `1017` |
| `fileIds` 里有重复的 id | 400 | `1018` |
| 幂等键被另一请求占用（结果未回填） | 409 | `5002` |

> `1014` 之后记录**仍然存在**（`reject`），作者能在时间轴里看到并改写重提。
> 前端不要把它当成"什么都没发生"——内容已经存了，重发会多一条。

## 2. 详情

```
GET /api/families/{familyId}/diaries/{diaryId}?childId=3
Authorization: Bearer <token>
```

| 查询参数 | 必填 | 说明 |
|---|---|---|
| `childId` | 否 | 从哪个宝宝首页点进来的。若这条日记关联了该宝宝，下面单值字段 `childId` / `childName` / `childBirthday` / `authorRelation` 都按**这个宝宝**算（他是谁、对他什么称谓、他当时多大）；不传、或该宝宝不在关联里，回落主归属。老客户端不传，行为与改造前一致 |

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 日记 ID |
| `familyId` / `childId` | number | `childId` 是**当前查看视角的宝宝**（见 `?childId=`，缺省为主归属） |
| `childName` | string | 该视角宝宝的名字（一次 join 取全，前端不用再查档案） |
| `childBirthday` | string | 该视角宝宝的生日 `YYYY-MM-DD`。给详情页算「写这条时他多大」用，**年龄不落库**，前端拿 `postTime` 实时算 |
| `children` | array | 这条日记关联的**全部宝宝**，元素 `{ id, name, birthday, primary }`，按主归属优先 + 家庭宝宝顺序排；至少 1 个（详情页展示「写给 A、B」，编辑态据此回填多选）。老数据无关联行时按主归属兜底成 1 条 |
| `authorUserId` | number | 作者；不返回 nickname 之外的账号信息 |
| `authorName` | string | 作者昵称，**可能是空串**（建号时没设昵称），前端兜底"家人" |
| `mine` | boolean | 是不是我写的 |
| `title` / `textContent` | string | 可空。**响应叫 `textContent`，请求叫 `content`** |
| `imageCount` | number | 图片数量 = `images.length`（派生值，别拿它当真相） |
| `images` | array | 图片列表，已按展示顺序排好，见下 |
| `likeCount` / `commentCount` | number | 冗余计数，只由点赞/评论事务维护。删日记/恢复**不动**它们 |
| `postTime` | number | 业务时间（UTC 毫秒，可精确到秒），补录会早于 `createdAt` |
| `location` | object \| null | 地点 `{ name, address, latitude, longitude }`；没标地点为 `null`。`address` 可空 |
| `createdAt` | number | 入库时间，审计用，前端不要拿它排序 |
| `status` | string | `normal` / `hidden` / `deleted`（`deleted` 的查不到） |
| `auditStatus` | string | `pass` / `auditing` / `reject` |
| `auditRejectReason` | string \| null | 驳回原因，可直接展示 |
| `editCount` | number | 编辑过几次 |
| `canEdit` | boolean | 服务端算好：本人 + 非审核中 + 家庭可写 |
| `canDelete` | boolean | 服务端算好：家庭可写 + （本人过开关 或 创建者） |
| `likedByMe` | boolean | 我赞过没有。**单独下发**：详情页要立刻画出红心，再拉一次点赞人列表既慢又会读到旧值 |
| `canLike` | boolean | 家庭可写（`frozen` 期间为 false）。点赞没有开关，这就是全部条件 |
| `canComment` | boolean | 家庭可写 + `diary.comment` 开关允许我的角色 |

### `images` 元素

| 字段 | 类型 | 说明 |
|---|---|---|
| `fileId` | number | 文件 ID（同一条日记内唯一） |
| `url` | string | **站内相对路径**（`/files/2026/12/xxx.jpg`），客户端拼基地址后使用 |
| `width` / `height` | number | 像素尺寸，服务端读出来的。**可能是 0**（WebP/HEIC 读不出），按未知处理 |
| `sortNo` | number | 0 起，等于用户选图顺序 |

- 图片随日记一起换：传 `fileIds` 就是整组替换（见 [§3](#3-编辑)）。
- 状态为 `recycled` 的文件不再返回，但 `sortNo` 不会重排——前端按位置留灰格显示"图片已过期"，
  重排会让用户以为图被换过（07 §5.3）。
- 删除日记时图片**不回收**（仍是 `normal`），为的是将来回收站恢复时图还在。

### 三条语义边界

1. **看不到就是 404，不是 403。** 可见性条件与时间轴逐字一致：`(pass OR 作者本人)`。
   别人的 `auditing` / `reject` 记录，就算猜到 id 也是 `400/…` → `404/4006`。
   非成员更早被家庭那道门挡住，返回 `4004`，连"这条日记存不存在"都不该知道。
2. **`frozen` 家庭可读。** 冷静期里家庭是只读，不是不可见；此时 `canEdit` / `canDelete` 都是 `false`。
3. **`canEdit` 与 `canDelete` 不总是同时为真。** 审核中的记录作者能看到但改不了；
   被关掉 `diary.delete.own` 的家长能改自己的、删不了自己的。

## 3. 编辑

```
PUT /api/families/{familyId}/diaries/{diaryId}
Authorization: Bearer <token>
Content-Type: application/json

{
  "title": "第一次自己拿勺子",
  "content": "今天午饭时她自己抢过勺子",
  "fileIds": [1024, 1031],
  "postTime": 1764580000000,
  "location": {
    "name": "人民公园",
    "address": "某某路 100 号",
    "latitude": 31.2304,
    "longitude": 121.4737
  }
}
```

### 请求

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `title` | string | 否 | ≤ 60 字 |
| `content` | string | 否 | ≤ 2000 字 |
| `fileIds` | number[] | 否 | 图片**整组替换**，≤ 9 张，顺序即展示顺序。**不传 = 图片不动**；`[]` = 全删 |
| `childIds` | number[] | 否 | 关联宝宝**整组替换**，校验/归一化同发布（`400/1000` / `404/4005` / `403/3020`，至少 1 个）。**不传 = 关联不动**（老客户端）；`[]` = 非法 `400/1000`。改关联**不触发重审、不增加 `editCount`** |
| `postTime` | number | 否 | 这条记录算哪个时刻（UTC 毫秒，可精确到秒）。**不传 = 时间不动**；晚于当前时间 → `1012` |
| `location` | object \| null | 否 | 地点，**整包替换**：不传 / `null` / 各项全空 = **清掉原地点**。字段与校验同发布 |

`title` / `content` / `location` 是整包替换：不传 / `null` 等于清空。这是 `PUT` 而不是 `PATCH` 的原因——
"传 null 算不算修改"这种歧义，两个客户端一定会各自理解一次。地点不按"不传即不改"处理，
否则用户永远删不掉已标的地点。

**`fileIds` 是这条规则唯一的例外**：`null` 与 `[]` 含义不同（不动 vs 清空）。
图片是整组状态，按"不传即清空"处理，一次字段名写错就把九张图删光了。

`postTime` 与 `fileIds` 同类：**`null` = 不改**（"清空一个日期"没有语义，只有"改成另一天"）。
补录、或者日期选错了要纠正，都走它；改了会把这条记录挪到时间轴的另一段，这是预期行为。
它与审核无关，**不触发重审**——日期不是内容。

`title` / `content` / 换图后的图片张数至少有一项非空（`1008`），与发布同一条规则。

### 规则

- **图片整组替换 / 调顺序**：`fileIds` 里没有的图会**解绑**（`biz_id = NULL`），回到未认领状态，
  由孤儿清理按保留期收走；留下的图只是重排 `sort_no`，不重新上传、不重审。
  **数组顺序即展示顺序，第一张作为封面**——只调顺序也是走同一个整组替换接口
- **只有作者本人**：创建者能删别人的记录，但不能改别人的措辞
- **时间可改（`postTime`）**：不传就是不动；`postTime` 晚于当前 → `400/1012`（与发布同一口径）。
  `created_at` 不跟着变——它记的是"这条什么时候落库的"，改它等于篡改历史
- **地点可改（`location`）**：整包替换；改为 `null` 即清掉地点。地点不是内容，**不触发重审**
- **关联宝宝可改（`childIds`）**：`null` = 不动（与 `fileIds` 同类例外，老客户端不传完全不受影响）；
  传了整包替换：不在数组里的宝宝立刻在自己首页看不到这条，新加的宝宝立刻看得到；
  数组第一个成为新主归属（同步刷新 `diary.child_id` 缓存列，与关联表同事务）；客户端编辑时原主宝宝仍在勾选里就把它放第一位。
  改关联不是改内容，**不触发重审、不增加 `editCount`**；传空数组是 `400/1000`（至少留一个宝宝）
- 改完 `editCount + 1`，`auditRejectReason` 清空。**内容变了的段**才打回 `auditing`：
  只改日期（或只改一处没过的段）不会把整条重新送审，`audit_status` 保持原样
- **只重审变了的段**：文字没改就不重发文本审核（连上次 `reject` 的段也原样保留，不重发）；
  图没换就不重审图（同一张图审两次钱照付）。新换上的图上传时就是 `auditing`，保存后会进审核队列
- **人工结论的清空条件（重要）**：只有**文本改了**或**新增了图片**才把 `manualAuditStatus` 清回
  `none`；纯调图片顺序、删图、改时间/地点都不清。这样一条已经人工放行、但含未改变的机器驳回图
  的记录，只调顺序不会重新变成"未通过"。**新增图片例外**：新图仍要 API 审核，且人工结论必须清回
  `none`（否则"先过审再加图"就是免审通道）
- `auditing` 状态下不许改 → `409/5003`（结果还没回来，改了会错位）
- `reject` 状态下**可以**改 —— 这是"驳回后重提"的唯一入口，也是"图被驳回后换一张"的入口
- 换图用了别人传的图 / 已被别的日记占用的图 → `400/1017`，**整笔回滚**（标题正文一起不改）
- 响应结构与 [§2 详情](#2-详情) 相同，编辑页可以拿它直接刷新

> 换图为什么是一个整组替换而不是"加图/删图"两个接口：两个请求之间失败一次，
> 就会留下一条 `image_count` 与 `diary_image` 行数对不上的记录，而那种记录没有任何入口能修。

> **与 03 §5 的一处偏差**：03 写"审核中仍展示旧内容给他人"，但库里没有历史内容列，
> 做不到"审核中给人看旧版"。当前行为是**审核中他人看不到这条**。
> 要做"旧内容继续可见"，得加 `published_title` / `published_text_content` 两列做双版本，
> 这属于契约变更，不是补个字段的事。

## 4. 删除

```
DELETE /api/families/{familyId}/diaries/{diaryId}
Authorization: Bearer <token>
```

### 响应 `data`

```json
{ "diaryId": 21, "purgeAt": 1767172000000, "remainingDays": 30 }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaryId` | number | |
| `purgeAt` | number | 到期时刻（UTC 毫秒），过了这个点就**恢复不了、图片也会被物理删掉** |
| `remainingDays` | number | 还剩几天可恢复。提示语"已移入回收站，30 天后自动删除"里的数字用它，**不要前端写死** |

> `deleted: true` 已移除（破坏性变更）：它恒为 true，没有任何信息量；换成了前端真正要用的两个字段。

### 规则

- 逻辑删除：`deleted_seq` 写**自身 id**（不是 1），`deleted_at` / `deleted_by` / `purge_at` 落库
- **`purge_at` 是删除那一刻算好的快照**（`deleted_at + file_retention_days`），不是查询时现算。
  运维把保留期从 30 天改成 7 天，不能让已经在回收站里的记录瞬间变成不可恢复
- **日记与图片共用同一个 `purgeAt`**：两边各算一次就会出现"日记能恢复、图已经没了"，
  恢复出来一条图全裂的记录，且没有任何接口能修
- **删除不碰磁盘**：图片只标 `recycled`，文件留到到期。删盘就等于恢复回来的日记缺图
- 图片也不会被孤儿清理误伤：孤儿清理的条件是 `biz_id IS NULL`，而这些图已经绑定在这条日记上
- 权限：作者本人且 `diary.delete.own` 开着，或家庭创建者（创建者恒可删）
- 重复删 / 已删 → `404/4006`，**不做"删了也 200"的伪幂等**：调用方需要知道它已经不在了
- 评论与点赞**都不动**：恢复要能原样还原
- 恢复入口见 [§5](#5-最近删除回收站)、[§6](#6-恢复)

## 5. 最近删除（回收站）

```
GET /api/families/{familyId}/diaries/deleted?limit=10&cursorDeletedAt=1764580000000&cursorId=21
Authorization: Bearer <token>
```

游标是 `(deletedAt, id)`，与时间轴同构，前端的分页代码可以照抄。

### 查询参数

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `limit` | number | 否 | 10 | 上限 50，超过按 50 算；≤0 按 10 算 |
| `cursorDeletedAt` | number | 否 | — | 上一页最后一条的 `deletedAt` |
| `cursorId` | number | 否 | — | 上一页最后一条的 `id` |

### 响应 `data`

裸数组，元素（`DeletedDiaryView`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 日记 ID，恢复时用 |
| `childId` / `childName` | number / string | |
| `title` / `textContent` | string \| null | |
| `imageCount` | number | 删除时的图片数 |
| `coverUrl` | string \| null | 首图。已物理清理的图不算，所以可能为 `null` |
| `postTime` | number | 业务时间（不是删除时间） |
| `deletedAt` | number | 删除时间，排序键，下一页的 `cursorDeletedAt` |
| `deletedByUserId` / `deletedByName` | number / string | 谁删的。`deletedByName` 可能是空串（用户没设昵称） |
| `purgeAt` | number | 到期时刻 |
| `remainingDays` | number | 还剩几天，**向上取整**：还剩 3 小时是"1 天"，不是"0 天" |
| `mine` | boolean | 是不是我写的 |
| `canRestore` | boolean | **服务端算好的**，false 的条目前端不要画恢复按钮 |

### 规则

- **只返回没到期的**（`purge_at > now`）。过期的既恢复不了，留在列表里就是一个点了报错的死按钮
- 可见范围：家庭创建者看**全部**；其他成员只看"我写的"与"我删的"。
  给别人看"你无权恢复的记录"没有意义，而"谁删了什么"本身也不该在成员之间随便公开
- `canRestore` 逐条按**删除权限**算（与 `DELETE` 同一套判断），不是按阅读权限。
  等于 `false` 的条目说明点下去必然 403——前端不该把它渲染成一个能点的按钮
- 只读操作，**不要求家庭 `writable`**：冷静期（`frozen`）的家庭也要能看自己删过什么
- 非成员 → `404/4004`（先过家庭那道门，不是返回空列表）

### 5.1 清空回收站

```
DELETE /api/families/{familyId}/diaries/deleted
Authorization: Bearer <token>
```

删的是**整个集合**，不是一条记录——所以是 `DELETE /deleted`，与 `DELETE /diaries/{id}` 同构。

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaries` | number | 被永久删除的记录条数（回收站本来就空时是 `0`，不是错） |
| `files` | number | 一起被处理的图片数。用户更关心的是"照片是不是也没了" |

```json
{ "code": 0, "message": "ok", "data": { "diaries": 3, "files": 5 } }
```

### 五条规则

1. **只有创建者能清空**（`403/3007`）。这个动作一次永久删掉<b>全家</b>删过的东西，包括别人删的；
   家长能删自己的日记（`diary.delete.own`），但"把别人删的也烧掉"不在那个开关的授权范围里。
2. **记录立刻消失、也立刻恢复不了**。实现只把 `purge_at` 拉到此刻——列表按 `purge_at > now` 过滤，
   恢复接口的 CAS 同样看这一列，所以语义上就是"永久删除"，不是"列表里藏起来了"。
   此刻再点恢复会得到 `400/1019`（已超过恢复期限），不是 `404/4006`。
3. **图片由后台清理任务删盘**，不是在这个请求里删。一次点击删几百张图塞进请求线程只会换来超时，
   而清理任务本来就在做 CAS → 删盘 → 失败退回那一套。所以：记录立刻没了，磁盘占用最晚到下一个 03:00 才降。
4. **不碰 `status='normal'` 的图**：那些属于活着的日记，一次"清空回收站"不能牵连它们。
5. 冷静期（`frozen`）里不能清空（`403/3012`）——只读期只允许看，不允许毁数据。

## 6. 恢复

```
POST /api/families/{familyId}/diaries/{diaryId}/restore
Authorization: Bearer <token>
```

无请求体。

### 响应 `data`

```json
{ "diaryId": 21, "missingImages": [1], "imageCount": 3 }
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaryId` | number | |
| `missingImages` | number[] | 已被物理清理的图片**序号**（0 起）。前端按位置留灰格 |
| `imageCount` | number | 日记记录的图片总数 |

> `missingImages` 给的是 `sort_no`，**不是"第几张还剩什么"**。前端不要重排剩下的图——
> 重排会让用户以为图被换过（[07 §5.3](../../../ai_agents/docs/07-关键程序流.md)）。

### 规则

- 权限与删除**严格对称**：能删的人才能恢复。不对称的后果是"我删的，别人能悄悄恢复"
- **不重新送审**：恢复的语义是"撤销删除"，不是"重新发布"。删除前停在 `auditing` 的恢复后依然等审核，
  删除前是 `reject` 的恢复后依然只有作者可见。顺手重审会让"恢复成功但立刻被驳回"变成一个返回 400 的成功操作
- 过期（`purge_at <= now`）→ `400/1019`。列表里已经看不到它了，能走到这里说明前端拿的是旧数据
- 并发恢复（两个端同时点）→ 后到的那个 `409/5004`，前者成功
- 纯图日记（没有标题也没有正文）的图**全被清理** → `403/3009` 并**整体回滚**：
  宁可不恢复，也不留一条"点开什么都没有"的记录
- 恢复成功后图片从 `recycled` 回到 `normal`，`purge_at` 清空——否则下一轮清理会把它扫出来删掉
- 已 `purged` 的图不会回到 `normal`：文件已经删了，改状态只会让前端拿到一个 404 的地址

### 错误

| HTTP | code | 场景 |
|---|---|---|
| 400 | 1019 | 已超过恢复期限 |
| 403 | 3007 | 没有恢复权限（不是作者、也不是创建者） |
| 403 | 3009 | 纯图日记的图已全部清理，无法恢复 |
| 403 | 3012 | 家庭处于冷静期（`frozen`），只能读 |
| 404 | 4004 | 不是这个家庭的成员 |
| 404 | 4006 | 日记不存在 / 已经恢复过 |
| 409 | 5004 | 被另一个请求抢先恢复了 |

## 7. 时间轴（游标分页）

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
| `month` | string | 否 | — | 只看这个**本地月**，`yyyy-MM`（"跳到某个月"） |
| `day` | string | 否 | — | 只看这个**本地日**，`yyyy-MM-dd`（"跳到某一天"） |

`cursorTime` / `cursorId` **要么都不传（第一页），要么都传**。

`month` / `day` 最多传一个（同时传 `400/1000`）；都是本地时间，由服务端按
`app.album.tz-offset-minutes` 换算区间，**前端不要自己算时间戳边界**（与相册 `month` 同一口径）。
筛选态下游标继续按 `(postTime, id)` 翻，翻到该月/该日最后一条就停（返回不足 `limit`），
**不会跨进相邻的月/日**。

### 响应 `data`

`data` 是**裸数组**，元素结构（`DiaryCard`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | 日记 ID，下一页的 `cursorId` |
| `title` | string \| null | |
| `textContent` | string \| null | **请求里叫 `content`，这里叫 `textContent`** |
| `imageCount` | number | 图片数量 |
| `coverUrl` | string \| null | 首图相对路径，没有图就是 `null`。列表要缩略图，逐条再打详情等于 10 条变 11 次往返 |
| `secondCoverUrl` | string \| null | 第二张图相对路径（`sort_no` 第 2 张、文件未清理）；只有一张图或没有图时为 `null`。首页图文卡片两张并排用 |
| `likeCount` | number | 点赞数（冗余计数） |
| `commentCount` | number | 评论数（冗余计数） |
| `postTime` | number | UTC 毫秒，排序键，下一页的 `cursorTime` |
| `likedByMe` | boolean | 当前查看者是否已赞这条，列表要直接画实心/空心 |
| `likerLabels` | string | 点赞人身份：家庭称谓（`爸爸`、`妈妈`…），按点赞时间升序最多 3 个、顿号连接；没设称谓回落昵称，都没有给 `家人`；无人点赞为空串。完整人数用 `likeCount` |
| `myRelation` | string | 查看者对这个宝宝的称谓（同上的回落顺序）；前端自己点赞/取消后要把自己补进或移出 `likerLabels`，不用等整页刷新 |
| `childNames` | string | 这条日记关联的全部宝宝名，顿号连接（如 `老大、老二`），主归属在前。首页卡片在**多宝宝**时可显示「写给 A、B」；只有一个宝宝时等于 `childName`，可不显示以省版面 |

> 这三个互动字段与 `diaryVisible` 同一次查询带回来，前端**不要**为每条日记再打一次点赞人列表（10 条变 11 次往返）。
> 点赞/取消后仍以 `POST/DELETE .../like` 返回的 `likeCount` 为权威值覆盖本地估算，见 §9。

```json
{ "code": 0, "message": "ok", "data": [
  { "id": 21, "title": "第一次自己拿勺子", "textContent": "今天午饭时她自己抢过勺子",
    "imageCount": 2, "likeCount": 2, "commentCount": 0, "postTime": 1764580000000,
    "coverUrl": "/files/2026/12/9f2c8a1e.jpg",
    "secondCoverUrl": "/files/2026/12/9f2c8a1f.jpg",
    "likedByMe": false, "likerLabels": "妈妈、爸爸", "myRelation": "爸爸" },
  { "id": 18, "title": "补录：满月", "textContent": "三个月前的照片",
    "imageCount": 0, "likeCount": 0, "commentCount": 0, "postTime": 1756800000000,
    "coverUrl": null, "secondCoverUrl": null,
    "likedByMe": false, "likerLabels": "", "myRelation": "爸爸" }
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
WHERE d.id IN (SELECT dc.diary_id FROM diary_child dc
               WHERE dc.child_id = #{childId} AND dc.deleted_seq = 0)
  AND d.deleted_seq = 0
  AND d.status = 'normal'
  AND (d.audit_status = 'pass' OR d.author_user_id = #{me})
```

关联多宝宝的日记在**每个关联宝宝**的时间轴里各出现一次。用 `IN (子查询)` 而不是 `JOIN`：
不会放大行数，且查询计划从 `ix_diary_child_child` 驱动（`EXPLAIN QUERY PLAN` 实测：
`SEARCH d USING INTEGER PRIMARY KEY` + `LIST SUBQUERY` 走 `COVERING INDEX ix_diary_child_child`），
不随家庭全部日记量线性变慢。`likerLabels` / `myRelation` 也按**当前时间轴的 `childId`** 算称谓，
不是永远按主归属。

审核未通过的日记**只有作者自己看得到**。本期审核是桩（全 `pass`），这条 `OR` 是为接入审核后准备的，
不是死代码——写反了会导致"审核中被拒的内容对全家可见"。

### 错误

| 场景 | HTTP | code |
|---|---|---|
| 不是家庭成员 | 404 | `4004` |
| 宝宝档案不存在或不属于该家庭 | 404 | `4005` |
| 无 token / 过期 | 401 | `2001` |
| `month` / `day` 格式不对（或日子不存在，如 `2026-02-31`） | 400 | `1026` |
| `month` 与 `day` 同时传 | 400 | `1000` |

> 时间轴**不校验 `frozen`**：家庭申请删除后进入只读期，成员仍可翻看历史（`writable=false` 只拦写操作）。

## 8. 幂等（`requestId`）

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

## 9. 前端接入要点

```
时间轴页 onLoad
  ├─ 首屏：GET .../diaries?childId=3&limit=10
  ├─ 上拉：带 cursorTime + cursorId 再请求，返回 < 10 条 → 显示"没有更多了"
  ├─ 下拉刷新：清空游标，重新拉第一页（不要用 cursor 反着翻）
  └─ 点卡片：navigateTo 详情页，带上 familyId + diaryId
发布页
  ├─ onLoad 生成一次 requestId（UUID），整个页面生命周期内不变
  ├─ 本地草稿先存（弱网/审核失败会丢内容）
  ├─ POST .../diaries（带 requestId）
  ├─ 409/5002 → 隔 1-2 秒用同一个 requestId 重试（不要换 key）
  ├─ 200 + auditStatus=auditing → 提示"已提交，审核中"，**照样回时间轴**
  ├─ 400/1014 → 内容已存下（reject），留在本页改，换新 requestId 再发
  └─ 200 + pass → 拿 diaryId 回时间轴并插到首位（不要整页重拉）
详情页
  ├─ onLoad 拉详情，按 auditStatus 渲染角标（审核中 / 未通过 + 原因）
  ├─ 按钮只信 canEdit / canDelete，不自己判角色
  ├─ 编辑：PUT 整包提交（title + content 都要带，漏传等于清空）
  ├─ 保存返回后按新的 auditStatus 提示（auditing → "已保存，正在审核"）
  └─ 删除：确认后 DELETE，用返回的 remainingDays 提示"已移入回收站，N 天后自动删除"，
          成功后 navigateBack（首页 onShow 会自己刷新）
回收站页
  ├─ onLoad：GET .../diaries/deleted?limit=10
  ├─ 上拉：带 cursorDeletedAt + cursorId，返回 < 10 条 → "没有更多了"
  ├─ 恢复按钮只画在 canRestore=true 的条目上（false 的点了必然 403）
  ├─ 恢复成功：把这条从回收站列表移除，并给时间轴置一个"要刷新"标记
  ├─ missingImages 非空：按序号留灰格 + 提示"N 张图片已过期"，**不要重排剩下的图**
  ├─ 403/3009：提示"图片已过期，这条记录无法恢复"，并把它从列表里移除（它已经不在回收站了）
  └─ 404/4006 或 409/5004：说明别的端已经恢复过，直接刷新列表
```

六个坑：

1. **请求字段 `content`，响应字段 `textContent`**。照抄出参去发请求会得到"标题、正文、图片至少填一项"（`1008`）。
2. **`requestId` 每次进发布页生成一次，重试必须复用**。换了 key 就是新请求，弱网连点照样出两条。
   同时按钮仍要做防抖 + 请求中禁用——服务端幂等是兜底，不是替代。
3. **补录要用 `postTime`，不要靠"以后排序"**。列表严格按 `post_time` 排，补录的日记会插到历史位置，
   不会出现在顶部——这是设计行为，不是 bug。
4. **图片是两阶段**：先 `POST .../files/images` 逐张上传拿 `fileId`，再把这些 id 放进 `fileIds` 发日记。
   上传成功的图在 24 小时内没有被任何日记绑定就是孤儿，会被定时任务回收（见 [file.md](file.md) §5）。
   **上传顺序 = 展示顺序**，前端不要提交前再重排。
   图片地址是站内相对路径，`<image src>` 要拼上 `apiBaseUrl` 的域名部分（不是 `/api` 前缀）。
5. **编辑用 `PUT` 是整包替换**。只传 `title` 会把正文清空——编辑页必须先把两个字段都填上再提交。
   删除后重复删是 `404/4006`，别当失败重试（另一个端已经删过了就当删成功）。
6. **删除不是"没了"**：它进回收站，`purgeAt` 之前都能恢复。所以确认弹窗的文案不要写"永久删除"，
   写"移入回收站，N 天后自动删除"；`N` 用接口返回的 `remainingDays`，不要写死 30
   （保留期是可配的，写死就会出现"提示 30 天、实际 7 天"的错位）。

## 10. 点赞

### POST / DELETE `/diaries/{diaryId}/like`

两个都是**幂等**的：重复点返回 `200` + `liked=true`，重复取消返回 `200` + `liked=false`。
前端不需要拿 token 去防重，也不该把重复点当错误处理（小程序里 409 的语义是"刷新当前页"，
而点赞重复什么都没发生，刷新反而把用户刚看到的红心刷掉）。

响应 `data`：

| 字段 | 类型 | 说明 |
|---|---|---|
| `diaryId` | number | |
| `liked` | boolean | 当前是否已赞。POST 恒 true、DELETE 恒 false |
| `likeCount` | number | **权威计数**，本地 +1 的估算值用它覆盖 |

```json
{ "code": 0, "message": "ok", "data": { "diaryId": 42, "liked": true, "likeCount": 3 } }
```

### GET `/diaries/{diaryId}/likes`

点赞人列表，按 `createdAt` **升序**（先点的在前）。不分页，一个家庭的人数上限是 20。

```json
{ "code": 0, "message": "ok", "data": [
  { "userId": 7, "nickname": "妈妈", "role": "parent", "mine": false, "createdAt": 1764672000000 }
] }
```

| 字段 | 说明 |
|---|---|
| `nickname` | 可能为空串（建号时没设昵称），前端自己兜底成"家人" |
| `role` | `owner` / `parent` / `kid`。**不是**"妈妈/爸爸"那种称谓——称谓在 `family_member_child_relation`，这张表本期没有写接口 |
| `mine` | 是不是我点的 |

**已退出家庭的成员仍然在列**，`role` 保留原值、`nickname` 保留原昵称。点赞是既成事实，
人走了不该让"12 个赞"在列表里变成 9 个——但计数仍然是 12，两边对不上才是 bug。

### 点赞的四条规则

1. **没有开关**。点赞是零成本轻互动，家庭设置里没有真实场景要禁它（`03 §3`）。
2. **可以点自己**。与朋友圈一致，少一条判断。
3. **计数只在点赞/取消的同一个事务里 ±1**，且 `MAX(..., 0)` 兜底——负数一旦出现会一路显示给用户，而没有任何接口能修。
4. **删除/恢复日记不动计数**。删了进回收站，恢复后红心与数字原样回来。

## 11. 评论

### GET `/diaries/{diaryId}/comments`

游标分页，**按 `createdAt` 升序**（早的在上面，像朋友圈）。返回条数 < `limit` 即到底。

| 查询参数 | 说明 |
|---|---|
| `limit` | 默认 20，上限 50 |
| `cursorTime` / `cursorId` | 上一页最后一条的 `createdAt` 与 `id`，**必须成对传** |
| `childId` | 可选。查看视角的宝宝（与详情 `?childId=` 同一个值）：`authorRelation` 按**这个宝宝**算称谓；不传或未关联则按主归属 |

响应 `data` 是数组：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | number | |
| `authorUserId` | number | |
| `authorName` | string | 可能为空串（建号时没设昵称） |
| `authorRelation` | string \| null | 作者**对这个宝宝的称谓**（妈妈 / 外婆），宝宝取 `?childId=`（缺省为主归属）。没设称谓、作者已离开家庭时为 `null` |
| `authorRole` | string | `owner` / `parent` / `kid`；**只有创建者看得到**，其他人恒为 `null` |
| `mine` | boolean | 我发的 |
| `quoteCommentId` | number \| null | 引用的评论 id |
| `quoteContent` | string \| null | **发表那一刻的快照**，不是联表现值 |
| `quoteAuthorName` | string \| null | 同上 |
| `contentType` | string | `emoji` / `text` |
| `content` | string | emoji 存**编码**（`[smile]`），text 存正文 |
| `createdAt` | number | |
| `canDelete` | boolean | **服务端算好的**，false 的条目不要画删除入口 |

### POST `/diaries/{diaryId}/comments`

```
POST /api/families/{familyId}/diaries/{diaryId}/comments?childId=3
```

`childId`（query，可选）只影响返回的 `comment.authorRelation` 按哪个宝宝算称谓，与详情/评论列表一致。

```json
{ "contentType": "text", "content": "今天会走路了", "quoteCommentId": 88 }
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `contentType` | 否 | `emoji` / `text`，**缺省按 `text`** |
| `content` | 是 | 去掉首尾空白后不能为空；text ≤ 200 字；emoji 必须是 `[a-z][a-z0-9_]{0,19}` 格式的单个编码 |
| `quoteCommentId` | 否 | 引用的评论；不存在或已删 → `400/1025` |

响应 `data`：

```json
{ "code": 0, "message": "ok", "data": { "comment": { ...同上... }, "commentCount": 4 } }
```

`commentCount` 是**权威值**：前端本地已经 +1 过一次，用它覆盖，避免"连发两条只加 1"的估算错误
一路带到下次打开。

### DELETE `/diaries/{diaryId}/comments/{commentId}`

响应 `{ commentId, commentCount }`。重复删是 `404/4009`，前端当成"已经没了"处理（从列表摘掉，不报错）。

### 评论的五条规则

1. **扁平 + 引用，没有回复**。产品形态对标朋友圈：评论不能被回复，只能引用。所以没有 `parentId`，
   也不需要 `replyToUserId`。
2. **引用存快照**。被引评论删了，引用处仍然显示当时的原话（`quoteContent`）。
   现查的话只能显示"该评论已删除"，用户看不懂在回复什么。
3. **表情不送审**。它是白名单格式的编码，不是自由文本，送过去只会拿到恒定的"通过"，
   白跑一次往返还多一份日志噪声。
4. **文本评论被驳回不落库**（`400/1014`）。这一点与日记**刻意不同**：日记驳回要保留记录
   （一段图文写了几分钟，丢掉不可接受），评论只有一句话，重打一遍成本极低；
   而落库要回填就得给 `diary_comment` 加审核状态列 + 改可见性 SQL + 加超时任务，收益不抵成本。
5. **审核超时（PENDING）按放行处理**，与图片上传同一个取舍——理由见 `docs/dev/audit.md` §3。

## 12. 互动的前端接入要点

```
详情页 onLoad
  ├─ 先 GET 详情（拿到 likedByMe / canLike / canComment），**再** GET 评论
  │    （详情先出来，评论慢一点不该让人对着白屏等；评论失败也不该把整页变成错误态）
  ├─ 点赞：本地先变红 → POST/DELETE → 用返回的 likeCount 覆盖本地值
  │    ├─ 失败：回滚到点击前的 (liked, likeCount)，不是"再取反一次"
  │    └─ 防连点用锁，**不是为了数据正确**（接口幂等），是为了不出现"数字跳两下"
  ├─ 评论列表：emoji 编码在 setData 之前转成字符（WXML 没有函数调用能力）
  ├─ 发评论：成功后清草稿 + 清引用；**失败保留草稿**
  ├─ 点表情 = 直接发一条表情评论（不插进输入框：
  │    插进去就变成"文字+表情"混排，而 contentType 是二选一的）
  ├─ 删除入口只画在 canDelete=true 的条目上（false 的点了必然 403）
  └─ 输入栏只在 canComment=true 时渲染（frozen 家庭不该看到一个点了 3012 的输入框）
```

三个坑：

1. **请求/响应字段不一致**：发评论是 `content`，评论列表里也是 `content`（与日记的
   `content` / `textContent` 那对不对称不同）。但表情存的是**编码**不是字符，
   渲染时必须查表，查不到就原样显示（新增表情不该让历史评论变成空白）。
2. **`quoteCommentId` 传 0 或空串会被当成"没引用"**。要引用就传真实 id，不引用就别传这个字段。
3. **点赞的 `likeCount` 永远信服务端返回值**。并发时本地 +1 会偏——两个人同时点，
   各自看到的都是 +1，实际只加了 1。

## 13. 相册（按月分组的图片宫格 + 历史上的今天）

四个接口，都在 `/api/families/{familyId}/diaries/album` 下。

```
GET /api/families/{familyId}/diaries/album/months               月份索引（每月张数 + 封面）
GET /api/families/{familyId}/diaries/album                      图片流（游标分页）
GET /api/families/{familyId}/diaries/album/on-this-day/summary  历史上的今天摘要（张数 + 封面）
GET /api/families/{familyId}/diaries/album/on-this-day          历史上的今天图片流（游标分页）
```

**为什么是两个而不是一个**：宫格首屏只要"每个月多少张"这一行行摘要，而图片本身要一页页滚。
合成一个接口就必须在两者之间折中——要么月份摘要被截断（"还有 3 个月没显示"），
要么首屏拉几百张图。拆开后第一次请求很轻（聚合查询，十几行），第二次才拉图。

### GET `/album/months`

| 查询参数 | 说明 |
|---|---|
| `childId` | 可选。不传 = 全家所有宝宝的图 |
| `limit` | 最多返回几个月，默认 120（10 年），上限 120 |

> `childId` 按**关联表**过滤（`diary_child`）：一条日记关联了两个宝宝时，在两个宝宝的相册里都能看到；
> 不传 `childId` 的全家相册只按日记出图一次，不会因为两个关联变两张。

```json
{ "code": 0, "message": "ok", "data": [
  { "month": "2026-11", "imageCount": 42, "coverUrl": "/files/2026/11/x.jpg",
    "coverWidth": 3024, "coverHeight": 4032 }
] }
```

| 字段 | 说明 |
|---|---|
| `month` | `yyyy-MM`，**本地月**，见下面的时区说明 |
| `imageCount` | 该月准确张数。前端**必须**用它显示"42 张"，不能数已加载的图 |
| `coverUrl` | 该月**最新**一条日记的第 0 张图；站内相对路径，客户端拼基地址 |

月份倒序（最近的在前）。没有图的月份不出现在列表里——空月份在宫格上就是一行空白。

### GET `/album`

| 查询参数 | 说明 |
|---|---|
| `childId` | 可选 |
| `month` | 可选。传了只看这个月（"按年月跳转"）；不传是整条时间流 |
| `limit` | 默认 60，上限 200 |
| `cursorTime` / `cursorDiaryId` / `cursorSortNo` | 上一页最后一张的三元组，**三个必须一起传** |

```json
{ "code": 0, "message": "ok", "data": {
  "images": [
    { "fileId": 88, "url": "/files/2026/11/a.jpg",
      "previewUrl": "/files/2026/11/a.preview.jpg",
      "thumbUrl": "/files/2026/11/a.thumb.jpg",
      "width": 3024, "height": 4032,
      "diaryId": 42, "sortNo": 0, "postTime": 1764672000000,
      "month": "2026-11", "monthTotal": 42 }
  ],
  "nextCursor": { "time": 1764672000000, "diaryId": 42, "sortNo": 0 },
  "hasMore": true
} }
```

| 字段 | 说明 |
|---|---|
| `month` | 这张图属于**本地月**的哪一月。前端按它折叠成宫格 |
| `monthTotal` | 该月总张数，**与分页无关**——同一月翻几页都是同一个数 |
| `sortNo` | 这张图在**那条日记内**的序号（0..8）。只为游标存在，不要当"第几张照片" |
| `nextCursor` | `hasMore=false` 时恒为 `null` |
| `hasMore` | 满 `limit` 条才为 true。前端遇到空页要自己把它当"到底了" |

### GET `/album/on-this-day/summary`

相册首页「历史上的今天」入口横幅的轻查询。**不传日期**：服务端按 `app.album.tz-offset-minutes`
取本地「今天」，与日记 `/on-this-day` 共用 `DiaryPeriods.today()`。

| 查询参数 | 说明 |
|---|---|
| `childId` | 可选。不传 = 全家；传了 = 只看这个宝宝（与相册现有 `scope` 一致） |

```json
{ "code": 0, "message": "ok", "data": {
  "count": 9,
  "coverUrls": ["/files/2025/12/a.jpg", "/files/2024/12/b.jpg", "/files/2023/12/c.jpg"]
} }
```

| 字段 | 说明 |
|---|---|
| `count` | 当前范围往年同月日的准确张数（含同一天多条日记里的全部图） |
| `coverUrls` | 按时间倒序前 3 张的缩略图（`thumb → preview → url` 回落）；`count=0` 时为空数组 |

`count=0` 不是错误，前端**整条入口不渲染**（不显示一个点进去空白的入口）。

### GET `/album/on-this-day`

往年同月日的图片流（**不含今天**），游标分页与 `/album` 完全一致。

| 查询参数 | 说明 |
|---|---|
| `childId` | 可选 |
| `limit` | 默认 60，上限 200 |
| `cursorTime` / `cursorDiaryId` / `cursorSortNo` | 上一页最后一张的三元组，**三个必须一起传** |

```json
{ "code": 0, "message": "ok", "data": {
  "images": [
    { "fileId": 88, "url": "/files/2025/12/a.jpg",
      "previewUrl": "/files/2025/12/a.preview.jpg",
      "thumbUrl": "/files/2025/12/a.thumb.jpg",
      "width": 3024, "height": 4032,
      "diaryId": 42, "sortNo": 0, "postTime": 1764672000000,
      "day": "2025-12-15", "dayTotal": 4 }
  ],
  "nextCursor": { "time": 1764672000000, "diaryId": 42, "sortNo": 0 },
  "hasMore": true
} }
```

| 字段 | 说明 |
|---|---|
| `day` | 这张图的**本地日** `yyyy-MM-dd`，前端按它折叠成「某年某月某日」分组 |
| `dayTotal` | 该日准确张数，**与分页无关**——同一天翻几页都是同一个数 |
| `sortNo` | 这条日记内的图序号（0..8），只为游标存在 |
| `nextCursor` | `hasMore=false` 时恒为 `null` |

**筛选与排序规则**（与 `/album` 的规则叠加，不另起一套）：
- 时间条件：`post_time < 本地今天 00:00` 且本地 `MM-dd` 等于今天的 `MM-dd`。
  今天的照片在相册最新处，不能再进「往年今天」；闰日 2 月 29 日只在 2 月 29 日当天出现，
  不做"非闰年回退到 2 月 28 日"的猜测。
- 可见性、回收站与 `file_asset.status='normal'` 过滤与 `/album` 逐字同源；
  摘要的 `count` 与图片流的 `dayTotal` 都基于同一批行，不会出现"横幅 9 张、点进去 8 张"。
- 排序 `post_time DESC, diary_id DESC, sort_no`；游标三元组同上。

### 相册的六条规则

1. **月份按本地时区算，不按 UTC**。`post_time` 存的是 UTC 毫秒，直接按 UTC 分月会让
   东八区用户"11 月 1 日 07:30 发的图"落进 10 月。偏移由 `app.album.tz-offset-minutes`
   （默认 480）决定，**索引的月份与分页边界用的是同一个值**——两处不同源就会出现
   "标题写 42 张、点进去 40 张"。前端不要自己算月份边界再传时间戳。
2. **可见性与时间轴逐字相同**：`audit_status='pass'` 或作者本人。审核驳回的图只有作者看得到。
3. **游标是三元组，不能只传两个**。同一条日记的 9 张图 `postTime` 与 `diaryId` 完全相同，
   少一个 `sortNo` 会让第 2–9 张在翻页时被整段跳过。
4. **`monthTotal` 在游标过滤之前算**。算在之后，同一个月的数字会随翻页往上涨。
5. **只出活着的图**：日记进了回收站（`deleted_seq≠0`）的图不出现；图片被物理清理
   （`file_asset.status='purged'`）的不出现——否则前端会拿到一个 404 的地址、画一个永远裂开的格子。
   注意这与**详情页**不同：详情页给 `imageCount` + 缺失的 `sortNo` 留灰格，
   相册是"看照片"的地方，一个灰格没有信息量。
6. **没有单独的开关**。能看日记就能看相册，能看相册的图必然能打开那条日记——
   相册不是新的可见性维度。

### 前端接入要点

```
相册页 onLoad(familyId, childId)
  ├─ 先 GET /months
  │    ├─ 空数组 → 空态，**不打图流那一枪**（新家庭首屏不该等一次必然为空的请求）
  │    └─ 非空 → 拿每月 imageCount 显示"42 张"，再 GET /album 拿第一页
  ├─ 折叠：相邻同 month 的图并进同一组；**不按 month 全局查找**
  │    （全局查找会变成"按 month 排序"，与图的 (postTime, diaryId, sortNo) 不同源时照片跳位）
  ├─ 年份导航：把 /months 的索引按 `yyyy` 前缀分组，得到年份条与月份排
  │    （**不需要额外接口**；点年份只切换月份排，点月份才 GET /album?month=yyyy-MM）
  ├─ 触底：带 nextCursor 三件套继续拉；**按月看时必须继续带 month**
  │    （不带的话第二页会顺着全局游标翻到下个月去）
  ├─ 预览大图：urls 只传**当前分组**的图（传全相册会让左右滑动跨月）
  └─ 长按：跳 `/pages/diary/diary?familyId=&diaryId=`
```

按月看的那个 `month` 不要由前端自己算边界再传时间戳：那是两套时区算法，月末月初必错一格。
`month` 的格式校验很严（`2026-13` / `2026-1` / `2026-11-01` 都是 `400/1026`）——不做"猜一个整月"的兜底，
静默忽略它等于返回全家所有图。

相册「历史上的今天」接入：

```
相册页（当前 scope = 全家 / 某个宝宝）
  ├─ 每次切 scope / 下拉刷新：清空横幅 → GET /album/on-this-day/summary?childId=
  │    ├─ count=0 或失败 → 整条不渲染，不占位
  │    └─ count>0 → 暖色横幅「历史上的今天 · N 张照片」+ 最多 3 张缩略图
  └─ 点横幅 → pages/album-today（familyId, childId?, childName?）
       ├─ GET /album/on-this-day?limit=60&childId=，按 day 折叠成「某年某月某日 · N 张」分节
       ├─ 触底带 nextCursor 三件套继续拉；每页翻完 dayTotal 恒等于该日总数
       └─ 点图预览当前分组的 preview 档；长按「保存到相册 / 查看当天记录」
```

坑：`dataset` 里的 `fileId` 经过一次模板渲染，可能是字符串。用 `===` 比 number 和 string
永远找不到，要 `String(a) === String(b)`。

## 14. 归档：日历、搜索、历史上的今天

三个只读接口，与时间轴同一可见性（`audit_status='pass'` 或人工通过 或 作者本人）、同一排序、
同一游标规则。**索引里的数字与实际能看到的条目必须是同一批行**——少了这条，就出现
"日历写 8 条、点进去只有 5 条"，而用户只会以为记录丢了。

### GET `/calendar`

归档日历：所有**有记录的本地日** + 该日准确条数，按日期倒序。空日期不出现。

| 查询参数 | 说明 |
|---|---|
| `childId` | 必填 |

```json
{ "code": 0, "message": "ok", "data": [
  { "date": "2026-11-01", "count": 2 },
  { "date": "2026-10-31", "count": 1 }
] }
```

| 字段 | 说明 |
|---|---|
| `date` | `yyyy-MM-dd`，**本地日**（时区同 `app.album.tz-offset-minutes`） |
| `count` | 该日准确条数。前端**必须**用它显示条数，不能数已加载的条目 |

- 刻意**不返回 `month` / `year`**：前端把 `date` 按前缀分组得到 `yyyy-MM` / `yyyy` 两级索引即可。
- 没有记录时返回空数组（新宝宝 / 新家庭是正常状态，不是错误）。
- 不带 `limit`：只出有记录的日子，一年 365 条封顶，量级与宝宝记录天数同级。

### GET `/search`

关键词搜索：标题或正文包含 `q`。响应是 `DiaryCard` 裸数组，结构与时间轴**完全一致**。

| 查询参数 | 说明 |
|---|---|
| `childId` | 必填 |
| `q` | 必填。去空格后 1–50 字；为空/全空白/超长回 `400/1000` |
| `cursorTime` / `cursorId` | 同时间轴，翻页用 |
| `limit` | 同时间轴，默认 10、上限 50 |

- **`%`、`_`、`\` 按字面量匹配**：服务端已转义（SQL `ESCAPE '\'`），用户输 `%` 不会匹配全部记录。
- 中文按字面子串匹配（SQLite `LIKE` 只对 ASCII 大小写不敏感）；当前量级全扫足够，不提前上 FTS5。
- 不做"空关键词返回全部"的兜底：空就是 `400/1000`，前端不要发这个请求。
- 可见性与时间轴一致：作者能搜到自己被驳回的记录，家人搜不到。

### GET `/on-this-day`

历史上的今天：**同月同日**的记录，按时间倒序，最多 50 条。`DiaryCard` 裸数组。

| 查询参数 | 说明 |
|---|---|
| `childId` | 必填。按**关联表**过滤：日记关联了该宝宝即在结果内 |
| `diaryId` | 可选。传了就以这条日记的本地月日为锚点（详情页「历史上的这一天」入口），并排除它自己；不传则锚点是本地"今天" |

- 不传 `diaryId`：只返回 `postTime < 今天 00:00` 的记录——今天的日记在时间轴最上面，
  不该在"那年今日"里再出现一次。拿不到往年同日数据时返回空数组（宝宝不满一岁很常见）。
- 传 `diaryId`：锚点是那条日记的本地月日（按 `app.album.tz-offset-minutes` 算），返回同一宝宝、
  同月同日的**其他**日记（`id != diaryId`），同样只取今天 00:00 以前的记录；今天写的其他日记不出现。
  日记不存在 / 已删除 / 当前查看者不可见 → `404/4006`（与详情同源，不会靠它泄露同月日的其他记录）；
  日记**未关联**传入的 `childId`（包括该宝宝被删后关联被解除） → `400/1000`；非家庭成员 → `404/4004`。
- 2 月 29 日的记录只会在 2 月 29 日当天被查到，不做"非闰年回退到 2 月 28 日"的猜测。
- 条数 = 返回数组长度（服务端上限 50）。前端横幅文案：全部来自去年写"去年的今天"，
  跨年写"往年的今天"；年份差由 `postTime` 与当前本地年份算，不需要额外字段。
- 详情页锚定模式标题（如「6月1日 · 历史上的这一天」）由前端拿当前日记的 `postTime` 按本地时区拼，
  接口不额外回 `monthDay`。

### 前端接入要点（首页「找日记」）

```
首页 ready 且有记录
  ├─ 右下角悬浮「找日记」
  │    ├─ 点开 → GET /calendar（弹层打开才拉，不拖首屏）
  │    │    ├─ 折叠成 年份条（倒序）→ 月份网格（条数 = 该月各天 count 之和）→ 该月有记录的日子 chips
  │    │    └─ 年/月/日都是本地日期串，原样传给 /diaries 的 month= / day=
  │    ├─ 点某月/某天 → 时间轴换成筛选态：重置 entries/cursor，带 month= 或 day=
  │    │    ├─ 触底继续带同一个 month/day；返回不足 limit 即到底，停在该月/该日
  │    │    ├─ 顶部显示「只看 2025年3月 · 看全部」；「回到最新」清筛选并重拉首屏
  │    │    └─ 切换宝宝 / 切换家庭必须先清筛选态再重拉（否则停在上一个孩子的月份里）
  │    └─ 弹层顶部「搜索标题或内容」→ 独立搜索页 pages/diary-search
  ├─ 首页「那年今日」横幅：GET /on-this-day，空数组不渲染、不占位
  │    └─ 有数据 → 「去年的今天 · N 条记录」+ 最多 2 张封面缩略图 → pages/on-this-day
  ├─ 日记详情页「历史上的这一天」入口 → pages/on-this-day（带 diaryId 走锚定模式，复用同页）
  │    └─ GET /on-this-day?childId=&diaryId= → DiaryCard 数组，排除当前这条、不含今天
  └─ 一次筛选/搜索的请求失败只 toast，不把首页打成 error 态
```
