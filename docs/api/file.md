# 文件：图片上传

1 个写接口 + 1 个静态资源前缀，都需要 token（静态资源除外，理由见 §3）。

```
POST /api/families/{familyId}/files/images   上传一张图 → fileId
GET  /files/{yyyy}/{MM}/{uuid}.{ext}         取图（静态，无 token）
```

> **为什么一次只传一张**：`wx.uploadFile` 本来就是一次一个文件。做成批量接口，
> 第 3 张失败时要么整批重传（用户白等两遍），要么返回部分成功（前端要处理半成功状态），
> 两种都比"这张失败就重传这张"差。

## 1. 上传

```
POST /api/families/{familyId}/files/images
Authorization: Bearer <token>
Content-Type: multipart/form-data

file=<二进制>          ← part 名固定为 file，改名会得到 1000 而不是"没收到文件"
```

### 响应 `data`

| 字段 | 类型 | 说明 |
|---|---|---|
| `fileId` | number | 发日记时放进 `fileIds` |
| `url` | string | 站内相对路径 `/files/2026/12/xxx.jpg`（**拼基地址后使用**） |
| `width` / `height` | number | 服务端读出的像素尺寸；WebP/HEIC 读不出时为 `0` |
| `size` | number | 字节数（服务端算的，不是客户端报的） |
| `mime` | string | `image/jpeg` / `image/png` / `image/webp` / `image/heic` |

```json
{ "code": 0, "message": "ok",
  "data": { "fileId": 41, "url": "/files/2026/12/9f2c8a1e.jpg",
            "width": 3024, "height": 4032, "size": 1843200, "mime": "image/jpeg" } }
```

### 校验

| 项 | 规则 | 失败码 |
|---|---|---|
| 家庭成员 | 必须是该家庭有效成员 | `404/4004` |
| 家庭可写 | `frozen` / `purging` 不收文件 | `403/3012` |
| 权限点 | `diary.post` 关闭时连上传也不行（否则就是免费图床） | `403/3007` |
| 大小 | ≤ 10MB（`app.file.max-bytes`） | `400/1016` |
| 格式 | 魔数必须是 JPG / PNG / WebP / HEIC 之一 | `400/1015` |
| 内容 | **上传时不审**，审核在发布那一刻（见下方） | — |

**格式只认魔数，不认文件名和 `Content-Type`**：两者都由客户端提供，把 `x.html` 改名成
`a.jpg` 就能存进来。扩展名也由服务端按嗅探结果决定，路径里不会出现客户端给的名字。

**上传不审核，审核在发布时**：用户在编辑阶段会反复选图删图，上传即审等于为最终没发出去的
照片付费。所以这里只做"格式 + 大小 + 鉴权"，落库时 `file_asset.audit_status='auditing'`，
真正送审发生在 `POST /diaries` 之后（`AuditDispatcher` 逐张读盘送审并回填）。

代价说清楚：一张已落盘但还没发布的图，磁盘上有、URL 也通（UUID 路径，猜不到），
直到被绑定或 24 小时内被孤儿清理收走。这是"不为没发出去的照片付费"换来的窗口。
假实现的裁决同样由 `app.audit.mock-verdict` 控制（`reject` 时上传直接失败、不写盘）。

**审核没出结果时图片照常入库**（`PENDING` 由本接口按通过处理并打 WARN）：上传没有"待审"这个返回态，
把文件扣着不给 `fileId` 只会让用户白等。这条与文本"扣着等 10 分钟"不一样，是接口形态决定的，
取舍见 [../dev/audit.md](../dev/audit.md) §3。

### 上传成功之后

图片这时是**孤儿**：`file_asset.biz_type` / `biz_id` 均为空，谁都还没认领它。

- 发日记时把 `fileId` 放进 `fileIds`，服务端用 CAS 认领：
  `WHERE id=? AND biz_id IS NULL AND status='normal' AND family_id=? AND uploader_id=?`，
  影响行数必须为 1，否则整条日记回滚（`400/1017`）。
- **只有上传者本人能用这张图**，同一个家庭的其他人（包括创建者）也不行——
  防止"家长传的图被拿去发一条不属于它的记录"。
- 一张图**只能属于一条日记**（`ux_image_file`）。要改图只能删了重发。
- 上传后 **24 小时内**没有被任何日记认领，就会被孤儿清理任务回收（每小时第 17 分跑一轮）：
  状态标 `recycled`、盘上文件立即删掉。用户选了图又退出不会一直占着磁盘。
  回收之后这张 `fileId` 再拿来发日记就是 `400/1017`，前端应提示"请重新选择图片"。
  时长由 `app.file.orphan-cleanup.retention-hours` 控制（默认 24）。

## 2. 上传时机（前端）

```
选图（wx.chooseMedia，count ≤ 9）
  ├─ 立刻上传这一张 → 拿到 fileId（失败就只重传这张）
  ├─ 拿到 fileId 后显示缩略图（本地路径先显示，上传完替换成 url）
  └─ 全部上传完成后才允许点"发布"
发布
  ├─ fileIds 按**选图顺序**提交，服务端按数组顺序写 sort_no
  ├─ 400/1017 → 有图作废了（被别的日记占用/不是自己传的），提示重新选图
  └─ 成功后 imageCount = fileIds.length，详情页 images 与之一致
```

不要等"发布"按钮再串行传 9 张：用户会盯着一个没有进度的转圈等十几秒。
也不要在发布失败后重新上传——`fileId` 还在，重发请求就行（孤儿清理前一直有效）。

## 3. 取图（静态资源，无 token）

```
GET /files/2026/12/9f2c8a1e.jpg
```

- **不需要 token**：`<image>` 标签发不出 `Authorization` 头，小程序和浏览器都没法给图片带凭证
- 文件名是 128 位随机 UUID，**路径本身就是凭证**（capability URL），猜不出来
- 响应带 `Cache-Control: max-age=31536000`：路径含随机串，内容永不变更
- 代价：**链接一旦泄漏（转发、截图、日志），图片就公开了**。真要做强隔离得走签名 URL
  或网关校验，那是接入 OSS/COS 时一起做的事；现在加一层半吊子鉴权只会让人误以为安全

路径穿越由两层挡住：存储层 `resolveSafely` 校验 `startsWith(root)`；Spring 的
`ResourceHttpRequestHandler` 也会拒绝 `..`。两层都有，因为将来静态映射可能挪到网关。

## 4. 本地配置

| 配置 | 默认 | 说明 |
|---|---|---|
| `app.file.root` | `./data/files` | 存储根目录。**`bootRun` 的工作目录是 `server/bootstrap`**，实际落在 `server/bootstrap/data/files` |
| `app.file.max-bytes` | `10485760` | 单张上限，必须与 `spring.servlet.multipart.max-file-size` 一致 |
| `spring.servlet.multipart.max-file-size` | `10MB` | 容器层上限。默认值只有 1MB，手机直出照片必然超 |

容器层超限抛的是 `MaxUploadSizeExceededException`，已在 `ApiExceptionHandler` 里映射成
`400/1016`——不映射的话会落到兜底变成 `500/9000「服务开小差了」`，用户只是选了张大图。

## 5. 文件的生命周期

```
上传 ──▶ normal ──┬─▶ 被日记认领 ──▶ normal（biz_type='diary', biz_id=N）
                  │                        │
                  │                        ├─ 日记删除 ──▶ recycled（purge_at = 删除时刻 + 保留期）
                  │                        │                   │
                  │                        │                   ├─ 日记恢复 ──▶ normal
                  │                        │                   └─ 到期清理 ──▶ purged（文件真的删了）
                  │                        │
                  ├─ 编辑换图被移走 ──▶ 解绑（biz_id = NULL），回到"未认领"，按上面那条 24h 规则收走
                  │
                  └─ 24h 没认领 ──▶ recycled（purge_at 为空，文件立刻删）
```

| 状态 | 含义 | 盘上文件 | 能不能被图片地址访问 |
|---|---|---|---|
| `normal` | 正常，可能已被日记引用 | 在 | 能 |
| `recycled` | 进了回收站 | **在**（要留着恢复） | 能（缩略图照样渲染） |
| `purged` | 已物理删除 | 不在 | 不能 |

两条不变量，改这段逻辑前先读：

1. **`recycled` 不等于"可以删"**。孤儿清理标 `recycled` 时顺手删盘（`purge_at` 为空）；
   回收站标 `recycled` 时不删盘（`purge_at` 有值）。到期清理只认后者。
   **编辑换图**只把 `biz_id` 解绑、不碰 `status`：被换下的图回到"未认领"，
   走上面那条 24h 孤儿保留期。不在请求线程里删盘，是因为一次换图可能带走九张图，
   而删盘失败不能把保存操作一起拖垮。
2. **删盘之前必须先用 CAS 认领**（`recycled → purged`，影响行数 1 才动磁盘）。
   顺序反过来的话，"清理扫到候选 → 用户正好点恢复"就会删掉一张刚恢复的图，
   而没有任何接口能修。

### 5.1 两档展示副本（thumb / preview）

原图是手机直出尺寸，列表、相册宫格、首页封面全拿它当缩略图用，一屏十几格就是十几 MB。
所以每张图额外有两档**展示副本**，原图只在「查看原图」和保存到相册时下载：

| 档 | 长边 | 用在哪 |
|---|---|---|
| `thumb` | 400px | 首页卡片封面、相册宫格、编辑态宫格 |
| `preview` | 1280px | 详情页单图与九宫格、全屏浏览 |
| 原图 | 上传原样 | 「查看原图」、保存到相册 |

**由服务端用 ffmpeg 生成**，异步跑：上传只落库就返回，生成任务在后台排队；
服务重启后由定时任务扫「还没有副本」的行接着做，不需要任务表。

写入顺序是 **ffmpeg 写临时区 → 写库 → mv 到正式目录**：

- 写库先于 mv，是为了让「库里有路径」这件事先成立；
- mv 失败会把列清回 `NULL` —— 库里指向不存在的文件，比没有副本更糟：读侧看到列非空就
  不回退，用户看到一张裂图，而没有任何代码会去修它；
- 临时区每小时清一次残留（只删一小时内没被碰过的），清的是「在第 2 步和第 3 步之间被 kill」的那一类。

**能转什么**：JPG / PNG / WebP 直接交给 ffmpeg；**HEIC 先经 libheif（`heif-convert`）解成
JPEG 再缩**——ffmpeg 读 HEIC 会漏掉两件要紧事：iPhone 的照片是几十个 512×512 tile 拼的，
它只交出第一块（一张"看起来成功"的左上角）；方向挂在 `irot` 属性上，它不读（竖拍照片躺着）。
libheif 这两件都对。HEIC 里主图、内嵌缩略、alpha 各占一条流，所以 ffmpeg 那一步固定
`-map 0:v:0`，alpha 丢掉（目标格式是 jpg，本来也没有透明通道）。
细节与实测数据见 `docs/dev/ffmpeg.md`。

**审核只审原图。** 副本是服务端从原图转出来的，内容同源；只有客户端自己压好再上传时，
才需要三份都送审（否则「审过的」和「看到的」可能是两张图）。

读侧的回退链在 SQL 里做完：`thumb → preview → 原图`，最终一定等于原图。
前端直接渲染 `thumbUrl` / `previewUrl`，**不要**再写 `thumb || preview || url`——
漏一处，那一处就会在这张图没有副本时白屏。

| 配置 | 默认 | 说明 |
|---|---|---|
| `app.image.ffmpeg` | `ffmpeg` | 可执行文件路径。没装时探测失败，副本不生成、全部回退原图，功能照常 |
| `app.image.timeout-ms` | `8000` | 单张超时，超时杀进程并计一次失败 |
| `app.image.max-attempts` | `3` | 同一张图最多试几次。坏图每次都失败，不设上限等于每轮定时任务重烧一次 CPU |
| `app.file.tmp` | `./data/tmp` | 临时区，**必须与 `app.file.root` 同盘**（同盘 rename 才是原子的） |
| `app.file.tmp-retention-minutes` | `60` | 临时文件保留时长 |

> 清理（孤儿 / 回收站到期）会按 `path`、`preview_path`、`thumb_path` 三个文件一起删。
> 只删原图会留下两份永远没人引用、也不会被任何后续清理选中的文件。

## 6. 错误码

| code | HTTP | 文案 | 触发点 |
|---|---|---|---|
| `1000` | 400 | 没有收到图片文件 / 图片读取失败，请重试 / 图片参数不合法 | part 缺失、读取 IO 失败、`fileIds` 里有 0 或 null |
| `1015` | 400 | 只支持 JPG / PNG / WebP / HEIC 格式的图片 | 魔数不认识 |
| `1016` | 400 | 单张图片不能超过 10MB | 用例层算字节，或容器层拦截 |
| `1017` | 400 | 图片无效或已被使用，请重新选择 | 绑定 CAS 影响行数为 0 |
| `1018` | 400 | 同一张图片不能重复添加 | `fileIds` 里有重复 id |
| `1014` | 400 | 这张图片不符合要求，请更换一张 | **不再由上传返回**；图片被驳回体现在日记详情里那段图的 `auditStatus` |
| `3007` | 403 | 创建者已关闭发日记权限 | 无 `diary.post` |
| `3012` | 403 | 该家庭已申请删除，仅可查看 | 家庭 `frozen` / `purging` |
| `4004` | 404 | 家庭不存在或你已不在该家庭中 | 非成员 |

> `1017` **不区分**"不存在 / 别人家的 / 别人传的 / 已被占用"四种原因。
> 分开报会把"这个 fileId 存在"的信息漏给不该知道的人。
