-- ---------------------------------------------------------------------------
-- V22 宝宝头像 / 背景的显示焦点
--
-- 小程序的 image mode="aspectFill" 固定取图片正中那块，用户没法指定显示哪部分：
-- 主体偏在一侧的合影，裁完正好把人切掉。本迁移给头像和背景各存一对焦点坐标
-- （0..1，左上 0、右下 1），展示端用 background-position: X% Y% + cover 来对齐。
--
-- 关键：只存坐标，不裁图。原图完整保留，焦点可反复改、不重新上传；
-- 手机上传与从家庭相册挑图两条路径因此能统一（后者只存 fileId + 焦点，不产生新文件）。
--
-- 为什么四个字段而不是一个通用的：头像（1:1 展示）与背景（宽幅展示）是两张独立的图，
-- 各自有各自的焦点；Pair 存进同一个 child 行，没有额外的表与关联。
--
-- 默认值 0.5 = 居中，等价于迁移前 aspectFill 的行为：存量数据不改也能照旧显示。
-- 换图时由应用层把对应两个焦点重置为 0.5——新图还没有被选过焦点。
-- ---------------------------------------------------------------------------

ALTER TABLE child ADD COLUMN avatar_focus_x   REAL NOT NULL DEFAULT 0.5;
ALTER TABLE child ADD COLUMN avatar_focus_y   REAL NOT NULL DEFAULT 0.5;
ALTER TABLE child ADD COLUMN background_focus_x REAL NOT NULL DEFAULT 0.5;
ALTER TABLE child ADD COLUMN background_focus_y REAL NOT NULL DEFAULT 0.5;

-- 自检：四列都在且默认值都是 0.5（新行不带焦点时必须是居中）
CREATE TEMP TABLE IF NOT EXISTS _assert_focus (v INTEGER NOT NULL CHECK (v = 0));
INSERT INTO _assert_focus (v)
SELECT ABS(COUNT(*) - 4) FROM pragma_table_info('child')
 WHERE name IN ('avatar_focus_x','avatar_focus_y','background_focus_x','background_focus_y')
   AND dflt_value = '0.5';
DROP TABLE _assert_focus;
