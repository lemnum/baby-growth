# docs

本仓库（Kuikly 跨端 + Spring Boot 后端）的设计文档：

- [dev/architecture.md](dev/architecture.md) — 目录职责、模块清单、依赖方向、构建约束
- [dev/deploy.md](dev/deploy.md) — **部署约定**（与具体机器无关）：单机 Docker + GraalVM native
  两套后端、目录约定、nginx 一处可切换的上游、`app.env` 字段清单、交叉编译的三个致命细节、
  native 三坑、升级与回滚、备份原则
- [dev/audit.md](dev/audit.md) — **内容审核接腾讯云**：两个接口、三态映射、fail-open 取舍、
  配置项、上线冒烟清单、已知盲区
- [dev/ffmpeg.md](dev/ffmpeg.md) — **缩略图/预览图生成器**：两台机器的绝对路径与版本、
  ffmpeg + heif-convert 的分工、Windows 上怎么装 libheif（含三个 DLL 坑）、
  HEIC 的网格与 `irot` 两个坑、实测数据
- [api/README.md](api/README.md) — **后端接口契约（已实现）**：响应包装、错误码全集、时间与 ID 约定
  - [api/auth.md](api/auth.md) — 静默登录、图形验证、发短信、校验登录、当前用户
  - [api/me.md](api/me.md) — 读资料、改用户名/昵称、设置或修改密码、绑定微信
  - [api/family.md](api/family.md) — 我的家庭列表、建家庭、宝宝档案（加/详情/编辑/删除/称谓）、
    成员/移除/退出、开关、转让创建者、删除家庭（三段式）
  - [api/invite.md](api/invite.md) — 发邀请、我发出的、撤销、待处理、接受/拒绝
  - [api/diary.md](api/diary.md) — 发日记、详情、编辑、删除、时间轴（游标分页）、回收站、点赞、评论、相册（按月分组）
  - [api/file.md](api/file.md) — 上传图片（两阶段发布的第一步）、取图（静态资源）
  - [api/registration-invite.md](api/registration-invite.md) — 平台级注册邀请（邀请码 / 手机号两种载体），仅管理员
  - [api/admin.md](api/admin.md) — **管理员专区**：概览、用户列表/详情/启停/角色、系统配置白名单、操作记录
- 页面清单与路由表（Kuikly `@Page`）
- 数据模型与表结构（SQLite；PG 仅测试/对照）— **事实源在本仓库 [`db/`](db/README.md)**：`db/schema.md` 当前全量结构，`db/conventions.md` 建表约定
- 跨端差异说明（Android / iOS / 鸿蒙 / H5 / 小程序）

## 两份文档的分工

| 位置 | 内容 | 谁改 |
|---|---|---|
| `docs/api/` | **已经跑通的接口**长什么样：路径、字段、每个错误码 | 改 Controller 时同步改 |
| `docs/dev/` | **与机器无关**的工程事实：架构、部署约定、审核实现、缩略图生成 | 改代码/配置时同步改 |
| `docs/db/` | **表结构事实**：当前全量结构、建表约定、改表流程 | 新增迁移时跑 `scripts/db/dump_schema.py` 刷新 |
| `ai_agents/docs/` | 需求、流程、决策、方案，以及**线上实况**（主机、规格、域名、上线开关、巡检）；表结构已迁出 | 设计变更时改 |

**本仓库会推送到远端，不写任何线上实况**：主机地址、机器规格、实测基准、服务器目录、
短信签名、账号凭据一律只在 `ai_agents`（本地仓库）。需要部署实值的人去那里取。

契约与代码不一致时**以代码为准**，先改文档。

临时草稿、调研资料请放 `ai_agents/docs/`，不要混在这里。
