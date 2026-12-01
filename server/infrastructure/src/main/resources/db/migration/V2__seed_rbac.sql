-- RBAC 种子：3 个系统角色、30 个权限点、角色授权。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

INSERT INTO sys_role (role_code, role_name, is_system, remark, created_at) VALUES
 ('ROLE_ADMIN',  '系统管理员', 1, '锁定：禁删、禁改权限集', 0),
 ('ROLE_MEMBER', '会员用户',   1, '锁定：禁删、禁改权限集', 0),
 ('ROLE_NORMAL', '普通用户',   1, '锁定：禁删、禁改权限集', 0);

INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no) VALUES
-- scope = system（走 RBAC）
 ('user.view',                 '查看用户',       'system', '用户', 1, 10),
 ('user.create',               '手动建号',       'system', '用户', 1, 20),
 ('user.disable',              '禁用/启用用户',  'system', '用户', 1, 30),
 ('user.role.assign',          '分配角色',       'system', '用户', 1, 40),
 ('user.capability.override',  '覆盖用户能力',   'system', '用户', 1, 50),
 ('config.registration.write', '注册开关',       'system', '配置', 1, 60),
 ('config.retention.write',    '文件保留天数',   'system', '配置', 1, 70),
 ('config.sms.write',          '短信频控',       'system', '配置', 1, 80),
 ('config.family.write',       '家庭配额与上限', 'system', '配置', 1, 90),
 ('file.recycle.manage',       '回收站管理',     'system', '运维', 0, 100),
 ('admin.log.view',            '审计日志',       'system', '运维', 0, 110),
 ('family.create',             '创建家庭',       'system', '家庭', 0, 120),
 ('family.custom_storage',     '家庭自定义存储', 'system', '家庭', 0, 130),
-- scope = family（走家庭角色 × 开关）；is_sensitive 对 family 无意义，恒 0
 ('child.edit',                '编辑宝宝档案',   'family', '宝宝', 0, 10),
 ('child.create',              '添加宝宝档案',   'family', '宝宝', 0, 20),
 ('child.delete',              '删除宝宝档案',   'family', '宝宝', 0, 30),
 ('child.bind',                '绑定小孩账号',   'family', '宝宝', 0, 40),
 ('member.invite',             '邀请成员',       'family', '成员', 0, 50),
 ('member.remove',             '移除成员',       'family', '成员', 0, 60),
 ('member.relation.edit',      '设置身份关系',   'family', '成员', 0, 70),
 ('family.info.edit',          '编辑家庭信息',   'family', '家庭', 0, 80),
 ('family.switch.write',       '配置家庭开关',   'family', '家庭', 0, 90),
 ('family.transfer',           '转让创建者',     'family', '家庭', 0, 100),
 ('family.delete',             '删除家庭',       'family', '家庭', 0, 110),
 ('diary.post',                '发日记',         'family', '内容', 0, 120),
 ('diary.comment',             '评论',           'family', '内容', 0, 130),
 ('diary.delete.own',          '删/恢复自己的日记','family','内容', 0, 140),
 ('diary.delete.any',          '删他人日记',     'family', '内容', 0, 150),
 ('comment.delete.own',        '删自己的评论',   'family', '内容', 0, 160),
 ('comment.delete.any',        '删他人评论',     'family', '内容', 0, 170);

-- 角色 → 权限（用 perm_code 关联，避免手写 id）
INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_ADMIN' AND p.scope = 'system';

INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_MEMBER'
   AND p.perm_code IN ('family.create', 'family.custom_storage');

INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_NORMAL' AND p.perm_code = 'family.create';
