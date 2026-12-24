# 当前库结构（自动生成，勿手改）

> 本文件由 `scripts/db/dump_schema.py` 从 `db/migration/V*.sql` 实跑导出，请勿手改。
> 只读快照，**不是可执行迁移**；建库一律走 Flyway（`spring.flyway.locations=classpath:db/migration`）。
> 不含任何种子数据：权限点/角色授权/配置见 V2、V3、V15、V17，疫苗目录见 V16、V20。
> 对应版本：V1 … V28（2026-12-25 实测：43 表 / 93 索引）
>
> 之所以是 `.md` 而不是 `.sql`：`scripts/git-hooks/layout.tsv` 规定 `.sql` 只能出现在
> `db/migration/`（唯一合法建表位置），本文件是快照不是迁移，故以代码块承载。
> 校验：`python scripts/db/dump_schema.py --check`

```sql

-- child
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
, background_file_id INTEGER, sort_order        INTEGER NOT NULL DEFAULT 0, pending_delete_at INTEGER, pending_delete_by INTEGER, purge_at         INTEGER, avatar_focus_x   REAL NOT NULL DEFAULT 0.5, avatar_focus_y   REAL NOT NULL DEFAULT 0.5, background_focus_x REAL NOT NULL DEFAULT 0.5, background_focus_y REAL NOT NULL DEFAULT 0.5, avatar_zoom     REAL NOT NULL DEFAULT 1.0, background_zoom REAL NOT NULL DEFAULT 1.0);

-- child_account_binding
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

-- child_vaccination
CREATE TABLE child_vaccination (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id     INTEGER NOT NULL,          -- 冗余列：家庭统计与删家庭遍历不反查 child
  child_id      INTEGER NOT NULL,
  source        TEXT    NOT NULL,          -- 'auto' | 'manual' | 'custom'
  group_key     TEXT    NOT NULL,          -- 一次添加 = 一组；顺序 / 平移 / 整组删除只认它
  group_title   TEXT,                      -- 展示用：'五联疫苗 第1–4剂' / '自定义 第2/3剂'
  vaccine_id    INTEGER,                   -- 自定义项为 NULL
  scheme_id     INTEGER,                   -- 自定义项为 NULL
  custom_name   TEXT,                      -- 自定义名称，≤20 字；source='custom' 时必填
  dose_no       INTEGER NOT NULL,
  dose_total    INTEGER,                   -- 仅自定义项；目录项从方案剂次数派生
  status        TEXT    NOT NULL DEFAULT 'pending',  -- pending | done | skipped
  planned_on    TEXT,                      -- 绝对计划日：自定义项，以及「推荐日已过、改取今天」的手动添加项
  offset_days   INTEGER NOT NULL DEFAULT 0,-- 相对「生日 + 月龄」的偏移量，仅目录项（改生日自动跟随）
  vaccinated_on TEXT,
  place         TEXT,
  note          TEXT,
  skip_reason   TEXT,
  recorded_by   INTEGER,                   -- 记录人 user_id（不是 member_id）
  created_by    INTEGER NOT NULL,
  created_at    INTEGER NOT NULL,
  updated_at    INTEGER,
  deleted_seq   INTEGER NOT NULL DEFAULT 0,
  deleted_at    INTEGER,
  deleted_by    INTEGER
);

-- diary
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
, title_audit_status TEXT NOT NULL DEFAULT 'pass', title_audit_reason TEXT, text_audit_status  TEXT NOT NULL DEFAULT 'pass', text_audit_reason  TEXT, manual_audit_status TEXT NOT NULL DEFAULT 'none', manual_audit_by     INTEGER, manual_audit_at     INTEGER, manual_audit_reason TEXT, location_name    TEXT, location_address TEXT, location_lat     REAL, location_lng     REAL);

-- diary_child
CREATE TABLE diary_child (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id    INTEGER NOT NULL,
  family_id   INTEGER NOT NULL,
  child_id    INTEGER NOT NULL,
  is_primary  INTEGER NOT NULL DEFAULT 0,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0
);

-- diary_comment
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
, audit_reason TEXT);

-- diary_image
CREATE TABLE diary_image (
  id      INTEGER PRIMARY KEY AUTOINCREMENT,
  diary_id INTEGER NOT NULL,
  file_id  INTEGER NOT NULL,
  sort_no  INTEGER NOT NULL,          -- 0..8
  width    INTEGER NOT NULL DEFAULT 0,
  height   INTEGER NOT NULL DEFAULT 0
);

-- diary_like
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

-- disease
CREATE TABLE disease (
  id              INTEGER PRIMARY KEY AUTOINCREMENT,
  code            TEXT    NOT NULL,       -- 稳定 slug：'hepb-hbv' / 'polio'
  name            TEXT    NOT NULL,
  summary         TEXT,                   -- 一句话说明（列表/头部）
  intro_text      TEXT,                   -- 是什么、怎么传播、有什么危害
  prevention_text TEXT,                   -- 如何预防（含疫苗与日常防护）
  source_note     TEXT    NOT NULL,       -- 内容依据；空值不允许上线
  sort_no         INTEGER NOT NULL DEFAULT 0,
  status          TEXT    NOT NULL DEFAULT 'active',  -- active | hidden
  created_at      INTEGER NOT NULL,
  updated_at      INTEGER
);

-- family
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
, name_changed_at INTEGER);

-- family_invite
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
, remark TEXT);

-- family_member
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
, remark TEXT);

-- family_member_child_relation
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

-- family_permission_switch
CREATE TABLE family_permission_switch (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id    INTEGER NOT NULL,
  perm_code    TEXT    NOT NULL,        -- 仅 5 个可开关项
  allow_parent INTEGER NOT NULL DEFAULT 1,
  allow_kid    INTEGER NOT NULL DEFAULT 1,
  updated_by   INTEGER,
  updated_at   INTEGER NOT NULL
);

-- family_role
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

-- family_role_permission
CREATE TABLE family_role_permission (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id  INTEGER NOT NULL,
  role_code  TEXT    NOT NULL,
  perm_code  TEXT    NOT NULL,
  allow      INTEGER NOT NULL,
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);

-- family_role_template
CREATE TABLE family_role_template (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code  TEXT    NOT NULL,          -- parent | relative | kid
  role_name  TEXT    NOT NULL,          -- 家长 / 亲友 / 小孩
  is_builtin INTEGER NOT NULL DEFAULT 1,
  sort_order INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  updated_by INTEGER
);

-- family_role_template_permission
CREATE TABLE family_role_template_permission (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code  TEXT    NOT NULL,
  perm_code  TEXT    NOT NULL,
  allow      INTEGER NOT NULL,
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);

-- file_asset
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
, audit_status TEXT NOT NULL DEFAULT 'pass', audit_reason TEXT, preview_path TEXT, preview_url  TEXT, thumb_path   TEXT, thumb_url    TEXT, variant_attempts INTEGER NOT NULL DEFAULT 0, variant_error TEXT);

-- growth_record
CREATE TABLE growth_record (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  family_id   INTEGER NOT NULL,           -- 冗余列：家庭级统计与删家庭不用反查 child
  child_id    INTEGER NOT NULL,
  measured_on TEXT    NOT NULL,           -- 'YYYY-MM-DD'（测量日，纯日期语义）
  height_mm   INTEGER,                    -- 身高/身长，毫米（66.5cm → 665）；NULL = 这次没量
  weight_g    INTEGER,                    -- 体重，克（7.42kg → 7420）
  head_mm     INTEGER,                    -- 头围，毫米（42.0cm → 420）
  recorded_by INTEGER NOT NULL,           -- 记录人 user_id（不是 member_id：昵称在 sys_user 上）
  created_at  INTEGER NOT NULL,
  updated_at  INTEGER,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER,
  deleted_by  INTEGER
);

-- idempotency_key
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

-- login_session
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

-- notification_channel_binding
CREATE TABLE notification_channel_binding (
  id               INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id          INTEGER NOT NULL,
  channel          TEXT    NOT NULL,
  external_ref     TEXT    NOT NULL,       -- 微信 openid / App push token；真值只在运行时 DB
  granted_env      TEXT,
  granted_platform TEXT,
  last_platform    TEXT    NOT NULL,
  last_active_env  TEXT    NOT NULL,
  last_version     TEXT,                   -- 只做排障/灰度，不参与路由
  last_active_at   INTEGER NOT NULL,
  updated_at       INTEGER NOT NULL,
  deleted_seq      INTEGER NOT NULL DEFAULT 0
);

-- notification_delivery
CREATE TABLE notification_delivery (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id       INTEGER NOT NULL,
  family_id     INTEGER,
  biz_id        INTEGER,
  scene_key     TEXT    NOT NULL,
  channel       TEXT    NOT NULL,
  dedupe_key    TEXT    NOT NULL,
  platform      TEXT    NOT NULL,
  env           TEXT    NOT NULL,
  client_version TEXT,
  result_code   TEXT    NOT NULL,          -- SENT/NO_QUOTA/INVALID_RECIPIENT/TRANSIENT/PERMANENT
  raw_code      TEXT,                      -- 适配器原始错误码，仅排障
  created_at    INTEGER NOT NULL
);

-- notification_preference
CREATE TABLE notification_preference (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id       INTEGER NOT NULL,
  scene_key     TEXT    NOT NULL,          -- diary_published | interaction_digest
  channel       TEXT    NOT NULL,          -- miniapp_subscribe | app_push
  enabled       INTEGER NOT NULL DEFAULT 0,
  created_at    INTEGER NOT NULL,
  updated_at    INTEGER NOT NULL,
  deleted_seq   INTEGER NOT NULL DEFAULT 0
);

-- notification_quota
CREATE TABLE notification_quota (
  id             INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id        INTEGER NOT NULL,
  scene_key      TEXT    NOT NULL,
  channel        TEXT    NOT NULL,
  remaining      INTEGER NOT NULL DEFAULT 0,
  granted_total  INTEGER NOT NULL DEFAULT 0,
  consumed_total INTEGER NOT NULL DEFAULT 0,
  updated_at     INTEGER NOT NULL
);

-- registration_invite
CREATE TABLE registration_invite (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  code         TEXT    NOT NULL,               -- 8 位，去混淆字符集（无 0O1IL）
  channel      TEXT    NOT NULL,               -- code|phone|email|admin
  target_value TEXT,                           -- phone/email 时绑定该值；code/admin 时为 NULL
  max_uses     INTEGER NOT NULL DEFAULT 1,
  used_count   INTEGER NOT NULL DEFAULT 0,
  status       TEXT    NOT NULL DEFAULT 'pending',  -- pending|revoked（过期由 expire_at 现算）
  expire_at    INTEGER NOT NULL,
  created_by   INTEGER NOT NULL,
  created_at   INTEGER NOT NULL,
  deleted_seq  INTEGER NOT NULL DEFAULT 0,
  deleted_at   INTEGER
);

-- registration_invite_use
CREATE TABLE registration_invite_use (
  id        INTEGER PRIMARY KEY AUTOINCREMENT,
  invite_id INTEGER NOT NULL,
  user_id   INTEGER NOT NULL,
  used_at   INTEGER NOT NULL
);

-- sms_code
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

-- sms_send_log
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

-- sys_admin_log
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

-- sys_permission
CREATE TABLE sys_permission (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  perm_code    TEXT    NOT NULL,
  perm_name    TEXT    NOT NULL,
  scope        TEXT    NOT NULL,      -- system|family
  perm_group   TEXT    NOT NULL,      -- 界面分组
  is_sensitive INTEGER NOT NULL DEFAULT 0,  -- 仅 scope=system 有意义
  sort_no      INTEGER NOT NULL DEFAULT 0
);

-- sys_role
CREATE TABLE sys_role (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  role_code   TEXT    NOT NULL,        -- ROLE_ADMIN|ROLE_MEMBER|ROLE_NORMAL
  role_name   TEXT    NOT NULL,
  is_system   INTEGER NOT NULL DEFAULT 0,  -- 1 = 禁删、禁改权限集，只可改名
  remark      TEXT,
  created_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
, is_super INTEGER NOT NULL DEFAULT 0);

-- sys_role_permission
CREATE TABLE sys_role_permission (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  role_id     INTEGER NOT NULL,
  perm_id     INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);

-- sys_user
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
, disabled_at INTEGER, token_version INTEGER NOT NULL DEFAULT 0);

-- sys_user_capability
CREATE TABLE sys_user_capability (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id    INTEGER NOT NULL,
  cap_code   TEXT    NOT NULL,        -- 目前仅 max_family_count
  cap_value  INTEGER NOT NULL,        -- -1 = 不限
  updated_by INTEGER,
  updated_at INTEGER NOT NULL
);

-- sys_user_identity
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

-- sys_user_role
CREATE TABLE sys_user_role (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id     INTEGER NOT NULL,
  role_id     INTEGER NOT NULL,
  granted_by  INTEGER,
  granted_at  INTEGER NOT NULL,
  deleted_seq INTEGER NOT NULL DEFAULT 0,
  deleted_at  INTEGER
);

-- system_config
CREATE TABLE system_config (
  config_key   TEXT PRIMARY KEY,
  config_value TEXT NOT NULL,
  value_type   TEXT NOT NULL DEFAULT 'string',  -- string|int|bool
  remark       TEXT,
  updated_by   INTEGER,
  updated_at   INTEGER NOT NULL
);

-- vaccine
CREATE TABLE vaccine (
  id               INTEGER PRIMARY KEY AUTOINCREMENT,
  code             TEXT    NOT NULL,       -- 稳定 slug：'hepb' / 'flu'
  name             TEXT    NOT NULL,
  category         TEXT    NOT NULL,       -- 'nepi' 免疫规划 | 'optional' 非免疫规划
  auto_add         INTEGER NOT NULL DEFAULT 0,   -- 1 = 建档时自动写入宝宝计划
  prevent_diseases TEXT,
  target_group     TEXT,
  route_text       TEXT,
  price_text       TEXT,                   -- 费用文案，不存数值（各省价不同）
  intro_text       TEXT,
  contra_text      TEXT,
  source_note      TEXT    NOT NULL,       -- 文案依据：文件 + 版本 + 条款；空值不允许上线
  sort_no          INTEGER NOT NULL DEFAULT 0,
  status           TEXT    NOT NULL DEFAULT 'active',  -- active | hidden
  created_at       INTEGER NOT NULL,
  updated_at       INTEGER
, contraindication_text TEXT, caution_text TEXT, adverse_reaction_text TEXT, catchup_text TEXT);

-- vaccine_disease
CREATE TABLE vaccine_disease (
  vaccine_id INTEGER NOT NULL,
  disease_id INTEGER NOT NULL,
  sort_no    INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (vaccine_id, disease_id)
);

-- vaccine_dose
CREATE TABLE vaccine_dose (
  id                INTEGER PRIMARY KEY AUTOINCREMENT,
  scheme_id         INTEGER NOT NULL,
  dose_no           INTEGER NOT NULL,
  age_month         INTEGER NOT NULL,      -- 推荐月龄，0 = 出生时。
                                           -- 只用于算计划日与阶段分组，不是「必须到月龄才能打」
  is_free           INTEGER NOT NULL DEFAULT 0,
  min_interval_days INTEGER,               -- 建议最短间隔；本期只展示不校验
  note              TEXT
);

-- vaccine_scheme
CREATE TABLE vaccine_scheme (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  vaccine_id  INTEGER NOT NULL,
  code        TEXT    NOT NULL,            -- 同一品种内稳定：'std' / 'a' / 'b'
  name        TEXT    NOT NULL,
  desc_text   TEXT,
  start_month INTEGER NOT NULL,
  auto_add    INTEGER NOT NULL DEFAULT 0,  -- 与品种的 auto_add 同时为 1 才自动写入
  is_default  INTEGER NOT NULL DEFAULT 0,  -- 详情页默认选中，与 auto_add 无关
  sort_no     INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX ix_admin_log_created ON sys_admin_log(created_at DESC);
CREATE INDEX ix_admin_log_target  ON sys_admin_log(target_type, target_id);
CREATE INDEX ix_child_family ON child(family_id, deleted_seq, birth_order);
CREATE INDEX ix_child_pending_purge ON child(purge_at)
    WHERE deleted_seq = 0 AND pending_delete_at IS NOT NULL;
CREATE INDEX ix_child_sort ON child(family_id, deleted_seq, sort_order);
CREATE INDEX ix_comment_diary ON diary_comment(diary_id, deleted_seq, created_at);
CREATE INDEX ix_comment_quote ON diary_comment(quote_comment_id)
  WHERE quote_comment_id IS NOT NULL;
CREATE INDEX ix_diary_auditing ON diary(created_at)
  WHERE audit_status = 'auditing' AND deleted_seq = 0;
CREATE INDEX ix_diary_author  ON diary(author_user_id, post_time DESC);
CREATE INDEX ix_diary_child_child
  ON diary_child(child_id, deleted_seq, diary_id);
CREATE INDEX ix_diary_deleted ON diary(family_id, deleted_at DESC)
  WHERE deleted_seq <> 0;
CREATE INDEX ix_diary_family ON diary(family_id, post_time DESC, id DESC)
  WHERE deleted_seq = 0;
CREATE INDEX ix_diary_moderation
  ON diary(audit_status, post_time DESC, id DESC)
  WHERE deleted_seq = 0 AND manual_audit_status = 'none';
CREATE INDEX ix_diary_pending_audit ON diary(audit_status)
    WHERE audit_status = 'auditing' AND deleted_seq = 0;
CREATE INDEX ix_diary_timeline ON diary(child_id, post_time DESC, id DESC)
  WHERE deleted_seq = 0;
CREATE INDEX ix_disease_sort ON disease(status, sort_no);
CREATE INDEX ix_family_frozen ON family(purge_available_at)
  WHERE status = 'frozen' AND deleted_seq = 0;
CREATE INDEX ix_family_owner  ON family(owner_member_id);
CREATE INDEX ix_file_biz    ON file_asset(biz_type, biz_id);
CREATE INDEX ix_file_family ON file_asset(family_id, status);
CREATE INDEX ix_file_orphan ON file_asset(created_at)
  WHERE biz_id IS NULL AND status = 'normal';
CREATE INDEX ix_file_purge  ON file_asset(status, purge_at);
CREATE INDEX ix_file_upload ON file_asset(uploader_id, created_at DESC);
CREATE INDEX ix_file_variant_pending ON file_asset(id)
    WHERE status = 'normal' AND thumb_path IS NULL;
CREATE INDEX ix_growth_family ON growth_record(family_id, deleted_seq);
CREATE INDEX ix_growth_timeline
  ON growth_record(child_id, measured_on DESC, deleted_seq);
CREATE INDEX ix_idem_expire ON idempotency_key(expire_at);
CREATE INDEX ix_identity_user   ON sys_user_identity(user_id, provider, deleted_seq);
CREATE INDEX ix_image_file ON diary_image(file_id);
CREATE INDEX ix_invite_expire ON family_invite(expire_at) WHERE status = 'pending';
CREATE INDEX ix_invite_user  ON family_invite(invitee_user_id, status);
CREATE INDEX ix_invite_value ON family_invite(invitee_type, invitee_value, status);
CREATE INDEX ix_like_list ON diary_like(diary_id, deleted_seq, created_at);
CREATE INDEX ix_login_expire ON login_session(expire_at);
CREATE INDEX ix_member_fam  ON family_member(family_id, status, deleted_seq);
CREATE INDEX ix_member_role ON family_member(family_id, role)
  WHERE status = 'active' AND deleted_seq = 0;
CREATE INDEX ix_member_user ON family_member(user_id, status, deleted_seq);
CREATE INDEX ix_notification_delivery_user ON notification_delivery(user_id, created_at);
CREATE INDEX ix_perm_scope ON sys_permission(scope, perm_group, sort_no);
CREATE INDEX ix_reg_invite_status ON registration_invite(status, expire_at)
                                         WHERE deleted_seq = 0;
CREATE INDEX ix_reg_invite_target ON registration_invite(channel, target_value)
                                         WHERE target_value IS NOT NULL;
CREATE INDEX ix_relation_child ON family_member_child_relation(child_id, deleted_seq);
CREATE INDEX ix_sms_code_expire  ON sms_code(expire_at);
CREATE INDEX ix_sms_code_lookup  ON sms_code(phone, scene, created_at DESC);
CREATE INDEX ix_sms_log_created ON sms_send_log(created_at);
CREATE INDEX ix_sms_log_ip      ON sms_send_log(request_ip, created_at DESC);
CREATE INDEX ix_sms_log_phone   ON sms_send_log(phone, created_at DESC);
CREATE INDEX ix_user_avatar    ON sys_user(avatar_file_id)
                                      WHERE avatar_file_id IS NOT NULL;
CREATE INDEX ix_user_disabled ON sys_user(disabled_at)
                            WHERE disabled_at IS NOT NULL AND deleted_seq = 0;
CREATE INDEX ix_user_role  ON sys_user_role(role_id, deleted_seq);
CREATE INDEX ix_user_status    ON sys_user(status, registered_at DESC)
                                      WHERE deleted_seq = 0;
CREATE INDEX ix_vacc_family ON child_vaccination(family_id, deleted_seq);
CREATE INDEX ix_vacc_group ON child_vaccination(child_id, group_key, dose_no, deleted_seq);
CREATE INDEX ix_vacc_timeline ON child_vaccination(child_id, deleted_seq);
CREATE INDEX ix_vacc_vaccine ON child_vaccination(child_id, vaccine_id, deleted_seq);
CREATE INDEX ix_vaccine_category ON vaccine(category, status, sort_no);
CREATE INDEX ix_vaccine_disease_disease ON vaccine_disease(disease_id);
CREATE UNIQUE INDEX ux_binding_child ON child_account_binding(child_id, deleted_seq);
CREATE UNIQUE INDEX ux_binding_user  ON child_account_binding(family_id, user_id, deleted_seq);
CREATE UNIQUE INDEX ux_diary_child_diary_child
  ON diary_child(diary_id, child_id, deleted_seq);
CREATE UNIQUE INDEX ux_disease_code ON disease(code);
CREATE UNIQUE INDEX ux_family_role ON family_role(family_id, role_code);
CREATE UNIQUE INDEX ux_family_role_perm
  ON family_role_permission(family_id, role_code, perm_code);
CREATE UNIQUE INDEX ux_family_role_tpl ON family_role_template(role_code);
CREATE UNIQUE INDEX ux_family_role_tpl_perm
  ON family_role_template_permission(role_code, perm_code);
CREATE UNIQUE INDEX ux_family_switch ON family_permission_switch(family_id, perm_code);
CREATE UNIQUE INDEX ux_growth_child_day
  ON growth_record(child_id, measured_on, deleted_seq);
CREATE UNIQUE INDEX ux_idem        ON idempotency_key(user_id, idem_key);
CREATE UNIQUE INDEX ux_identity        ON sys_user_identity(provider, identifier, deleted_seq);
CREATE UNIQUE INDEX ux_identity_phone  ON sys_user_identity(user_id)
  WHERE provider = 'phone' AND allow_login = 1 AND deleted_seq = 0;
CREATE UNIQUE INDEX ux_image_file ON diary_image(file_id);
CREATE UNIQUE INDEX ux_image_sort ON diary_image(diary_id, sort_no);
CREATE UNIQUE INDEX ux_invite_pending
  ON family_invite(family_id, invitee_type, invitee_value)
  WHERE status = 'pending' AND deleted_seq = 0;
CREATE UNIQUE INDEX ux_like     ON diary_like(diary_id, user_id, deleted_seq);
CREATE UNIQUE INDEX ux_login_ticket ON login_session(ticket);
CREATE UNIQUE INDEX ux_member      ON family_member(family_id, user_id, deleted_seq);
CREATE UNIQUE INDEX ux_notification_binding
  ON notification_channel_binding(user_id, channel, deleted_seq);
CREATE UNIQUE INDEX ux_notification_delivery ON notification_delivery(dedupe_key);
CREATE UNIQUE INDEX ux_notification_pref
  ON notification_preference(user_id, scene_key, channel, deleted_seq);
CREATE UNIQUE INDEX ux_notification_quota
  ON notification_quota(user_id, scene_key, channel);
CREATE UNIQUE INDEX ux_perm_code ON sys_permission(perm_code);
CREATE UNIQUE INDEX ux_reg_invite_code   ON registration_invite(code, deleted_seq);
CREATE UNIQUE INDEX ux_reg_invite_use ON registration_invite_use(invite_id, user_id);
CREATE UNIQUE INDEX ux_relation      ON family_member_child_relation(member_id, child_id, deleted_seq);
CREATE UNIQUE INDEX ux_role_code ON sys_role(role_code, deleted_seq);
CREATE UNIQUE INDEX ux_role_perm ON sys_role_permission(role_id, perm_id, deleted_seq);
CREATE UNIQUE INDEX ux_user_cap ON sys_user_capability(user_id, cap_code);
CREATE UNIQUE INDEX ux_user_role  ON sys_user_role(user_id, role_id, deleted_seq);
CREATE UNIQUE INDEX ux_user_username  ON sys_user(username, deleted_seq);
CREATE UNIQUE INDEX ux_vaccine_code ON vaccine(code);
CREATE UNIQUE INDEX ux_vaccine_dose ON vaccine_dose(scheme_id, dose_no);
CREATE UNIQUE INDEX ux_vaccine_scheme ON vaccine_scheme(vaccine_id, code);
CREATE UNIQUE INDEX ux_vaccine_scheme_auto
  ON vaccine_scheme(vaccine_id) WHERE auto_add = 1;
```
