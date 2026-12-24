# docs/db — 数据库事实

本目录是**表结构事实源**，随代码走。没有 `ai_agents/` 也能改表。

| 文件 | 内容 | 谁维护 |
|---|---|---|
| [schema.md](schema.md) | **当前版本全量结构**（43 表 / 93 索引，V1–V28 实跑导出） | `scripts/db/dump_schema.py` 生成，**勿手改** |
| [conventions.md](conventions.md) | 建表与改表约定：主键、逻辑删除、不建外键、PRAGMA | 人工，改表规则变化时同步 |

- 可执行的建表语句唯一合法位置：`server/infrastructure/src/main/resources/db/migration/V*.sql`（由 `scripts/git-hooks/layout.tsv` 强制）
- 需求、方案、决策、增量演变史、线上实况：在 `ai_agents/`（本地仓库，不入 git）。**不影响本目录的完整性**

## 硬规则（改表前必读）

| # | 规则 | 违反后果 |
|---|---|---|
| 1 | 主键必须 `INTEGER PRIMARY KEY AUTOINCREMENT` | SQLite 删除末行后复用 id，撞 `UNIQUE(..., deleted_seq)` |
| 2 | 逻辑删除：`deleted_seq` 有效恒 `0`，删除时写自身 `id`；所有业务查询恒带 `deleted_seq = 0` | 删了还查得到 / 唯一键不释放 |
| 3 | 唯一索引一律带 `deleted_seq`（或部分索引 `WHERE deleted_seq = 0`） | 用户注销后手机号永久锁死 |
| 4 | **不建外键**，`PRAGMA foreign_keys = OFF`；引用完整性由应用层事务保证 | 库里没有兜底，写错 `child_id` 也能存进去 |
| 5 | 时间由应用层给 UTC 毫秒整数，**不用** `strftime('now')`；业务时间与创建时间分列 | 双时钟漂移 → 游标翻页重复/丢记录 |
| 6 | 单写者：WAL + `busy_timeout=5000` + 短事务；连接池 `maximum-pool-size: 1` | `SQLITE_BUSY` / 事务里做 HTTP 调用导致锁库 |
| 7 | PRAGMA 写进 JDBC URL；`auto_vacuum = INCREMENTAL` 只在建库前设 | 换连接就丢 PRAGMA；库文件只增不减 |
| 8 | **已执行的迁移一个字节都不能改**（checksum 变了 Flyway 启动失败）；改动只能追加 `V{n+1}` | 线上启动直接报 checksum mismatch |

细节见 [conventions.md](conventions.md)。引用完整性责任清单在原 08 §0.4.1（`ai_agents`，属设计文档）；实现时以 `application` 层事务为准。

## 表清单（36 张）

**平台账号与权限（8）**
`sys_user` · `sys_user_identity` · `sys_user_role` · `sys_user_capability` · `sys_role` · `sys_permission` · `sys_role_permission` · `sys_admin_log`

**会话与准入（6）**
`login_session` · `sms_code` · `sms_send_log` · `idempotency_key` · `registration_invite` · `registration_invite_use`

**文件（1）** `file_asset`

**家庭与角色（8）**
`family` · `family_member` · `family_invite` · `family_role` · `family_role_permission` · `family_role_template` · `family_role_template_permission` · `family_permission_switch`

**宝宝与内容（8）**
`child` · `child_account_binding` · `family_member_child_relation` · `diary` · `diary_image` · `diary_comment` · `diary_like` · `growth_record`

**疫苗（4）** `vaccine` · `vaccine_dose` · `vaccine_scheme` · `child_vaccination`

**配置（1）** `system_config`

字段、索引、唯一键的逐字定义看 [schema.md](schema.md)（或直接看迁移文件）。

## 迁移索引（V1–V21）

| 版本 | 一句话 | 形态 |
|---|---|---|
| V1 | 建表：25 张表 + 索引 | 历史由文档生成 |
| V2 | 种子：角色 / 权限点 / 角色授权 | 历史由文档生成 |
| V3 | 种子：系统配置默认值 | 历史由文档生成 |
| V4 | 平台级注册邀请（2 表 + 配置） | 历史由文档生成 |
| V5 | 用户注销申请时间 | 历史由文档生成 |
| V6 | 分段审核状态 | 历史由文档生成 |
| V7 | 图片展示副本 | 历史由文档生成 |
| V8 | 会话版本号 `token_version` | 历史由文档生成 |
| V9 | 注册邀请开放手机号渠道 | 历史由文档生成 |
| V10 | 家庭名称敏感词 + 改名时间 | 历史由文档生成 |
| V11 | 宝宝头像 / 背景 + 展示顺序 | 手写 |
| V12 | 宝宝档案待删除状态 | 手写 |
| V13 | 家庭权限：开关 → 角色 × 权限（4 表） | 手写 |
| V14 | 生长记录 | 手写 |
| V15 | 统一鉴权 + 人工审核 | 手写 |
| V16 | 疫苗目录（3 表 + 目录种子） | 手写 |
| V17 | 疫苗权限点 | 手写 |
| V18 | 家庭清理相关索引 | 手写 |
| V19 | 家庭成员备注（仅创建者可见） | 手写 |
| V20 | HPV 双价 / 四价 / 九价入目录 | 手写 |
| V21 | 审核策略热开关（2 配置项 + `config.audit.write` 权限点） | 手写 |
| V22 | 宝宝头像 / 背景显示焦点（4 列） | 手写 |
| V23 | 宝宝头像 / 背景显示缩放（2 列） | 手写 |
| V24 | 日记地点 `location_*`（名称 / 地址 / 经纬度 4 列） | 手写 |
| V25 | 服务通知（4 张表） | 手写 |
| V26 | 日记关联多个宝宝 `diary_child` | 手写 |
| V27 | 疫苗知识结构化（三栏内容 + 可预防疾病表） | 手写 |
| V28 | 邀请预设备注 `family_invite.remark`（接受时落成员备注） | 手写 |

V1–V10 历史上由 `gen-migrations.py` 从原 08 文档切片生成；**V11 起一律手写**，那个脚本已不在本仓库维护，也不该再跑（它会按旧文档重写 V1–V10 字节 → 改 checksum）。

## 改表 SOP

1. 新增 `server/infrastructure/src/main/resources/db/migration/V{n+1}__短描述.sql`，**只追加，不改旧文件**
2. `python scripts/db/dump_schema.py` — 实跑全部迁移并刷新 `schema.md`（跑不通会直接报错退出）
3. `python scripts/db/dump_schema.py --check` — 校验结构未漂移 + 约束行为断言
4. 起服务，Flyway 自动执行；`flyway_schema_history` 末行应 `success = 1`
5. 提交时带上：迁移 SQL + `schema.md` +（若加了表/改了职责）本文件表清单与迁移索引

SQLite 改列能力有限：`ALTER COLUMN` / 改类型 / 改约束**全不支持**，走「建新表 → 拷数据 → 删旧表 → 改名 → 重建索引」12 步法，整段包在事务里。

## 已知漂移（原 08 文档 vs 实际结构）

设计文档在 `ai_agents`，滞后于代码，下面几条**不要照着旧文档改**：

| 文档说 | 实际 |
|---|---|
| 32 张表 | **36 张** = V1 的 25 + V4 2 + V13 4 + V14 1 + V16 4（旧文档只算到 V14，漏了疫苗 4 张） |
| `family_permission_switch`「V13 起不读，等 V15 删」 | **仍在库中**，V15 没删 |
| 疫苗表叫 `vaccine_catalog` | 实际是 `vaccine` / `vaccine_dose` / `vaccine_scheme` |
| 迁移清单列到 V14 | 已到 **V24** |
| `sys_permission` 30 个、`sys_role_permission` 16 条、`system_config` 10 项 | 38 / 22 / 14（V15 与后续增量增加） |

本目录的 `schema.md` 由实跑生成，不受上述影响。
