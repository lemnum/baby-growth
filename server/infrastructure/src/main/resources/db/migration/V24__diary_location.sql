-- ---------------------------------------------------------------------------
-- V24 日记地点（定位）
--
-- 日记发布 / 编辑支持给一条记录标一个发生地点。地点来自微信原生选点
-- （wx.chooseLocation）：用户选中的 POI 名称、详细地址与经纬度一起存下来。
--
-- 为什么存四列而不是一个 JSON 字符串：
--   - 名称与地址要直接展示，经纬度要交给 wx.openLocation 打开地图，拆开就不用每次解析；
--   - 四列都可空，存量日记没有地点也能照旧显示（等价于"未标记地点"）；
--   - 不存"是否定位成功"之类的状态位：四列同时为 NULL 就是没标地点。
--
-- 坐标用 REAL，允许 NULL（SQLite 的 REAL 可存 NULL）；应用层在写入前校验范围
-- （纬度 [-90, 90]、经度 [-180, 180]）并保证经纬度成对出现——半对坐标打开地图会直接失败。
-- ---------------------------------------------------------------------------

ALTER TABLE diary ADD COLUMN location_name    TEXT;
ALTER TABLE diary ADD COLUMN location_address TEXT;
ALTER TABLE diary ADD COLUMN location_lat     REAL;
ALTER TABLE diary ADD COLUMN location_lng     REAL;

-- 自检：四列都在（存量行默认 NULL，不需要迁移数据）
CREATE TEMP TABLE IF NOT EXISTS _assert_diary_location (v INTEGER NOT NULL CHECK (v = 0));
INSERT INTO _assert_diary_location (v)
SELECT ABS(COUNT(*) - 4) FROM pragma_table_info('diary')
 WHERE name IN ('location_name','location_address','location_lat','location_lng')
   AND "notnull" = 0;
DROP TABLE _assert_diary_location;
