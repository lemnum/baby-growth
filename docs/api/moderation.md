# 人工审核（`/api/moderation`）

> **状态：已接入。** 服务端实现见 `server/adaptor/.../ModerationController.java`、
> `server/application/.../moderation/ModerationService.java`；前端 `pages/moderation` 与本文一一对应。
> 设计依据：`ai_agents/docs/11-人工审核设计.md`（决策），鉴权依据 `12-统一鉴权设计.md`。

机器审核（腾讯云 IMS / TMS）对正常家庭照存在误判，`Review` 又一律落 `PENDING` 且没有补审任务，
导致大量正常日记家人看不到。**人工审核是对这个缺口的兜底，不是"降低机器审核要求"**——
机器策略里"未成年"类标签不动，误判由人来判断。

## 0. 通用约定

| 项 | 约定 |
|---|---|
| 权限 | **只有一个**：`diary.audit.manual`。管理员靠 `sys_role.is_super=1` 在判定第①步直接放行，不必挂审核员角色 |
| 拒绝码 | 无权限 → `403/3021`（**不是** `3007`）。`3007` 是家庭域"不是创建者/作者本人"，两者前端都静默，但排障时靠码分辨 |
| 范围 | **跨家庭**：审核员不是任何家庭的成员，所以不校验 `family_id`。反过来，队列条件比内容域更严（见 §1） |
| 队列不变式 | `deleted_seq=0` + `status='normal'` + `manual_audit_status='none'` + `audit_status<>'pass'`。四条同时成立才进队列 |
| 人工结论 | 独立存在 `diary.manual_audit_*`，**绝不覆写机器的 `audit_status`**（机器字段是证据链，且 `refreshAudit` 会重算它） |
| 可见性 | `audit_status='pass' OR manual_audit_status='pass' OR 作者本人`。"人工通过无视机器结论"就是这个 OR |
| 通知 | **没有推送**。拒绝理由只落库，作者下次自己打开日记详情才看到（本产品没有通知通道） |

## 1. 待审列表

```
GET /api/moderation/diaries?status=all&cursorTime=&cursorId=&limit=20
Authorization: Bearer <token>
```

| 参数 | 说明 |
|---|---|
| `status` | `all`（默认，驳回 + 待审）/ `rejected`（仅 `audit_status='reject'`）/ `pending`（仅 `auditing`） |
| `cursorTime` / `cursorId` | 上一页最后一条的 `postTime` / `diaryId`。两个都给才生效 |
| `limit` | 默认 20，上限 50 |

游标是 `(post_time, id)`，与时间轴同构：补录会插队，用 `page/pageSize` 必然重复或漏条。

```json
{
  "items": [
    {
      "diaryId": 128,
      "familyId": 7,
      "familyName": "开心一家",
      "childId": 12,
      "childName": "朵朵",
      "authorUserId": 33,
      "authorName": "妈妈",
      "postTime": 1765500000000,
      "title": "公园",
      "textContent": "今天去公园玩，朵朵好开心……",
      "imageCount": 3,
      "coverUrl": "/files/2026/12/abc_thumb.jpg",
      "machineStatus": "reject",
      "machineReason": "这张图片不符合要求，请更换一张",
      "titleAuditStatus": "pass",
      "textAuditStatus": "pass",
      "rejectedImageSortNos": [2],
      "createdAt": 1765500100000,
      "editCount": 0
    }
  ],
  "hasMore": true,
  "total": 12
}
```

- `machineStatus` / `machineReason` / `rejectedImageSortNos` 是给审核员的**线索**，不是结论：
  "第 3 张图未通过"只是告诉他人该看哪里。前端展示时必须带"仅供参考"的标注
- `rejectedImageSortNos` 是 **0 基**的 `sort_no`，即"第 N+1 张图"
- `coverUrl` 是站内相对路径（`thumb → preview → 原图` 回退），前端用 `api.mediaUrl` 拼绝对地址
- `total` 是同 `status` 条件下的总数，给页头"待处理 N 条"；`hasMore` 由服务端多取一条判断
- 机器侧的 label/score **没有落库**（只在服务端日志里），这里给的是那一句驳回文案 + 图的位置

## 2. 待审详情

```
GET /api/moderation/diaries/{id}
```

```json
{
  "item": { "...": "同 §1 的一项" },
  "images": [
    {
      "fileId": 512,
      "url": "/files/2026/12/abc.jpg",
      "previewUrl": "/files/2026/12/abc_preview.jpg",
      "thumbUrl": "/files/2026/12/abc_thumb.jpg",
      "width": 1280,
      "height": 1707,
      "sortNo": 0,
      "auditStatus": "pass",
      "auditReason": null
    }
  ]
}
```

- `images` 与日记详情同一个形状（`ImageRef`），前端预览大图的代码可以照抄
- 每张图自带 `auditStatus`，审核员能看出机器到底判了哪一张
- **查不到的情况统一 `404/4006`**：已人工审过、已删除、机器已放行、id 不存在。不区分原因——
  区分了就等于确认"这条存在但你没权看"，而这个接口能按 id 遍历

## 3. 决策（一键通过 / 拒绝）

```
POST /api/moderation/diaries/{id}/decision
Content-Type: application/json

{ "decision": "pass", "reason": null }
```

| 字段 | 约定 |
|---|---|
| `decision` | `pass` / `reject`，其他值 `400/1039` |
| `reason` | `reject` 时必填、`trim` 后非空、≤200 字，否则 `400/1050`；`pass` 时忽略（存 `null`） |

```json
{ "diaryId": 128, "manualAuditStatus": "pass", "manualAuditBy": 5, "manualAuditAt": 1765510000000 }
```

- **pass 直接生效，没有二次确认**：通过不改变内容，"一键"就是字面意思
- **reject 必填理由**：理由原样展示给作者，它没有上下文，必须能独立看懂
- 决策写 `sys_admin_log`（`target_type='diary'`，action `diary.manual_audit.pass` / `.reject`），
  与业务在同一个事务里：改了却查不到，比没有审计更糟
- **撤销不做**。要翻案走"作者编辑 → 人工结论自动清空 → 重新审核"的既有路径

## 4. 错误码

| code | HTTP | 文案 | 触发点 |
|---|---|---|---|
| `3021` | 403 | 无权限：`diary.audit.manual` | `AccessPolicy.require` 三条判定（超管 / 角色码 / 权限码）都不中 |
| `4006` | 404 | 这条日记不在待审列表中 | 详情或决策时该行已不满足队列不变式 |
| `5018` | 409 | 这条日记已不在待审列表中，请刷新 | 决策 CAS 影响 0 行：另一个审核员抢先，或机器刚判通过 |
| `1050` | 400 | 拒绝理由不能为空 / 最多 200 个字 | `decision=reject` 未填理由或超长 |
| `1039` | 400 | 审核结论只能是 pass 或 reject | `decision` 拼错 |

`5018` **不重试**：重试等于用后写覆盖前一个人的决定，而审计里会留下两条互相矛盾的记录。

## 5. 与内容域的交界（改这些地方时必须同时看两边）

| 位置 | 关系 |
|---|---|
| `DiaryMapper.xml` 的 `<sql id="diaryVisible">` | 可见性的唯一定义，4 处 include（时间轴、详情/编辑/删除、相册两处） |
| `DiaryMapper.xml` 的 `updateContent` | **编辑引入新内容（文本改动 / 新增图片）时在同一条 UPDATE 里清空人工结论**；纯调图片顺序 / 删图 / 改时间地点不清（否则未改变的机器驳回图会让已人工通过的记录因排序重新变成未通过） |
| `AdminAuditService.TARGET_DIARY` | 审核动作的落点，管理端"操作记录"页会把它翻成"人工审核通过/拒绝" |
| `MeView.canModerate` | 「我的」页入口的能力位，与服务端 `require` 同口径（超管或拥有该权限点） |

## 6. 已知缺口

- **机器 label / score 未落库**：`file_asset` 只存了一句通用驳回文案，腾讯云返回的
  `Label` / `SubLabel` / `Score` 目前只在服务端日志里。要让审核员看到"色情 0.82"，
  需要给 `file_asset` 加三列并在 `AuditPort.Result` 里带出来——本期没做，
  因为"第几张图 + 那张图本身"已经足够定位。
- **没有待审条数的推送/红点**：「我的」页的入口只显示"人工复核"，不显示条数
  （那要在 `GET /api/me` 里多算一次 `COUNT`，每次切 Tab 都付这个成本不划算）。
