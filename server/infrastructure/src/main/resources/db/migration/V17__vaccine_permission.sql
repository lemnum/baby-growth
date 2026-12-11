-- ---------------------------------------------------------------------------
-- V17 疫苗接种权限点 vaccine.edit
--
-- 写在这里的原因（单看表看不出）：
-- 1. 权限点要落三处，缺一处就是静默失效：
--    sys_permission（字典，管理端渲染勾选）+ family_role_template_permission（新建家庭拷贝用）
--    + family_role_permission（存量家庭的快照）。V13 起家庭权限是「整份快照」，不回落模板，
--    所以只加模板不补存量家庭 → 老家庭的家长进接种页是只读的，且没有任何报错。
-- 2. owner 不需要这里授权：AccessPolicy 对 owner 恒通过，走的是 early return。
-- 3. 补存量家庭必须用 OR IGNORE 且只补 vaccine.edit 这一个格子。整表 CROSS JOIN 重刷会把
--    家长已经关掉的别的开关弹回打开（V13 的注释里踩过这条）。
-- 4. 判定链路由 FamilyService.switchAllows(familyId, member, "vaccine.edit") 走，
--    它按 perm_code 泛查，不需要改判定代码。但「配置页能不能勾选」由 FamilyService
--    .SWITCHABLE_PERMS 这个常量决定 —— 那个常量不在迁移里，实现时要同步加上，
--    否则家长页看不到这一项（不影响接口鉴权，只影响可配置范围）。
-- ---------------------------------------------------------------------------

-- --------------------------------------------------------------- 权限字典

-- 用 WHERE NOT EXISTS 而不是 INSERT OR IGNORE：sys_permission 没有 perm_code 唯一索引，
-- OR IGNORE 不会去重，重跑迁移就会插出第二条。
INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no)
SELECT 'vaccine.edit', '编辑疫苗接种', 'family', '宝宝', 0, 30
WHERE NOT EXISTS (SELECT 1 FROM sys_permission WHERE perm_code = 'vaccine.edit');

-- --------------------------------------------------------------- 模板种子

-- 家长默认开，亲友与小孩默认关。写下三行而不是「读了再说」，
-- 是为了让模板与 sys_permission 的项数永远一致（V13 的自检会数这张表）。
INSERT OR IGNORE INTO family_role_template_permission (role_code, perm_code, allow, updated_at) VALUES
    ('parent',   'vaccine.edit', 1, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('relative', 'vaccine.edit', 0, CAST(strftime('%s','now') AS INTEGER) * 1000),
    ('kid',      'vaccine.edit', 0, CAST(strftime('%s','now') AS INTEGER) * 1000);

-- --------------------------------------------------------------- 存量家庭补齐

INSERT OR IGNORE INTO family_role_permission
    (family_id, role_code, perm_code, allow, updated_at)
SELECT f.id, t.role_code, t.perm_code, t.allow,
       CAST(strftime('%s','now') AS INTEGER) * 1000
FROM family f
CROSS JOIN family_role_template_permission t
WHERE t.perm_code = 'vaccine.edit';

-- --------------------------------------------------------------- 迁移自检

CREATE TEMP TABLE IF NOT EXISTS _assert_zero (v INTEGER NOT NULL CHECK (v = 0));

-- 字典一行、模板三行
INSERT INTO _assert_zero (v) SELECT ABS(COUNT(*) - 1) FROM sys_permission WHERE perm_code = 'vaccine.edit';
INSERT INTO _assert_zero (v) SELECT ABS(COUNT(*) - 3) FROM family_role_template_permission
 WHERE perm_code = 'vaccine.edit';

-- 每个家庭 3 个角色都有这一格（缺了就是老家庭家长只读）
INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM family f CROSS JOIN family_role t
 WHERE t.family_id = f.id
   AND NOT EXISTS (SELECT 1 FROM family_role_permission p
                    WHERE p.family_id = f.id AND p.role_code = t.role_code
                      AND p.perm_code = 'vaccine.edit');

DROP TABLE _assert_zero;
