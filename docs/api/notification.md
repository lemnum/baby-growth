# 服务通知：偏好、授权与模板

4 个接口，全部在 `/api/me/notification` 下，都要 token（接口挂在 `/api/me` 下，统一鉴权拦截器覆盖；`GET /templates` 只下发场景→模板 ID，不含任何凭据）。

```
GET  /api/me/notification/preferences?channel=miniapp_subscribe  读开关与配额
PUT  /api/me/notification/preferences?channel=miniapp_subscribe  改开关
POST /api/me/notification/grants?channel=miniapp_subscribe       授权回调上报
GET  /api/me/notification/templates?channel=miniapp_subscribe    下发场景→模板 ID
```

`channel` 默认 `miniapp_subscribe`（微信一次性订阅消息）。未知 `sceneKey` 或 `channel` 一律 `400/1000`。

## 1. 场景清单

一个 `sceneKey` 对应设置页里的一个开关，也对应一个微信订阅消息模板。

| `sceneKey` | 设置页文案 | 触发 | 模板字段 |
|---|---|---|---|
| `diary_published` | 家人新日记 | 家人发布日记审核通过后，即时推给其他活跃成员 | `thing1` 日志作者 / `thing2` 日志内容 / `time3` 发布时间 / `thing5` 备注 |
| `interaction_digest` | 赞和评论汇总 | 每天 20:00（东八区），按当天新增赞+评论聚合一条给作者 | `thing1` 通知类型 / `thing2` 消息条数 / `thing3` 消息来自 / `time6` 消息时间 |
| `vaccination_reminder` | 疫苗接种前提醒 | **每天 08:00（东八区）**，扫计划日=明天的待接种剂次，提前一天提醒家庭活跃成员 | `thing1` 疫苗（宝宝名+疫苗名） / `time2` 接种日期 / `number3` 还剩天数（`1`） / `thing6` 温馨提示 |

### 1.1 接种提醒的口径

- **计划日不落库**：`planned_on` 非空用它，否则 `宝宝生日 + 目录月龄 + offset_days`，与接种表 `VaccinationService.plannedOnOf` 同一套 `LocalDate` 口径（含月末钳位）。只取 `status=pending` 且计划日正好等于明天的项；`done` / `skipped` / 未定日子都不推。
- **聚合粒度**：「人 × 宝宝 × 明天」一条。同宝宝明天多针合成一条（省订阅次数）；多宝宝各一条，卡片写清宝宝名。
- **接收人**：该家庭全部活跃成员，逐人过滤「开关已开 → 有 openid 绑定 → 有剩余订阅次数」。
- **幂等键**：`vaccination_reminder:{userId}:{childId}:{targetDate}`，同一天重跑不会重复打扰；瞬态失败回补次数并删坑位，下轮可重试。
- **点击卡片**：跳 `pages/vaccine/vaccine?familyId=…&childId=…&focusId=…`，进接种表并滚到对应剂次；缺参则不填 `page`，落首页。

## 2. 偏好与授权

`GET /preferences` 按 `NotificationScene.values()` 补齐全部场景（表里没行＝从未配置过，默认 `enabled=false`、配额 0），因此新增场景不需要数据库迁移。

```json
{ "code": 0, "message": "ok",
  "data": { "items": [
    { "sceneKey": "diary_published", "enabled": false, "remaining": 0, "grantedTotal": 0, "consumedTotal": 0 },
    { "sceneKey": "interaction_digest", "enabled": false, "remaining": 0, "grantedTotal": 0, "consumedTotal": 0 },
    { "sceneKey": "vaccination_reminder", "enabled": false, "remaining": 0, "grantedTotal": 0, "consumedTotal": 0 }
  ] } }
```

- `PUT /preferences` body `{ "items": [{ "sceneKey": "...", "enabled": true }] }`：**只改开关，不碰配额**。
- `POST /grants` body `{ "context": {...}, "grants": [{ "sceneKey": "...", "result": "accept" }] }`：只认 `accept` / `acceptWithAudio`，每次 +1、封顶 50；`reject` / `ban` / `filter` 一律不记次数。
- `GET /templates` 返回 `{ "templates": [{ "sceneKey": "...", "tmplId": "..." }] }`，只出本渠道已配置模板的场景；模板 ID 属于账号级半凭据，绝不写进仓库文件，通过环境变量注入。

## 3. 生产启用（模板与定时任务）

微信订阅消息模板 ID 是按小程序账号从公共模板库选用得到的，**不能写死在代码里**。可通过服务端 API `POST /wxaapi/newtmpl/addtemplate`（`tid` + `kidList` + `sceneDesc`）自动选用，再用 `GET /wxaapi/newtmpl/gettemplate` 核对实际字段键。

1. 当前线上选用公共模板 `54900`「疫苗倒计时提醒」（一次性订阅），关键词 `1 疫苗`、`2 接种日期`、`3 还剩天数`、`6 温馨提示`，对应字段键 `thing1` / `time2` / `number3` / `thing6`。换模板时只需改 `WechatSubscribeMessageSender` 的 `VACCINATION_REMINDER` 分支一处。
2. 环境变量注入（模板 ID 留空时该场景不出现在 `/templates` 里，前端不会弹授权，也不推送，不影响已有部署）：

| 环境变量 | 用途 | 必填 |
|---|---|---|
| `WECHAT_NOTIFY_MOCK` | `false` 才走真微信 | 是 |
| `WECHAT_APPID` / `WECHAT_SECRET` | 小程序凭据 | 是 |
| `WECHAT_TMPL_DIARY_PUBLISHED` | 新日记模板 ID | 是 |
| `WECHAT_TMPL_INTERACTION_DIGEST` | 互动汇总模板 ID | 是 |
| `WECHAT_TMPL_VACCINATION_REMINDER` | 疫苗接种提醒模板 ID | **可选** |
| `NOTIFY_VACCINATION_REMINDER_ENABLED` | `true` 开启早 8 点定时任务 | 否（默认 `false`） |
| `NOTIFY_VACCINATION_REMINDER_CRON` | 覆盖执行时间，默认 `0 0 8 * * *` | 否 |
| `NOTIFY_VACCINATION_REMINDER_ZONE` | 定时区，默认 `Asia/Shanghai` | 否 |

3. 用户在设置页「推送」里打开「疫苗接种前提醒」并点「开启 / 补充通知次数」授权。微信一次性订阅「授权 1 次发 1 条」，打开开关后日常点赞、评论、发日记、查看接种表时也会顺手补充次数；攒的条数用完后需再次授权。
