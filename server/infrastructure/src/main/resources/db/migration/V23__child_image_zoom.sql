-- ---------------------------------------------------------------------------
-- V23 宝宝头像 / 背景的显示缩放
--
-- V22 只存了"焦点在哪"（0..1），等于永远按 cover 铺满那一档取景。但主体很小
-- 的照片（合影、远景）需要再放大一档才看得清脸，而"再放大"会改变实际取景范围：
-- 只存焦点的话，选择界面里看到的范围与首页实际显示的范围对不上。
--
-- 所以把缩放在这里也存下来：倍率相对 cover 铺满 = 1.0，展示端用
-- transform: scale(z) + transform-origin: X% Y% 围绕焦点放大，焦点处内容保持不动。
-- 1.0 就是旧行为（纯 cover），存量数据不迁移也照旧显示。
--
-- 为什么不做成"裁剪后的新图"：仍然是只存参数、原图不裁。用户可以反复改焦点
-- 和倍率，不重新上传、不产生新文件，手机上传与家庭相册挑图两条路径一致。
--
-- 应用层把倍率夹在 [1.0, 4.0]：小于 1 会露底（cover 之外的空白），大于 4 像素糊得没法看。
-- ---------------------------------------------------------------------------

ALTER TABLE child ADD COLUMN avatar_zoom     REAL NOT NULL DEFAULT 1.0;
ALTER TABLE child ADD COLUMN background_zoom REAL NOT NULL DEFAULT 1.0;

-- 自检：两列都在且默认值是 1.0（新行默认按 cover 铺满，与迁移前一致）
CREATE TEMP TABLE IF NOT EXISTS _assert_zoom (v INTEGER NOT NULL CHECK (v = 0));
INSERT INTO _assert_zoom (v)
SELECT ABS(COUNT(*) - 2) FROM pragma_table_info('child')
 WHERE name IN ('avatar_zoom','background_zoom')
   AND dflt_value = '1.0';
DROP TABLE _assert_zoom;
