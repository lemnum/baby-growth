-- ---------------------------------------------------------------------------
-- V15 统一鉴权（系统级 RBAC 真正启用）+ 人工审核
--
-- 一个迁移装两件事，因为它们的上线顺序不能分开：
-- 审核员的鉴权走统一方法（require("diary.audit.manual")），而那个方法依赖 is_super
-- 与新权限点；拆成两个脚本的中间态会出现"接口在、权限判定还没有"的窗口。
--
-- 四条事实写在这里，因为从表结构看不出来：
-- 1. is_system 不是超管标识。V2 里 admin/member/normal 三个角色都是 is_system=1，
--    它的语义是"禁删、禁改权限集"。判断超管只能看新加的 is_super，且只有 ROLE_ADMIN 置 1。
-- 2. sys_user_role / sys_role 一直是生效的，sys_permission / sys_role_permission 此前
--    运行时零读取（纯字典）。本次起后者进入判定链路，所以下面必须把新权限点同时授给
--    ROLE_ADMIN —— is_super 会先短路放行，但授权行缺了，管理端的权限矩阵就会显示成"没给"。
-- 3. 人工审核结论是**独立一列**，绝不覆写 audit_status：refreshAudit 会按三段机器状态
--    重算总状态，写进去的结果迟早被冲掉；而且机器字段是证据链，要留给人复查。
-- 4. manual_audit_status 用 'none' 而不是 NULL：部分索引和 CAS 都能直接写 ='none'，
--    不需要 IS NULL 分支；NULL 还会让"字段没建出来"和"未审核"混成一件事。
-- ---------------------------------------------------------------------------

-- --------------------------------------------------------------- 超然标识

ALTER TABLE sys_role ADD COLUMN is_super INTEGER NOT NULL DEFAULT 0;

-- 必须执行：漏了它，管理员反而比审核员权限更小
UPDATE sys_role SET is_super = 1 WHERE role_code = 'ROLE_ADMIN';

-- --------------------------------------------------------------- 新权限点

-- 已有 13 个 system 权限点覆盖了 user.* / config.*.write / admin.log.view；
-- 这里补的是"此前没有对应权限码"的五个动作
INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no) VALUES
 ('admin.overview',       '运营概览',     'system', '运维', 0, 5),
 ('invite.manage',        '注册邀请管理', 'system', '账号', 1, 55),
 ('config.read',          '查看系统配置', 'system', '配置', 0, 58),
 ('family.role.template', '家庭角色模板', 'system', '配置', 1, 95),
 ('diary.audit.manual',   '人工审核日记', 'system', '审核', 1, 140);

-- --------------------------------------------------------------- 审核员角色

INSERT INTO sys_role (role_code, role_name, is_system, is_super, remark, created_at) VALUES
 ('ROLE_AUDITOR', '审核员', 1, 0, '锁定：人工审核 UGC', 0);

-- 审核员只拿一项：其余全部靠 is_super=0 + 这一个权限码拦住
INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_AUDITOR' AND p.perm_code = 'diary.audit.manual';

-- 管理员的矩阵补齐（功能上 is_super 已经放行，这里是为了管理端显示与实际一致）
INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_ADMIN' AND p.perm_code IN
   ('admin.overview', 'invite.manage', 'config.read', 'family.role.template', 'diary.audit.manual');

-- --------------------------------------------------------------- 人工审核字段

ALTER TABLE diary ADD COLUMN manual_audit_status TEXT NOT NULL DEFAULT 'none';  -- none|pass|reject
ALTER TABLE diary ADD COLUMN manual_audit_by     INTEGER;                       -- 审核员 user_id
ALTER TABLE diary ADD COLUMN manual_audit_at     INTEGER;                       -- UTC 毫秒
ALTER TABLE diary ADD COLUMN manual_audit_reason TEXT;                          -- 拒绝理由

-- 工作台的扫描路径。部分索引的 WHERE 必须是查询条件的一部分，
-- 所以列表 SQL 必须逐字带上 deleted_seq = 0 AND manual_audit_status = 'none'。
-- 索引列顺序与排序一致（audit_status 先用于 tab 过滤，post_time 用于游标倒序）。
CREATE INDEX ix_diary_moderation
  ON diary(audit_status, post_time DESC, id DESC)
  WHERE deleted_seq = 0 AND manual_audit_status = 'none';
