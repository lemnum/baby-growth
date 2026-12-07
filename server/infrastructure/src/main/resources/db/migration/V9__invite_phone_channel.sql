-- 注册邀请开放手机号渠道：registration_invite_channels 加 phone，并清掉误加的 phone_register_open。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- 注册邀请开放"手机号"渠道：手机号是邀请的另一种载体，不是"手机号自助注册"开关。
-- 管理员按号发邀请，对方用这个号收短信进来；没有邀请的手机号发码即 403/3003。
UPDATE system_config
   SET config_value = 'code,phone'
 WHERE config_key = 'registration_invite_channels';

-- 清掉早期版本误加的 phone_register_open（"手机号自助注册开关"）。
-- 准入只由邀请控制，不存在"无邀请也能建号"的通道。
DELETE FROM system_config WHERE config_key = 'phone_register_open';
