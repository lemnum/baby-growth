-- 25 张表 + 索引。表结构唯一事实来源：ai_agents/docs/08-数据库表设计.md §2-§6。
-- 本文件由 ai_agents/scripts/gen-migrations.py 生成，不要手改。
-- 改表结构请改 ai_agents/docs/08-数据库表设计.md，然后重跑脚本。

-- ---------------------------------------------------------------
-- 2.1 sys_user 账户主体（不含任何登录凭证）
-- ---------------------------------------------------------------
CREATE TABLE sys_user (
  id                    INTEGER PRIMARY KEY AUTOINCREMENT,
  username              TEXT    NOT NULL,              -- 小写存储，4-20 位
  nickname              TEXT    NOT NULL DEFAULT '',
  avatar_file_id        INTEGER,
  status                TEXT    NOT NULL DEFAULT 'pending',  -- pending|active|disabled
  register_source       TEXT    NOT NULL DEFAULT 'self',     -- self|admin|invite
  register_scene        TEXT,                                -- 小程序 scene，渠道分析
  username_change_count INTEGER NOT NULL DEFAULT 0,          -- >=1 禁止自助改
  registered_at         INTEGER NOT NULL,
  activated_at          INTEGER,
  last_login_at         INTEGER,
  deleted_seq           INTEGER NOT NULL DEFAULT 0,
  deleted_at            INTEGER,
  deleted_by            INTEGER
);

-- 用户名唯一：有效期内唯一，删除后释放
CREATE UNIQUE INDEX ux_user_username  ON sys_user(username, deleted_seq);
CREATE INDEX        ix_user_status    ON sys_user(status, registered_at DESC)
                                      WHERE deleted_seq = 0;
CREATE INDEX        ix_user_avatar    ON sys_user(avatar_file_id)
                                      WHERE avatar_file_id IS NOT NULL;

-- ---------------------------------------------------------------
-- 2.2 sys_user_identity 登录凭证
-- ---------------------------------------------------------------
CREATE TABLE sys_user_identity (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id       INTEGER NOT NULL,
  provider      TEXT    NOT NULL,   -- miniapp|wechat_union|phone|email
  identifier    TEXT    NOT NULL,   -- 见下方说明
  credential    TEXT,               -- 预留（密码哈希等），验证码登录下为空
  allow_login   INTEGER NOT NULL DEFAULT 1,
  verified      INTEGER NOT NULL DEFAULT 0,
  verified_at   INTEGER,
  last_login_at INTEGER,
  created_at    INTEGER NOT NULL,
  deleted_seq   INTEGER NOT NULL DEFAULT 0,
  deleted_at    INTEGER,
  -- 07 §1.2 细节 2：绝不能建 identifier='' 的记录，否则 UNIQUE(provider,'',0)
  -- 会卡住第二个用户。约束放在库上比靠代码自觉可靠。
  CHECK (identifier <> '')
);

CREATE UNIQUE INDEX ux_identity        ON sys_user_identity(provider, identifier, deleted_seq);
CREATE INDEX        ix_identity_user   ON sys_user_identity(user_id, provider, deleted_seq);

-- 01 §3.2 的"一个用户最多 1 条可登录 phone 凭证"，用部分唯一索引落成硬约束
CREATE UNIQUE INDEX ux_identity_phone  ON sys_user_identity(user_id)
  WHERE provider = 'phone' AND allow_login = 1 AND deleted_seq = 0;

-- ---------------------------------------------------------------
-- 2.3 RBAC
-- ---------------------------------------------------------------
CREATE TABLE sys_role (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code   TEXT    NOT NULL,        -- ROLE_ADMIN|ROLE_MEMBER|ROLE_NORMAL
  role_name   TEXT    NOT NULL,
  is_system   INTEGER NOT NULL DEFAULT 0,  -- 1 = 禁删、禁改权限集，只可改名
  remark      TEXT,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
CREATE UNIQUE INDEX ux_role_code ON sys_role(role_code, deleted_seq);

CREATE TABLE sys_permission (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  perm_code    TEXT    NOT NULL,
  perm_name    TEXT    NOT NULL,
  scope        TEXT    NOT NULL,      -- system|family
  perm_group   TEXT    NOT NULL,      -- 界面分组
  is_sensitive INTEGER NOT NULL DEFAULT 0,  -- 仅 scope=system 有意义
  sort_no      INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_perm_code ON sys_permission(perm_code);
CREATE INDEX        ix_perm_scope ON sys_permission(scope, perm_group, sort_no);

CREATE TABLE sys_user_role (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id     INTEGER NOT NULL,
  role_id     INTEGER NOT NULL,
  granted_by  INTEGER,
  granted_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
CREATE UNIQUE INDEX ux_user_role  ON sys_user_role(user_id, role_id, deleted_seq);
CREATE INDEX        ix_user_role  ON sys_user_role(role_id, deleted_seq);   -- 数管理员人数

CREATE TABLE sys_role_permission (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  role_id     INTEGER NOT NULL,
  perm_id     INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
CREATE UNIQUE INDEX ux_role_perm ON sys_role_permission(role_id, perm_id, deleted_seq);

-- 配置类：覆盖更新，不做逻辑删除
CREATE TABLE sys_user_capability (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id    INTEGER NOT NULL,
  cap_code   TEXT    NOT NULL,        -- 目前仅 max_family_count
  cap_value  INTEGER NOT NULL,        -- -1 = 不限
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX ux_user_cap ON sys_user_capability(user_id, cap_code);

CREATE TABLE system_config (
  config_key   TEXT PRIMARY KEY,
  config_value TEXT NOT NULL,
  value_type   TEXT NOT NULL DEFAULT 'string',  -- string|int|bool
  remark       TEXT,
  updated_by   INTEGER,
  updated_at   INTEGER NOT NULL
);

-- ---------------------------------------------------------------
-- 2.4 审计（P1，但表先建，否则上线后再加要迁库）
-- ---------------------------------------------------------------
CREATE TABLE sys_admin_log (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  operator_id INTEGER NOT NULL,
  target_type TEXT    NOT NULL,      -- user|role|config|family
  target_id   INTEGER,
  action      TEXT    NOT NULL,      -- user.role.assign / config.write / ...
  before_json TEXT,
  after_json  TEXT,
  request_id  TEXT,
  created_at  INTEGER NOT NULL
);
CREATE INDEX ix_admin_log_created ON sys_admin_log(created_at DESC);
CREATE INDEX ix_admin_log_target  ON sys_admin_log(target_type, target_id);

-- ---------------------------------------------------------------
-- 3.1 login_session：静默登录与短信登录之间的桥
--     前端绝不传 openid（可伪造），只能由服务端暂存后凭 ticket 取回
-- ---------------------------------------------------------------
CREATE TABLE login_session (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  ticket      TEXT    NOT NULL,
  appid       TEXT    NOT NULL,
  openid      TEXT    NOT NULL,
  unionid     TEXT,
  phone       TEXT,                   -- 短信通过后回填
  user_id     INTEGER,                -- 命中/建号后回填
  stage       TEXT    NOT NULL DEFAULT 'created',  -- created|sms_sent|done
  created_at  INTEGER NOT NULL,
  expire_at   INTEGER NOT NULL,       -- 10 分钟
  consumed_at INTEGER
);
CREATE UNIQUE INDEX ux_login_ticket ON login_session(ticket);
CREATE INDEX        ix_login_expire ON login_session(expire_at);

-- ---------------------------------------------------------------
-- 3.2 sms_code（验证码存哈希，不存明文）
-- ---------------------------------------------------------------
CREATE TABLE sms_code (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  phone             TEXT    NOT NULL,
  scene             TEXT    NOT NULL,        -- login|bind
  code_hash         TEXT    NOT NULL,
  ticket            TEXT,                    -- 关联 login_session，便于排障
  expire_at         INTEGER NOT NULL,        -- 5 分钟
  verify_fail_count INTEGER NOT NULL DEFAULT 0,  -- 错 5 次作废
  used_at           INTEGER,
  request_ip        TEXT,
  created_at        INTEGER NOT NULL
);
CREATE INDEX ix_sms_code_lookup  ON sms_code(phone, scene, created_at DESC);
CREATE INDEX ix_sms_code_expire  ON sms_code(expire_at);

-- ---------------------------------------------------------------
-- 3.3 sms_send_log（配额统计 + 与运营商对账）
-- ---------------------------------------------------------------
CREATE TABLE sms_send_log (
  id              INTEGER PRIMARY KEY AUTOINCREMENT,
  phone           TEXT    NOT NULL,
  scene           TEXT    NOT NULL,
  provider        TEXT    NOT NULL DEFAULT 'tencent',
  result          TEXT    NOT NULL,          -- ok|fail
  provider_msg_id TEXT,
  error_code      TEXT,
  request_ip      TEXT,
  created_at      INTEGER NOT NULL
);
CREATE INDEX ix_sms_log_phone   ON sms_send_log(phone, created_at DESC);  -- 同号 24h 计数
CREATE INDEX ix_sms_log_ip      ON sms_send_log(request_ip, created_at DESC);
CREATE INDEX ix_sms_log_created ON sms_send_log(created_at);              -- 全站日上限

-- ---------------------------------------------------------------
-- 3.4 idempotency_key（客户端 request_id 幂等）
-- ---------------------------------------------------------------
CREATE TABLE idempotency_key (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id     INTEGER NOT NULL,
  idem_key    TEXT    NOT NULL,          -- 前端生成的 UUID
  endpoint    TEXT    NOT NULL,          -- POST:/diaries
  status      TEXT    NOT NULL DEFAULT 'processing',  -- processing|done
  result_json TEXT,                      -- 首次成功的响应快照
  created_at  INTEGER NOT NULL,
  expire_at   INTEGER NOT NULL           -- 24h
);
CREATE UNIQUE INDEX ux_idem        ON idempotency_key(user_id, idem_key);
CREATE INDEX        ix_idem_expire ON idempotency_key(expire_at);

CREATE TABLE file_asset (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  storage_type TEXT    NOT NULL DEFAULT 'local',  -- local（V1 唯一）|oss|cos
  path         TEXT    NOT NULL,                  -- 物理相对路径
  url          TEXT,
  size         INTEGER NOT NULL DEFAULT 0,
  mime         TEXT,
  width        INTEGER,                           -- 上传时服务端读取，不信前端
  height       INTEGER,
  family_id    INTEGER,                           -- 可空：用户头像为空
  biz_type     TEXT,                              -- user_avatar|child_avatar|diary|family_cover
  biz_id       INTEGER,
  uploader_id  INTEGER NOT NULL,
  status       TEXT    NOT NULL DEFAULT 'normal', -- normal|recycled|purged
  recycled_at  INTEGER,
  purge_at     INTEGER,
  deleted_by   INTEGER,
  created_at   INTEGER NOT NULL
);

CREATE INDEX ix_file_biz    ON file_asset(biz_type, biz_id);
CREATE INDEX ix_file_family ON file_asset(family_id, status);   -- 删家庭时按家庭捞文件
CREATE INDEX ix_file_purge  ON file_asset(status, purge_at);    -- 每日清理任务
CREATE INDEX ix_file_upload ON file_asset(uploader_id, created_at DESC);
-- 孤儿文件：上传后 24h 未被绑定
CREATE INDEX ix_file_orphan ON file_asset(created_at)
  WHERE biz_id IS NULL AND status = 'normal';

-- ---------------------------------------------------------------
-- 5.1 family（含三态删除：active → frozen → purging）
-- ---------------------------------------------------------------
CREATE TABLE family (
  id                 INTEGER PRIMARY KEY AUTOINCREMENT,
  name               TEXT    NOT NULL,
  cover_file_id      INTEGER,
  -- 可空：family 与 family_member 互相引用（成员要 family_id、家庭要 owner_member_id），
  -- SQLite 没有延迟约束，NOT NULL 会让"建家庭"这一步必然失败。建家庭在同一事务里插家庭 →
  -- 插成员 → 回填本列，漏回填由 §0.4.2 巡检兜底（不再用 0 之类的假引用占位）。
  owner_member_id    INTEGER,
  member_count       INTEGER NOT NULL DEFAULT 1,
  max_members        INTEGER NOT NULL DEFAULT 20,
  status             TEXT    NOT NULL DEFAULT 'active',  -- active|frozen|purging
  freeze_at          INTEGER,
  freeze_by          INTEGER,
  purge_available_at INTEGER,            -- 申请时快照，不按当前配置现算
  purge_confirm_at   INTEGER,
  created_at         INTEGER NOT NULL,
  updated_at         INTEGER,
  deleted_seq        INTEGER NOT NULL DEFAULT 0,
  deleted_at         INTEGER,
  deleted_by         INTEGER
);

CREATE INDEX ix_family_owner  ON family(owner_member_id);
-- 每日巡检：找冻结到期未确认的家庭
CREATE INDEX ix_family_frozen ON family(purge_available_at)
  WHERE status = 'frozen' AND deleted_seq = 0;

-- ---------------------------------------------------------------
-- 5.2 family_member
-- ---------------------------------------------------------------
CREATE TABLE family_member (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id   INTEGER NOT NULL,
  user_id     INTEGER NOT NULL,
  role        TEXT    NOT NULL,                 -- owner|parent|kid
  status      TEXT    NOT NULL DEFAULT 'active',-- active|removed|left
  exit_reason TEXT,                             -- kicked|left|family_purged
  joined_at   INTEGER NOT NULL,
  left_at     INTEGER,
  invite_id   INTEGER,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);

CREATE UNIQUE INDEX ux_member      ON family_member(family_id, user_id, deleted_seq);
CREATE INDEX        ix_member_user ON family_member(user_id, status, deleted_seq);  -- 我的家庭列表
CREATE INDEX        ix_member_fam  ON family_member(family_id, status, deleted_seq);

-- 每家庭最多 1 个 active owner：把 07 §9 #11 的"先降后升"从约定变成硬约束
CREATE UNIQUE INDEX ux_member_owner ON family_member(family_id)
  WHERE role = 'owner' AND status = 'active' AND deleted_seq = 0;

-- 数清某家庭各角色人数（刷开关矩阵、校验 kid 数量）
CREATE INDEX ix_member_role ON family_member(family_id, role)
  WHERE status = 'active' AND deleted_seq = 0;

-- ---------------------------------------------------------------
-- 5.3 child 宝宝档案
-- ---------------------------------------------------------------
CREATE TABLE child (
  id             INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id      INTEGER NOT NULL,
  name           TEXT    NOT NULL,
  gender         TEXT,                      -- male|female|unknown
  birthday       TEXT    NOT NULL,          -- 'YYYY-MM-DD'（D2，见下）
  avatar_file_id INTEGER,
  birth_order    INTEGER NOT NULL DEFAULT 1,
  created_by     INTEGER NOT NULL,
  created_at     INTEGER NOT NULL,
  updated_at     INTEGER,
  deleted_seq    INTEGER NOT NULL DEFAULT 0,
  deleted_at     INTEGER,
  deleted_by     INTEGER
);
CREATE INDEX ix_child_family ON child(family_id, deleted_seq, birth_order);

-- ---------------------------------------------------------------
-- 5.4 宝宝档案 ↔ kid 账号绑定（双向唯一）
-- ---------------------------------------------------------------
CREATE TABLE child_account_binding (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id   INTEGER NOT NULL,
  child_id    INTEGER NOT NULL,
  user_id     INTEGER NOT NULL,
  bound_by    INTEGER NOT NULL,
  bound_at    INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
-- 每个档案最多被 1 个账号绑定
CREATE UNIQUE INDEX ux_binding_child ON child_account_binding(child_id, deleted_seq);
-- 每个账号在同一家庭内最多绑 1 个档案
CREATE UNIQUE INDEX ux_binding_user  ON child_account_binding(family_id, user_id, deleted_seq);

-- ---------------------------------------------------------------
-- 5.5 成员 × 宝宝 的身份关系
-- ---------------------------------------------------------------
CREATE TABLE family_member_child_relation (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id   INTEGER NOT NULL,
  member_id   INTEGER NOT NULL,
  child_id    INTEGER NOT NULL,
  relation    TEXT,                       -- 可空，空则显示"家庭成员"
  created_by  INTEGER NOT NULL,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
CREATE UNIQUE INDEX ux_relation      ON family_member_child_relation(member_id, child_id, deleted_seq);
CREATE INDEX        ix_relation_child ON family_member_child_relation(child_id, deleted_seq);

-- ---------------------------------------------------------------
-- 5.6 家庭开关（5 项，创建家庭时插 5 行）
-- ---------------------------------------------------------------
CREATE TABLE family_permission_switch (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id    INTEGER NOT NULL,
  perm_code    TEXT    NOT NULL,        -- 仅 5 个可开关项
  allow_parent INTEGER NOT NULL DEFAULT 1,
  allow_kid    INTEGER NOT NULL DEFAULT 1,
  updated_by   INTEGER,
  updated_at   INTEGER NOT NULL
);
CREATE UNIQUE INDEX ux_family_switch ON family_permission_switch(family_id, perm_code);

-- ---------------------------------------------------------------
-- 5.7 单点邀请
-- ---------------------------------------------------------------
CREATE TABLE family_invite (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id         INTEGER NOT NULL,
  invitee_type      TEXT    NOT NULL,   -- phone|email|username
  invitee_value     TEXT    NOT NULL,   -- 归一化：手机号 11 位 / 邮箱与用户名小写
  invitee_user_id   INTEGER,            -- 匹配到则填，未注册为空
  preset_role       TEXT    NOT NULL,   -- parent|kid
  child_id          INTEGER,            -- preset_role=kid 时必填（应用层校验）
  status            TEXT    NOT NULL DEFAULT 'pending', -- pending|accepted|expired|revoked
  expire_at         INTEGER NOT NULL,
  created_by        INTEGER NOT NULL,
  created_at        INTEGER NOT NULL,
  accepted_at       INTEGER,
  accepted_member_id INTEGER,
  deleted_seq       INTEGER NOT NULL DEFAULT 0,
  deleted_at        INTEGER
);

-- 同一家庭对同一标识同时只允许 1 条 pending（这是必须用部分唯一索引的场景，
-- 光靠 (a,b,deleted_seq) 表达不了"只在 pending 时唯一"）
CREATE UNIQUE INDEX ux_invite_pending
  ON family_invite(family_id, invitee_type, invitee_value)
  WHERE status = 'pending' AND deleted_seq = 0;

CREATE INDEX ix_invite_user  ON family_invite(invitee_user_id, status);  -- 待处理邀请红点
CREATE INDEX ix_invite_value ON family_invite(invitee_type, invitee_value, status);  -- 注册后自动匹配
CREATE INDEX ix_invite_expire ON family_invite(expire_at) WHERE status = 'pending';

-- ---------------------------------------------------------------
-- 6.1 diary
-- ---------------------------------------------------------------
CREATE TABLE diary (
  id                  INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id           INTEGER NOT NULL,
  child_id            INTEGER NOT NULL,
  author_member_id    INTEGER NOT NULL,
  author_user_id      INTEGER NOT NULL,
  title               TEXT,                     -- 可空，<=60
  text_content        TEXT,                     -- 可空，<=2000
  image_count         INTEGER NOT NULL DEFAULT 0,
  like_count          INTEGER NOT NULL DEFAULT 0,
  comment_count       INTEGER NOT NULL DEFAULT 0,
  post_time           INTEGER NOT NULL,         -- 业务时间，可早于 created_at（补录）
  status              TEXT    NOT NULL DEFAULT 'normal',   -- normal|hidden|deleted
  audit_status        TEXT    NOT NULL DEFAULT 'auditing', -- pass|auditing|reject
  audit_reject_reason TEXT,
  edit_count          INTEGER NOT NULL DEFAULT 0,
  created_at          INTEGER NOT NULL,
  updated_at          INTEGER,
  deleted_seq         INTEGER NOT NULL DEFAULT 0,
  deleted_at          INTEGER,
  deleted_by          INTEGER,
  purge_at            INTEGER                     -- 删除时快照：deleted_at + file_retention_days
);

-- 时间轴主查询：WHERE child_id=? AND deleted_seq=0 AND (post_time,id) < (?,?)
--                    ORDER BY post_time DESC, id DESC LIMIT ?
CREATE INDEX ix_diary_timeline ON diary(child_id, post_time DESC, id DESC)
  WHERE deleted_seq = 0;

-- 相册「整个家庭」范围
CREATE INDEX ix_diary_family ON diary(family_id, post_time DESC, id DESC)
  WHERE deleted_seq = 0;

-- 我的日记 / 最近删除（本人 + 创建者视角）
CREATE INDEX ix_diary_author  ON diary(author_user_id, post_time DESC);
CREATE INDEX ix_diary_deleted ON diary(family_id, deleted_at DESC)
  WHERE deleted_seq <> 0;

-- 审核超时补偿任务
CREATE INDEX ix_diary_auditing ON diary(created_at)
  WHERE audit_status = 'auditing' AND deleted_seq = 0;

-- purge_at 是**删除那一刻**算好的快照（deleted_at + file_retention_days），不是查询时现算。
-- 管理员把保留期从 30 天改成 7 天，不能让已经在回收站里的记录瞬间变成不可恢复——与
-- family.purge_available_at 同一条规则（07 §7.2）。图片的 purge_at 用同一个快照值写进
-- file_asset，两边对不上就会出现"日记还能恢复、图已经没了"。

-- ---------------------------------------------------------------
-- 6.2 diary_image（无独立生命周期，不加 deleted_seq）
-- ---------------------------------------------------------------
CREATE TABLE diary_image (
  id      INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id INTEGER NOT NULL,
  file_id  INTEGER NOT NULL,
  sort_no  INTEGER NOT NULL,          -- 0..8
  width    INTEGER NOT NULL DEFAULT 0,
  height   INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_image_sort ON diary_image(diary_id, sort_no);
CREATE UNIQUE INDEX ux_image_file ON diary_image(file_id);   -- 一张图只能属于一条日记
CREATE INDEX        ix_image_file ON diary_image(file_id);   -- 删文件时反查引用

-- ---------------------------------------------------------------
-- 6.3 diary_like
-- ---------------------------------------------------------------
CREATE TABLE diary_like (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id    INTEGER NOT NULL,
  family_id   INTEGER NOT NULL,
  member_id   INTEGER NOT NULL,
  user_id     INTEGER NOT NULL,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);
-- 并发点赞的幂等兜底：ON CONFLICT DO NOTHING 依赖这条索引
CREATE UNIQUE INDEX ux_like     ON diary_like(diary_id, user_id, deleted_seq);
CREATE INDEX        ix_like_list ON diary_like(diary_id, deleted_seq, created_at);

-- ---------------------------------------------------------------
-- 6.4 diary_comment（扁平 + 引用，无 parent_id）
-- ---------------------------------------------------------------
CREATE TABLE diary_comment (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id          INTEGER NOT NULL,
  family_id         INTEGER NOT NULL,
  author_member_id  INTEGER NOT NULL,
  author_user_id    INTEGER NOT NULL,
  quote_comment_id  INTEGER,            -- 可空
  quote_content     TEXT,               -- 引用内容快照
  quote_author_name TEXT,               -- 引用作者昵称快照
  content_type      TEXT    NOT NULL DEFAULT 'emoji',  -- emoji|text
  content           TEXT    NOT NULL,
  status            TEXT    NOT NULL DEFAULT 'normal',
  created_at        INTEGER NOT NULL,
  deleted_seq       INTEGER NOT NULL DEFAULT 0,
  deleted_at        INTEGER,
  deleted_by        INTEGER
);
CREATE INDEX ix_comment_diary ON diary_comment(diary_id, deleted_seq, created_at);
CREATE INDEX ix_comment_quote ON diary_comment(quote_comment_id)
  WHERE quote_comment_id IS NOT NULL;
