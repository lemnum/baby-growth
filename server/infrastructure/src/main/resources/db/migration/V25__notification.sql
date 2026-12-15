-- ---------------------------------------------------------------------------
-- V25 服务通知（跨端抽象版）
--
-- 四张表全部平台无关：external_ref 可以是微信 openid，也可以是 App push token，
-- 所以不叫 openid；channel 与 platform 分开存——后者是"用户从哪来"的事实，
-- 前者是"走哪条通知通道"的业务决策，一个 platform 可对应多个 channel。
--
-- 微信一次性订阅的规则：授权 1 次发 1 条、累积封顶 50、微信不提供余额查询接口。
-- 因此 remaining/granted_total/consumed_total 必须由我们自己记账（对账 + 排查），
-- 发送用 CAS 占坑，失败回补必须同时删坑位，否则"次数还了但消息永不到"。
-- ---------------------------------------------------------------------------

-- 25.1 通知开关：用户 × 场景 × 渠道（用户意愿，可反复改）
CREATE TABLE IF NOT EXISTS notification_preference (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id       INTEGER NOT NULL,
  scene_key     TEXT    NOT NULL,          -- diary_published | interaction_digest
  channel       TEXT    NOT NULL,          -- miniapp_subscribe | app_push
  enabled       INTEGER NOT NULL DEFAULT 0,
  created_at    INTEGER NOT NULL,
  updated_at    INTEGER NOT NULL,
  deleted_seq   INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_notification_pref
  ON notification_preference(user_id, scene_key, channel, deleted_seq);

-- 25.2 配额台账（credit 型渠道用；App push 无配额，不写此表）
CREATE TABLE IF NOT EXISTS notification_quota (
  id             INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id        INTEGER NOT NULL,
  scene_key      TEXT    NOT NULL,
  channel        TEXT    NOT NULL,
  remaining      INTEGER NOT NULL DEFAULT 0,
  granted_total  INTEGER NOT NULL DEFAULT 0,
  consumed_total INTEGER NOT NULL DEFAULT 0,
  updated_at     INTEGER NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_notification_quota
  ON notification_quota(user_id, scene_key, channel);

-- 25.3 渠道绑定：接收人外部标识 + 最近活跃的 ClientContext（异步发送的路由依据）
CREATE TABLE IF NOT EXISTS notification_channel_binding (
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
CREATE UNIQUE INDEX IF NOT EXISTS ux_notification_binding
  ON notification_channel_binding(user_id, channel, deleted_seq);

-- 25.4 发送日志 + 幂等坑位（dedupe_key 唯一索引同时充当"已发过"的坑）
CREATE TABLE IF NOT EXISTS notification_delivery (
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
CREATE UNIQUE INDEX IF NOT EXISTS ux_notification_delivery ON notification_delivery(dedupe_key);
CREATE INDEX IF NOT EXISTS ix_notification_delivery_user ON notification_delivery(user_id, created_at);

-- 25.5 聚合水位放 system_config，内部键 notification.digest.last_at（毫秒时间戳字符串）。
-- 不预插行：SystemConfigPort.value() 查不到返回 null，用例据此判定"首次运行、回溯 24h"。
