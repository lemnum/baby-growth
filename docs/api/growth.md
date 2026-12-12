# 生长记录（`/api/families/{familyId}/children/{childId}/growth`）

> **状态：已接入。** 服务端实现见 `server/adaptor/.../GrowthController.java`、
> `server/application/.../growth/GrowthService.java`；参考值来自 `GrowthReference.java`。
> 前端 `pages/growth` 与本文一一对应，改字段名要两边一起改。

身高、体重、头围的按月记录，配合百分位参考曲线。**一个宝宝一天一条**，没有用户侧的多条概念。

## 0. 通用约定

| 项 | 约定 |
|---|---|
| 数值单位 | **cm / kg，可带小数**（`heightCm` 1 位、`weightKg` 2 位、`headCm` 1 位）。库里存的是整数放大（毫米 / 克），但那是存储细节，不再往 API 泄漏 |
| 精度 | 超出上述位数的输入**四舍五入**，不报错：`headCm: 42.05 → 42.1`。返回值永远是"存下来的那个数"，前端不用自己取整 |
| 日期 | `measuredOn` 用 `"YYYY-MM-DD"` 字符串，与 `child.birthday` 同构。**不用毫秒**——纯日期语义，按毫秒存跨时区会飘一天 |
| 年龄 | `ageMonths` 由服务端算（`(measuredOn − birthday) / 30.4375`）随响应返回，**不落库、不缓存**。改生日它就跟着变 |
| 没量的一项 | `null`，不是 `0`。三项全 `null` 直接拒 |
| 权限 | 写操作（POST/PUT/DELETE）需要 `growth.edit`；读操作任意成员 |
| 冷静期 / 待删除 | 读得到，写不了（`403/3012` / `403/3020`） |

## 1. 列表

```
GET /api/families/{familyId}/children/{childId}/growth?page=1&pageSize=20
Authorization: Bearer <token>
```

按 `measuredOn` 倒序（最近一次在最前）。分页形状与回收站一致：

```json
{
  "total": 12,
  "page": 1,
  "pageSize": 20,
  "items": [
    {
      "id": 41,
      "measuredOn": "2026-11-20",
      "ageMonths": 5.6,
      "heightCm": 66.5,
      "weightKg": 7.42,
      "headCm": 42.0,
      "recordedByName": "朵朵妈",
      "recordedByRelation": "妈妈",
      "createdAt": 1763600000000
    }
  ]
}
```

- `ageMonths` 带小数：列表显示时四舍五入成"6 个月"，曲线用它落点。**两处用同一个数**
- `recordedByRelation` 是记录人**对这个宝宝的称谓**（爸爸 / 妈妈 / 外婆），列表那一行优先显示它；
  `null` 表示没设过称谓，前端回落到昵称 / "家人"。与日记详情的 `authorRelation` 同一套口径
  （同一个成员对不同宝宝的称谓可以不同）
- `recordedByName` 是昵称回退用户名，`null` 时不显示"谁记的"。**不要用它当"家庭身份"**：
  账号名是 `user_13252634` 这种机器名，家人认不出来
- 冷静期（`frozen`）也读得到：那不是"能不能写"，是"还看不看得到"
- 非成员 → `404/4004`；宝宝不属于这个家庭 → `404/4005`

## 2. 新增

```
POST /api/families/{familyId}/children/{childId}/growth
Authorization: Bearer <token>
Content-Type: application/json
```

```json
{ "measuredOn": "2026-11-20", "heightCm": 66.5, "weightKg": null, "headCm": 42.0 }
```

响应 → 新建的那一条（同 §1 的 `items[]` 元素）。

规则：

| 项 | 规则 | 违反时 |
|---|---|---|
| 至少一项 | 三项不能全为 `null` / 不传 | `400/1045` |
| 数值范围 | 身高 30–250 cm、体重 0.5–150 kg、头围 20–70 cm | `400/1046` |
| 日期 | `YYYY-MM-DD`；不晚于今天；不早于 `child.birthday` | `400/1047` |
| 一天一条 | 同 `(childId, measuredOn)` 已有记录 | `409/5017` |
| 权限 | `growth.edit` | `403/3007` |
| 宝宝状态 | 待删除的档案只读 | `403/3020` |
| 家庭状态 | `frozen` | `403/3012` |

**同日重复返回 `409/5017` 而不是覆盖**：前端拿到它应当转去编辑那一天已有的记录。
静默覆盖会让"手滑填错日期"把另一天的数据擦掉，而用户看不到任何提示。

## 3. 修改（整包替换）

```
PUT /api/families/{familyId}/children/{childId}/growth/{recordId}
```

body 同 §2。语义是**整包**：漏传的字段等于清空（与编辑日记一致，不做 PATCH）。
改日期撞上已有记录同样是 `409/5017`。

返回更新后的那一条。

## 4. 删除

```
DELETE /api/families/{familyId}/children/{childId}/growth/{recordId}
```

软删（`deleted_seq`）。**不提供用户侧恢复入口**：日记进回收站是因为它是"内容"，
而生长记录是一个数，删错了重填一次即可。
记录不存在 / 已删 → `404/4006`。

## 5. 曲线数据

```
GET /api/families/{familyId}/children/{childId}/growth/series?metric=height
```

`metric ∈ height | weight | head`，其他值 → `400/1045`。

```json
{
  "metric": "height",
  "unit": "cm",
  "reference": {
    "source": "WS/T 423—2022《7岁以下儿童生长标准》附录 A",
    "ageMonths": [0, 1, 2, 3],
    "p3": [46.8, 50.4, 53.8, 56.7],
    "p50": [50.3, 54.1, 57.7, 60.8],
    "p97": [53.8, 57.8, 61.6, 64.8]
  },
  "points": [
    { "recordId": 41, "measuredOn": "2026-11-20", "ageMonths": 5.6, "value": 66.5 }
  ]
}
```

- `reference` 为 **`null`** 的两种情况：`child.gender = 'unknown'`（测不出来就别猜），
  或 `metric = head`（**本版没有接入按月头围百分位**）。前端只画自家点，不套身高体重的表
- 参考值覆盖 **0–81 月**（表最后一行是"6 岁 9 月"），共 **44 个点**：0–24 月逐月，
  之后每 3 个月一行（27、30 … 81）。记录点月龄带小数，渲染时在相邻两月线性插值
- 三条线共用同一个 `ageMonths` 横轴，按索引取值即可，不用各找一遍
- `points` 只含这个指标有值的记录，按 `ageMonths` 升序
- `unit` 由服务端给：体重是 `kg`，另外两个是 `cm`。前端不按 `metric` 猜

> **数据来源**：从国家卫健委发布的标准 PDF 里解析，数值按原文照搬（一位小数）。
> 不要手工改用"看起来更顺"的数——家长会拿它和儿保手册逐位对照。
> 标准里另有 0–3 岁头围百分位（表 A.11/A.12），要开放头围参考曲线时把这两张表补进
> `GrowthReference`，并把 `of()` 的 `head` 分支接上即可，接口形状不用改。

## 6. 错误

| HTTP | code | 场景 |
|---|---|---|
| 400 | `1045` | 三项全空 / `metric` 不合法 |
| 400 | `1046` | 数值越界（一码多用，文案由服务端给） |
| 400 | `1047` | 日期格式错 / 未来日期 / 早于生日（一码多用） |
| 403 | `3007` | 没有 `growth.edit`（含创建者关闭了该档位的家长） |
| 403 | `3012` | 家庭冷静期 |
| 403 | `3020` | 宝宝在删除倒计时里 |
| 404 | `4005` | 宝宝不属于这个家庭 |
| 404 | `4006` | 记录不存在或已删除 |
| 409 | `5017` | 这一天已经有记录了 |
