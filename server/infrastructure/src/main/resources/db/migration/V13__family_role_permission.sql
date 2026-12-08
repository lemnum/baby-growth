-- ---------------------------------------------------------------------------
-- V13 家庭权限：从「两列开关」升级为「角色 × 权限」
--
-- 结构分两层，模板层归系统管理员，实例层归家庭创建者：
--   模板：family_role_template（3 行）/ family_role_template_permission（21 行）
--   实例：family_role（每家庭 3 行）/ family_role_permission（每家庭 21 行）
--
-- 三个决定必须记住：
-- 1. 角色名字的唯一来源是模板表，不进代码常量。将来加第 4 个角色只需插一行模板
--    再给新建家庭拷贝，不用发版。
-- 2. 家庭拥有的是**整份快照**（3 + 21 行），不是"覆盖层"。若只落改过的格子、读取时
--    回落模板，管理员改模板会连带改掉所有老家庭没动过的那一格——那正是"不追溯"的反面。
-- 3. owner 不再写进 family_member.role。身份的唯一事实来源是 family.owner_member_id，
--    role 只表达权限档位。存量的 role='owner' 行降为 'parent'，并拆掉 ux_member_owner。
--
-- 旧表 family_permission_switch 本版**不删**：旧 jar 仍在读它，删掉就无法回滚。
-- 数据已拆入新表，代码不再读写旧表，稳定后由 V14 删除（expand-contract）。
-- ---------------------------------------------------------------------------

-- --------------------------------------------------------------- 模板层

CREATE TABLE family_role_template (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code  TEXT    NOT NULL,          -- parent | relative | kid
  role_name  TEXT    NOT NULL,          -- 家长 / 亲友 / 小孩
  is_builtin INTEGER NOT NULL DEFAULT 1,
  sort_order INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  updated_by INTEGER
);

CREATE UNIQUE INDEX ux_family_role_tpl ON family_role_template(role_code);

CREATE TABLE family_role_template_permission (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code  TEXT    NOT NULL,
  perm_code  TEXT    NOT NULL,
  allow      INTEGER NOT NULL,
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);

CREATE UNIQUE INDEX ux_family_role_tpl_perm
  ON family_role_template_permission(role_code, perm_code);

-- --------------------------------------------------------------- 实例层

CREATE TABLE family_role (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id   INTEGER NOT NULL,
  role_code   TEXT    NOT NULL,
  role_name   TEXT    NOT NULL,         -- 建家庭时从模板拷贝，之后快照，不随模板变
  is_builtin  INTEGER NOT NULL DEFAULT 0,
  sort_order  INTEGER NOT NULL DEFAULT 0,
  updated_at  INTEGER NOT NULL,
  updated_by  INTEGER
);

CREATE UNIQUE INDEX ux_family_role ON family_role(family_id, role_code);

CREATE TABLE family_role_permission (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id  INTEGER NOT NULL,
  role_code  TEXT    NOT NULL,
  perm_code  TEXT    NOT NULL,
  allow      INTEGER NOT NULL,
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);

CREATE UNIQUE INDEX ux_family_role_perm
  ON family_role_permission(family_id, role_code, perm_code);

-- --------------------------------------------------------------- 权限字典

-- 两个新权限点。判定逻辑读代码常量（SWITCHABLE_PERMS），这两行只为字典完整：
-- 管理端渲染勾选、文档对照、以及 sys_permission 的 scope=family 分组。
-- 用 WHERE NOT EXISTS 而不是 INSERT OR IGNORE：这张表没有 perm_code 唯一索引，OR IGNORE 不会去重。
INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no)
SELECT 'growth.edit', '编辑生长记录', 'family', '宝宝', 0, 25
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE perm_code = 'growth.edit');

INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no)
SELECT 'diary.like', '点赞', 'family', '内容', 0, 175
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE perm_code = 'diary.like');

-- --------------------------------------------------------------- 模板种子

-- OR IGNORE：测试库重建/迁移重试时不因唯一键中断
INSERT OR IGNORE INTO family_role_template
    (role_code, role_name, is_builtin, sort_order, updated_at)
VALUES
    ('parent',   '家长', 1, 1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', '亲友', 1, 2, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      '小孩', 1, 3, CAST(strftime('%s','now') AS INTEGER) * 1000);

-- 21 行 = 7 项 × 3 角色。亲友只读 + 评论/点赞/删自己的评论；小孩不能编辑档案与生长记录。
INSERT OR IGNORE INTO family_role_template_permission (role_code, perm_code, allow, updated_at) VALUES
    ('parent',   'child.edit',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'child.edit',         0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'child.edit',         0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'growth.edit',        1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'growth.edit',        0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'growth.edit',        0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'diary.post',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'diary.post',         0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'diary.post',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'diary.comment',      1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'diary.comment',      1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'diary.comment',      1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'diary.like',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'diary.like',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'diary.like',         1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'diary.delete.own',   1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'diary.delete.own',   0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'diary.delete.own',   1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('parent',   'comment.delete.own', 1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'comment.delete.own', 1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'comment.delete.own', 1, CAST(strftime('%s','now') AS INTEGER) * 1000);

-- --------------------------------------------------------------- 存量迁移

-- 每个家庭补 3 行角色，名字/排序全部来自模板。OR IGNORE 让重跑安全。
INSERT OR IGNORE INTO family_role
    (family_id, role_code, role_name, is_builtin, sort_order, updated_at)
SELECT f.id, t.role_code, t.role_name, t.is_builtin, t.sort_order,
       CAST(strftime('%s','now') AS INTEGER) * 1000
FROM family f
CROSS JOIN family_role_template t;

-- owner 降为 parent：身份交给 family.owner_member_id。
-- 这一步在 DROP INDEX 之前执行是安全的——索引还在时更新成 parent 只会让它变空，不会冲突。
UPDATE family_member SET role = 'parent' WHERE role = 'owner';

-- 拆掉「每家庭最多 1 个 active owner」的部分唯一索引：作者身份不再由 role 表达，
-- 留着它只会让"把某人升成 parent 后又被要求唯一"这类误解延续。
DROP INDEX IF EXISTS ux_member_owner;

-- 6a. 旧开关两列拆成两行，保留各家庭实际改过的值
INSERT OR IGNORE INTO family_role_permission
    (family_id, role_code, perm_code, allow, updated_by, updated_at)
SELECT family_id, 'parent', perm_code, allow_parent, updated_by, updated_at
  FROM family_permission_switch
UNION ALL
SELECT family_id, 'kid',    perm_code, allow_kid,    updated_by, updated_at
  FROM family_permission_switch;

-- 6b. 再用模板补齐没落行的格子：relative 的 7 行 + 本次新增两项（growth.edit / diary.like）
--     必须排在 6a 之后且用 OR IGNORE，否则会把家长已关掉的开关弹回打开。
INSERT OR IGNORE INTO family_role_permission
    (family_id, role_code, perm_code, allow, updated_at)
SELECT f.id, t.role_code, t.perm_code, t.allow,
       CAST(strftime('%s','now') AS INTEGER) * 1000
FROM family f
CROSS JOIN family_role_template_permission t;

-- --------------------------------------------------------------- 迁移自检
-- SQLite 的 RAISE() 只能出现在触发器里，所以用「CHECK (v = 0) 的临时表」当断言：
-- 任何一条 INSERT 的计数不为 0，CHECK 失败 → 整个迁移回滚，不留半个状态。

CREATE TEMP TABLE IF NOT EXISTS _assert_zero (v INTEGER NOT NULL CHECK (v = 0));

INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM family_member
WHERE role NOT IN ('parent', 'relative', 'kid');

INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM family f
WHERE NOT EXISTS (SELECT 1 FROM family_role r WHERE r.family_id = f.id);

-- 用 < 而不是 !=：将来允许家庭自建角色时行数会多于模板
INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM family f
WHERE (SELECT COUNT(*) FROM family_role_permission p WHERE p.family_id = f.id)
    < (SELECT COUNT(*) FROM family_role_template_permission);

DROP TABLE _assert_zero;
