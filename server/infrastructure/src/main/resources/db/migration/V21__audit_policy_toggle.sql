-- 审核策略热开关：分域（文本 / 图片），运营可在管理端在线切换，无需重启。
--
-- 为什么分域而不是一个总闸：
--   宝宝照片走腾讯云 IMS 会被判成 Teenager/Minors（label 置信度 99-100），
--   而小程序提审又要求 UGC 必须有内容安全机制（docs/dev/audit.md §7）。
--   只关图片、保留文本，既能止住误杀，又不丢提审依据。
--
-- 值域：enforce（送审，默认）/ off（直接通过）。配错值在应用层一律按 enforce 处理，
-- 不用 CHECK 约束——SQLite 改约束要重建表，且线上库已存在的行未必合规。

INSERT INTO system_config (config_key, config_value, value_type, remark, updated_at) VALUES
 ('audit_text_mode',  'enforce', 'string', '文本审核策略：enforce=送审 / off=直接通过', 0),
 ('audit_image_mode', 'enforce', 'string', '图片审核策略：enforce=送审 / off=直接通过', 0);

-- 单独一个权限码，不并进 config.*.write 里的任何一项：
-- 关审核是安全相关的运营动作，应该能只授给少数人（与短信频控、配额分开）。
INSERT INTO sys_permission (perm_code, perm_name, scope, perm_group, is_sensitive, sort_no) VALUES
 ('config.audit.write', '内容审核策略', 'system', '配置', 1, 85);

-- 管理员矩阵补齐（is_super 功能上已放行，这里是为了管理端显示与实际一致）
INSERT INTO sys_role_permission (role_id, perm_id, deleted_seq)
SELECT r.id, p.id, 0 FROM sys_role r, sys_permission p
 WHERE r.role_code = 'ROLE_ADMIN' AND p.perm_code = 'config.audit.write';
