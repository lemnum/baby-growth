-- ---------------------------------------------------------------------------
-- V14 生长记录：身高 / 体重 / 头围，一个宝宝一天一条
--
-- 三件事写在这里，因为它们在别处看不出来：
-- 1. 三个测量值存**整数放大**（毫米 / 克）：REAL 在 SQLite 里是二进制浮点，
--    66.5 存进去再读出来可能是 66.49999999999999，而这一列会被家长拿去和儿保手册对照。
--    放大成整数后"读写一致"是可验证的；取整只发生在接口边界上一次。
-- 2. 「一天一条」由唯一索引兜底，不靠应用层先查后插：两个端同时对同一天提交，
--    先查后插两边都会查到"没有"，然后各插一条——那一刻列表里就是两条同一天的记录，
--    而没有任何接口能修。唯一索引是这条规则唯一的硬保证。
-- 3. 唯一索引把 deleted_seq 放进键里（不用部分索引），与 ux_binding_child 同构：
--    删掉的那条把 deleted_seq 置成 id，于是"删了想重填同一天"不会被死行挡住。
-- ---------------------------------------------------------------------------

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

-- 一个宝宝一天最多一条（未删的那些：deleted_seq = 0）
CREATE UNIQUE INDEX ux_growth_child_day
  ON growth_record(child_id, measured_on, deleted_seq);

-- 列表（倒序）与曲线（正序）都靠它，一个索引覆盖两条读路径
CREATE INDEX ix_growth_timeline
  ON growth_record(child_id, measured_on DESC, deleted_seq);
