-- ---------------------------------------------------------------------------
-- V20 HPV 疫苗：双价 / 四价 / 九价
--
-- 三件事在别处看不出来：
-- 1. **排期统一按"女孩最早能打"的那一档**，不从 13 岁（国家免疫规划免费档）起。
--    9–14 岁各产品都能走 2 剂程序（0、6 月），这是最早、最省事的方案；
--    "男孩能不能打""15 岁以上要 3 剂"都只写进 intro_text，不进字段——
--    同一支疫苗按性别/年龄分叉成两套排期，会让"已接种 x/y"的分母变成两个值。
-- 2. **auto_add = 0**：HPV 不是新生儿建档就该出现的针，9 岁才轮到它。
--    免疫规划身份（13 岁女孩双价免费）写在 price_text / intro_text 里，不靠 category 表达——
--    category 决定的是"建档要不要自动加"，不是"要不要花钱"。
-- 3. is_free 全部 0：免费只覆盖"13 周岁女孩 + 双价"这一种组合，
--    而排期从 9 岁开始，标成免费会让 9 岁那两针挂上"免费"标签。
--
-- 剂量与间隔依据（source_note 里也写了一遍）：
--   中国疾控中心 HPV 免疫程序：9–14 岁可选 2 剂；四价 9–13 岁、九价 9–17 岁可 2 剂；
--   《儿童与青少年 HPV 疫苗接种指南（2025）》：9–14 岁女童 2 剂，0 月与 6–12 月各 1 剂。
--   具体以产品说明书与接种门诊为准。
-- ---------------------------------------------------------------------------

INSERT INTO vaccine (code, name, category, auto_add, prevent_diseases, target_group,
                     route_text, price_text, intro_text, contra_text, source_note,
                     sort_no, status, created_at)
VALUES
  ('hpv2', '双价 HPV 疫苗', 'optional', 0,
   'HPV 16、18 型相关宫颈癌及癌前病变（约 70% 宫颈癌）',
   '9–45 岁女性（9–14 岁可选 2 剂程序）',
   '肌肉注射',
   '以接种门诊公示价格为准；满 13 周岁女孩按国家免疫规划免费接种双价',
   '预防 HPV 16、18 型引起的宫颈癌及癌前病变，约覆盖 70% 的宫颈癌。'
   || '9–14 岁女性按 2 剂程序，第 2 剂与第 1 剂间隔 6 个月；15 岁以上通常需 3 剂（0、1、6 月）。'
   || '2025 年 11 月 10 日起双价 HPV 疫苗纳入国家免疫规划：2011 年 11 月 10 日以后出生、'
   || '满 13 周岁的女孩可免费接种 2 剂。男孩不推荐双价，四价 / 九价另有男性适应症。'
   || '具体程序与注意事项以疫苗说明书和接种门诊安排为准。',
   '对疫苗成分或既往接种同类疫苗后出现严重过敏者禁用；发热或急性疾病期应推迟接种；'
   || '妊娠期避免接种，哺乳期慎用。能否接种以医生判断和说明书为准。',
   '中国疾控中心 HPV 免疫程序（2025-11 起纳入国家免疫规划）+《儿童与青少年 HPV 疫苗接种指南（2025）》；剂次与间隔以产品说明书为准',
   250, 'active', CAST(strftime('%s','now') AS INTEGER) * 1000),

  ('hpv4', '四价 HPV 疫苗', 'optional', 0,
   'HPV 16、18 型相关宫颈癌及癌前病变，HPV 6、11 型生殖器疣',
   '9–45 岁女性；9–26 岁男性（进口产品）',
   '肌肉注射',
   '以接种门诊公示价格为准；男性接种需自费',
   '预防 HPV 16、18 型相关宫颈癌及癌前病变（约 70% 宫颈癌），并预防 HPV 6、11 型引起的生殖器疣。'
   || '9–13 岁女性按 2 剂程序（0、6 月）；14 岁以上通常 3 剂（0、2、6 月）。'
   || '男孩也可接种：进口四价获批 9–26 岁男性，程序为 3 剂，目前需自费。'
   || '具体程序与注意事项以疫苗说明书和接种门诊安排为准。',
   '对疫苗成分或既往接种同类疫苗后出现严重过敏者禁用；发热或急性疾病期应推迟接种；'
   || '妊娠期避免接种，哺乳期慎用。能否接种以医生判断和说明书为准。',
   '中国疾控中心 HPV 免疫程序 +《儿童与青少年 HPV 疫苗接种指南（2025）》；剂次、间隔与男性适应症以产品说明书为准',
   260, 'active', CAST(strftime('%s','now') AS INTEGER) * 1000),

  ('hpv9', '九价 HPV 疫苗', 'optional', 0,
   'HPV 16/18/31/33/45/52/58 型相关宫颈癌及癌前病变，HPV 6、11 型生殖器疣',
   '9–45 岁女性；16–26 岁男性（进口产品）',
   '肌肉注射',
   '以接种门诊公示价格为准；男性接种需自费',
   '预防 HPV 16、18、31、33、45、52、58 型相关宫颈癌及癌前病变（约 90% 宫颈癌），'
   || '并预防 HPV 6、11 型引起的生殖器疣。'
   || '9–14 岁女性按 2 剂程序（0、6 月）；15 岁以上通常 3 剂（0、2、6 月）。'
   || '男孩也可接种：进口九价获批 16–26 岁男性，程序为 3 剂，目前需自费。'
   || '具体程序与注意事项以疫苗说明书和接种门诊安排为准。',
   '对疫苗成分或既往接种同类疫苗后出现严重过敏者禁用；发热或急性疾病期应推迟接种；'
   || '妊娠期避免接种，哺乳期慎用。能否接种以医生判断和说明书为准。',
   '中国疾控中心 HPV 免疫程序 +《儿童与青少年 HPV 疫苗接种指南（2025）》；剂次、间隔与男性适应症以产品说明书为准',
   270, 'active', CAST(strftime('%s','now') AS INTEGER) * 1000);

-- --------------------------------------------------------------- 方案与剂次

-- 三个品种各一个标准方案，9 岁（108 月龄）起，不自动写入宝宝计划
INSERT INTO vaccine_scheme (vaccine_id, code, name, desc_text, start_month, auto_add, is_default, sort_no)
SELECT v.id, 'std', '9–14 岁 2 剂程序', '第 1 剂 9 岁，第 2 剂间隔 6 个月；15 岁以上通常需 3 剂，见简介',
       108, 0, 1, 1
FROM vaccine v
WHERE v.code IN ('hpv2', 'hpv4', 'hpv9');

-- 每品种 2 剂：108 月龄（9 岁）+ 114 月龄（9 岁半）。第 2 剂最短间隔按 5 个月给，
-- 说明书写 6 个月、指南允许 6–12 个月，5 个月是"不早于此"的下限，不是推荐日
INSERT INTO vaccine_dose (scheme_id, dose_no, age_month, is_free, min_interval_days, note)
SELECT sch.id, d.column1, d.column2, 0, d.column3, d.column4
FROM (VALUES
  (1, 108, NULL, '9 岁起；15 岁以上 3 剂程序见简介'),
  (2, 114, 150, '与第 1 剂间隔 6 个月')
) AS d
JOIN vaccine v ON v.code IN ('hpv2', 'hpv4', 'hpv9')
JOIN vaccine_scheme sch ON sch.vaccine_id = v.id AND sch.code = 'std';

-- --------------------------------------------------------------- 迁移自检
-- 与 V16 同一套写法：CHECK 失败 → 整个迁移回滚，不留半个品种

CREATE TEMP TABLE IF NOT EXISTS _assert_zero_hpv (v INTEGER NOT NULL CHECK (v = 0));

INSERT INTO _assert_zero_hpv (v) SELECT ABS(COUNT(*) - 3) FROM vaccine WHERE code LIKE 'hpv%';
-- 不自动加入建档计划：HPV 出现在新生儿的接种表里就是错的
INSERT INTO _assert_zero_hpv (v) SELECT COUNT(*) FROM vaccine WHERE code LIKE 'hpv%' AND auto_add <> 0;
-- 每个品种恰好一个方案、恰好 2 剂（2 剂是"9–14 岁最早程序"，多一剂就是把 3 剂程序写回库里）
INSERT INTO _assert_zero_hpv (v)
SELECT COUNT(*) FROM vaccine v
 WHERE v.code LIKE 'hpv%'
   AND (SELECT COUNT(*) FROM vaccine_scheme s WHERE s.vaccine_id = v.id) <> 1;
INSERT INTO _assert_zero_hpv (v)
SELECT COUNT(*) FROM vaccine v
 JOIN vaccine_scheme s ON s.vaccine_id = v.id
 WHERE v.code LIKE 'hpv%'
   AND (SELECT COUNT(*) FROM vaccine_dose d WHERE d.scheme_id = s.id) <> 2;

DROP TABLE _assert_zero_hpv;
