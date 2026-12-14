# 建表与改表约定（SQLite）

> 事实副本，随本仓库走。原文出自 `ai_agents/docs/08-数据库表设计.md` §0，那边是设计过程，可能滞后；
> **冲突时以本文件 + `schema.md` + `db/migration/*.sql` 为准。**
> 这里写的都是「看 SQL 看不出来、但改错就出事」的规则；当前结构见 `schema.md`。
> 文中「见 §8.x」「§12」等引用指向原 08 的增量与待办章节，属设计过程，留在 ai_agents，不影响规则本身。

## 0. 通用约定

### 0.1 命名与类型

| 项 | 约定 |
|---|---|
| 表名 | 平台表 `sys_` 前缀；业务表无前缀（`family` / `child` / `diary`） |
| 主键 | `id INTEGER PRIMARY KEY AUTOINCREMENT` |
| 时间 | `INTEGER`，UTC 毫秒时间戳 |
| 布尔 | `INTEGER` 0/1 |
| 计数 | `INTEGER NOT NULL DEFAULT 0` |
| 枚举 | `TEXT`，值在代码里定义为常量，**不建 CHECK 常量表** |
| 文本 | `TEXT`，长度由应用层校验 |
| 索引命名 | `ux_` 唯一 / `ix_` 普通 |

### 0.2 主键必须用 `AUTOINCREMENT`（不是可选项）

SQLite 的 `INTEGER PRIMARY KEY` 在删除末行后会**复用 id**。而本方案 `deleted_seq = id`，一旦复用就会出现：

```
第 1 行 (family A) 被删 → deleted_seq = 7
新插入行 id 重新拿到 7 → 该行将来被删 → deleted_seq = 7
→ 同 key 下两条 deleted_seq=7 → UNIQUE(family_id, deleted_seq) 冲突
```

加 `AUTOINCREMENT` 后 id 单调递增不复用，冲突不可能发生。代价是维护 `sqlite_sequence` 表，单机场景可忽略。

### 0.3 逻辑删除

`deleted_seq INTEGER NOT NULL DEFAULT 0`；有效记录恒 `0`，删除时**写自身 `id`**；所有业务查询恒带 `deleted_seq = 0`。

**例外（三类，都不加 `deleted_seq`，理由必须记住）**：

| 表 | 为什么不用 |
|---|---|
| `system_config` / `sys_user_capability` / `family_permission_switch` | 配置类，直接覆盖更新，不需要历史行。`family_permission_switch` 是 V13 之前的开关模型，数据已搬走、代码不读（见 §8.15） |
| `sys_permission` | 字典表，由代码管理，不允许运行时增删 |
| `family_role_template` / `family_role_template_permission` / `family_role` / `family_role_permission` | 权限配置，改动即覆盖。`updated_by` + `updated_at` 已经能回答"谁在什么时候把它改成这样"，留历史行只会让"当前生效的是哪一行"需要额外判定 |
| `diary_image` | 随日记同生共死（编辑换图时整组重写，不保留历史位置），无独立生命周期 |
| `file_asset` | 用 `status` 三态（normal/recycled/purged）表达，见 01 §4 |

### 0.4 外键：不建、不开强制（D1，已确认）

`PRAGMA foreign_keys = OFF`，且 **DDL 里一条 `REFERENCES` 都不写**。三个理由：

1. **逻辑删除下 FK 表达不了"有效引用"**——父行还在，只是 `deleted_seq != 0`，FK 依然通过，等于没校验。
2. 家庭删除的批量遍历会大量写行，FK 逐行校验增加写放大（SQLite 单写者，这是实打实的延迟）。
3. SQLite 的 FK 需要子表列上有索引，否则每次写入全表扫——多一层容易忘的负担。

**代价必须明说**：数据库不再挡任何悬空引用，写错一个 `child_id` 也能存进去。所以引用完整性全部下沉到应用层，且必须按 §0.4.1 的清单逐条实现，**不能只靠巡检**——巡检是兜底告警，不是约束。

> 与 07 §9 的关系：那 16 条顺序陷阱里有一半（绑文件、邀请接受、转让、成员移出）本质都是"引用一致性"，FK 关掉后这些顺序要求更是一步都不能省。

#### 0.4.1 引用完整性责任清单（外键的替代品）

| 引用 | 场景 | 由谁在哪一步保证 | 失败表现（若漏） |
|---|---|---|---|
| `diary.child_id → child` | 发布日记 | 发布事务内先 `requireFamily(familyId,'diary.post')`，再用 `child_id` 反查 `child.family_id == familyId` | 把日记发到别人家孩子名下 |
| `diary.family_id → family` | 同上 | 同上（`family_id` 与 `child_id` 同源推导，**不接受前端各传一个**） | 跨家庭串数据 |
| `diary_image.diary_id → diary` | 发布 / 删除 | 发布事务内 `INSERT` 时同事务写入；删除靠 `deleted_seq` 级联（不改 `diary_image`） | 孤儿图片行 |
| `diary_image.file_id → file_asset` | 发布 | 绑定时 `UPDATE file_asset SET biz_id=? WHERE id=? AND biz_id IS NULL`，**判影响行数=1** | 一张图被两条日记引用 |
| `diary_like.diary_id → diary` | 点赞 | 先 `requireFamily` 再按 `diary.family_id` 取家庭 | 给不存在/别人的日记点赞 |
| `diary_comment.quote_comment_id → diary_comment` | 引用评论 | 校验被引记录 `diary_id` 与当前一致且 `deleted_seq=0` | 跨日记引用 |
| `family_member.family_id → family` | 所有家庭接口 | `requireFamily` 第一步用 `family_id + user_id` 查成员，查不到 404 | — |
| `family.owner_member_id → family_member` | 创建 / 转让 | 创建家庭同一事务内先插 owner 成员再回填；转让先降后升（`ux_member_owner` 兜底） | owner 指向已移出成员 |
| `child_account_binding.child_id → child`、`user_id → sys_user` | 绑定 | 事务内校验档案 `family_id` 一致、账号在该家庭是 `kid`、档案未被绑定（两条唯一索引兜底） | 档案绑到外家庭账号 |
| `family_permission_switch.family_id → family` | 建家庭（V13 前） | 建家庭事务内**同批插 5 行**。V13 起改为同批插 `family_role` 3 行 + `family_role_permission` 21 行，理由一样：缺行就是权限漂移 | 权限判定读不到格子，退化成默认值 |
| `family_invite.child_id → child` | kid 邀请 | `preset_role=kid` 时校验 `child_id` 属于该家庭且未绑定 | 邀请绑到不存在档案 |
| `file_asset.biz_id → 各业务表` | 业务删除 | **V1 软删时不动文件**（留给回收站恢复，见 §12）；做回收站时在 purge 事务里置 `recycled` + 算 `purge_at` | 文件永不回收，磁盘只增不减 |
| `sys_user_role.role_code` | 授权 | 只允许从 `sys_role` 现有行里选，`is_system` 角色禁改权限集 | 授予不存在的角色 |

两条纪律：

- **凡是 `*_id` 出现在请求参数里的，一律反查归属，不信前端传的父子关系**（07 §0.3 已定，这里是它在每个字段上的落点）。
- **凡是"插入子行"的接口，父行的存在性与归属必须在同一事务内确认**，不能先查后插（中间可能被并发删掉）。

#### 0.4.2 孤儿巡检（兜底，每日）

外键关掉后，巡检是最后一道网。命中即告警，不自动修（自动修可能掩盖真 bug）：

```sql
-- 1. 日记挂在不存在的宝宝档案上
SELECT 'diary.child' AS chk, d.id, d.child_id
  FROM diary d LEFT JOIN child c ON c.id = d.child_id
 WHERE c.id IS NULL AND d.deleted_seq = 0 LIMIT 100;

-- 2. 日记的 family_id 与宝宝档案的家庭不一致（最危险的一类）
SELECT 'diary.family_mismatch' AS chk, d.id, d.family_id, c.family_id
  FROM diary d JOIN child c ON c.id = d.child_id
 WHERE d.family_id <> c.family_id AND d.deleted_seq = 0 LIMIT 100;

-- 3. 图片行指向不存在的日记
SELECT 'diary_image.diary' AS chk, i.id, i.diary_id
  FROM diary_image i LEFT JOIN diary d ON d.id = i.diary_id
 WHERE d.id IS NULL LIMIT 100;

-- 4. 图片引用不存在的文件
SELECT 'diary_image.file' AS chk, i.id, i.file_id
  FROM diary_image i LEFT JOIN file_asset f ON f.id = i.file_id
 WHERE f.id IS NULL LIMIT 100;

-- 5. 成员挂在不存在的家庭上
SELECT 'member.family' AS chk, m.id, m.family_id
  FROM family_member m LEFT JOIN family f ON f.id = m.family_id
 WHERE f.id IS NULL AND m.deleted_seq = 0 LIMIT 100;

-- 6. 家庭的 owner_member_id 不是本家庭的 active 成员
--    V13 起不再判 m.role = 'owner'：role 里已经没有这个取值，创建者也是 'parent'。
--    写成 role = 'owner' 的话，这条巡检对每个家庭都成立，会把全库报成异常。
SELECT 'family.owner' AS chk, f.id, f.owner_member_id
  FROM family f LEFT JOIN family_member m
    ON m.id = f.owner_member_id AND m.family_id = f.id
   AND m.status = 'active' AND m.deleted_seq = 0
 WHERE f.deleted_seq = 0 AND f.status <> 'purging' AND m.id IS NULL LIMIT 100;

-- 7. 绑定指向已删除档案或已退出成员
SELECT 'binding.stale' AS chk, b.id, b.child_id, b.user_id
  FROM child_account_binding b
  LEFT JOIN child c ON c.id = b.child_id AND c.deleted_seq = 0
  LEFT JOIN family_member m ON m.family_id = b.family_id AND m.user_id = b.user_id
       AND m.status = 'active' AND m.deleted_seq = 0
 WHERE b.deleted_seq = 0 AND (c.id IS NULL OR m.id IS NULL) LIMIT 100;

-- 8. 绑定指向一条不存在的业务行（真正悬空）
--    注意：日记被软删**不算**——行还在，图片故意留成 normal 等回收站恢复，见 §12。
--    "软删后长期没恢复也没回收"的堆积由回收站 purge 任务负责，不是这条巡检的事。
SELECT 'file.dangling' AS chk, f.id, f.biz_type, f.biz_id
  FROM file_asset f
  LEFT JOIN diary d ON f.biz_type = 'diary' AND d.id = f.biz_id
 WHERE f.status = 'normal' AND f.biz_type = 'diary' AND f.biz_id IS NOT NULL
   AND d.id IS NULL LIMIT 100;
```

前 6 条是"数据错了"，第 7 条是"状态没跟上"，第 8 条是"引用悬空"，三类要分开看指标：
第 7 条通常意味着某个删除/退出流程漏了补偿，第 8 条通常意味着业务行被物理删掉了（不该发生）。

### 0.5 PRAGMA 初始化（每次打开连接都要设）

```sql
PRAGMA journal_mode = WAL;          -- 读写不互斥，单写者场景必开
PRAGMA busy_timeout = 5000;         -- 抢不到写锁时等 5s 而不是立刻报错
PRAGMA synchronous = NORMAL;        -- WAL 下的推荐值，掉电最多丢最后一个事务
PRAGMA foreign_keys = OFF;
PRAGMA temp_store = MEMORY;
```

**建库前**额外执行一次（之后不可改，必须在新库上设）：

```sql
PRAGMA auto_vacuum = INCREMENTAL;
```

原因：日记图物理删除后 DB 文件不会自动缩小，`INCREMENTAL` 允许后续用 `PRAGMA incremental_vacuum(N)` 逐步回收，避免整库 `VACUUM`（会锁库很久）。

**时钟**：所有 `created_at` 由应用层生成并传入，**不用 SQLite 的 `strftime('now')`**。单一时钟源，避免应用与数据库时钟漂移导致游标翻页错乱。
