-- ---------------------------------------------------------------------------
-- V16 疫苗接种：3 张平台只读目录 + 1 张宝宝接种表
--
-- 设计依据：ai_agents/docs/09-疫苗接种模块设计.md（v4）
--
-- 五件在别处看不出来的事：
-- 1. 目录做成「品种 → 方案 → 剂次」三层，不在一张表里塞剂次数组。
--    五联有两种起始方案（2 月龄起 / 3 月龄起），剂次月龄不同；详情页要按方案列剂次、
--    添加时要用 startDoseNo 只取后半段。剂次写成 JSON 这两件事都做不了。
-- 2. 建档自动添加由 vaccine.auto_add + vaccine_scheme.auto_add 决定，不看 category。
--    将来某个品种从自费变免费，改一行数据即可，不用发改版。
--    免疫规划 9 品种全部 auto_add=1（建档写 22 行）；非免疫规划全部 0。
-- 3. child_vaccination 的 vaccine_id / scheme_id 允许 NULL：自定义疫苗不挂目录，
--    靠 custom_name + dose_no 自描述。**不拿 0 当哨兵**，0 会被误当成真实 id。
-- 4. ★ 宝宝接种表【不建唯一索引】。重复添加是真实需求（换牌子继续打、两地各记一份、
--    流感明年再打），唯一性交给「添加前查一次 + 弹窗确认」，不由 DB 硬拦。
--    于是「同一组」必须显式标识：一次添加写入的所有剂次共用一个 group_key，
--    顺序约束 / 日期平移 / 整组删除都只认它——不准再拿 scheme_id 反推同组。
-- 5. 没有 plan_year，也没有 is_repeatable。「流感每年打一次」= 重复添加一次（第 4 条那条路）；
--    「首次 2 剂」是年龄相关的临床规则，只写进 intro_text 文案，不进字段、不进代码。
--    谁要往这两张表加「年度 / 重复 / 首次」字段，先读设计稿 D8。
--
-- 顺序约束（同组必须从前往后）不写进 DDL：它跨行，SQLite 的 CHECK 看不了别的行。
-- 约束落在用例层，且只在「标记已接种 / 撤销接种」两个入口，别的路径改不了 status。
-- ---------------------------------------------------------------------------

-- --------------------------------------------------------------- 目录：品种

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
);
CREATE UNIQUE INDEX ux_vaccine_code ON vaccine(code);
CREATE INDEX ix_vaccine_category ON vaccine(category, status, sort_no);

-- --------------------------------------------------------------- 目录：方案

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
CREATE UNIQUE INDEX ux_vaccine_scheme ON vaccine_scheme(vaccine_id, code);
-- 同一品种最多一个自动写入方案。部分唯一索引是「最多一个」唯一的硬保证，
-- 应用层「先查后插」在两个并发建档时会同时查到"没有"。
CREATE UNIQUE INDEX ux_vaccine_scheme_auto
  ON vaccine_scheme(vaccine_id) WHERE auto_add = 1;

-- --------------------------------------------------------------- 目录：剂次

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
CREATE UNIQUE INDEX ux_vaccine_dose ON vaccine_dose(scheme_id, dose_no);

-- --------------------------------------------------------------- 宝宝接种表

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

-- ★ 本表没有任何唯一索引。
--   ⚠ 不要在任何后续迁移里加「(child_id, scheme_id, dose_no) 唯一」——那会让
--   「换牌子继续打」「两地各记一份」「流感明年再打」重新变成不可用，
--   而用户看到的只是「这个疫苗已经添加过了」。
--   计划日的二选一优先级（planned_on 非空则用它，否则 baseDate + offset_days）也在这里定：
--   同组平移时按 planned_on 是否为空二选一更新，不按 source 分支。

-- 时间轴取全量；排序键是派生值（阶段 / 月龄），进不了索引。一个宝宝一生 20–80 行。
CREATE INDEX ix_vacc_timeline ON child_vaccination(child_id, deleted_seq);
-- 顺序校验、日期平移、整组删除都按 (child, group_key) 找同组
CREATE INDEX ix_vacc_group ON child_vaccination(child_id, group_key, dose_no, deleted_seq);
-- 疫苗库按品种统计「已添加 n 组」、详情页判「已在接种表中」
CREATE INDEX ix_vacc_vaccine ON child_vaccination(child_id, vaccine_id, deleted_seq);

-- ===========================================================================
-- 目录种子
--
-- ⚠ 剂次与月龄都是「建议录入值」。source_note 以 'TODO 待核对：' 开头的行
--   必须由人对着官方文件 / 说明书核过再改掉前缀。上线前必跑：
--     SELECT code, name, source_note FROM vaccine WHERE source_note LIKE 'TODO%';
--   price_text 一律写「以接种门诊公示价格为准」，不存具体金额（各省不同，写死必错）。
--   intro_text / contra_text 由下方两条 UPDATE 从已有列拼出，不引入新的医学结论。
-- ===========================================================================

INSERT INTO vaccine (code, name, category, auto_add, prevent_diseases, target_group,
                     route_text, price_text, source_note, sort_no, status, created_at)
SELECT v.column1, v.column2, v.column3, v.column4, v.column5, v.column6,
       v.column7, v.column8, v.column9, v.column10, 'active',
       CAST(strftime('%s','now') AS INTEGER) * 1000
FROM (VALUES
  -- ---------------------------------------------- 免疫规划（auto_add = 1）
  ('hepb','乙肝疫苗','nepi',1,'乙型病毒性肝炎','新生儿及乙肝易感人群','肌肉注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》乙肝疫苗',10),
  ('bcg','卡介苗','nepi',1,'结核病（儿童粟粒性结核、结核性脑膜炎）','新生儿','皮内注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》卡介苗',20),
  ('polio','脊髓灰质炎疫苗','nepi',1,'脊髓灰质炎','婴幼儿','口服 / 注射','免费',
   'TODO 待核对：《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》脊灰，IPV/bOPV 剂型分配需核原文',30),
  ('dtap','百白破疫苗','nepi',1,'百日咳、白喉、破伤风','婴幼儿','肌肉注射','免费',
   'TODO 待核对：2025 年起调整为 2/4/6/18 月龄 + 6 周岁共 5 剂（白破并入第 5 剂），以调整后文件原文为准',40),
  ('mmr','麻腮风疫苗','nepi',1,'麻疹、流行性腮腺炎、风疹','婴幼儿','皮下注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》麻腮风',50),
  ('je','乙脑减毒活疫苗','nepi',1,'流行性乙型脑炎','婴幼儿','皮下注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》乙脑减毒活疫苗',60),
  ('mpsv-a','A 群流脑多糖疫苗','nepi',1,'A 群流行性脑脊髓膜炎','婴幼儿','皮下注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》流脑多糖疫苗',70),
  ('mpsv-ac','A 群 C 群流脑多糖疫苗','nepi',1,'A 群、C 群流行性脑脊髓膜炎','3 岁以上儿童','皮下注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》流脑多糖疫苗',80),
  ('hepa','甲肝减毒活疫苗','nepi',1,'甲型病毒性肝炎','18 月龄以上儿童','皮下注射','免费',
   '《国家免疫规划疫苗儿童免疫程序及说明（2021 年版）》甲肝减毒活疫苗',90),
  -- ---------------------------------------------- 非免疫规划（auto_add = 0）
  ('pentavalent','五联疫苗','optional',0,'百日咳、白喉、破伤风、脊髓灰质炎、b 型流感嗜血杆菌感染',
   '2 月龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：吸附无细胞百白破灭活脊髓灰质炎和 b 型流感嗜血杆菌（结合）联合疫苗说明书',100),
  ('tetra','四联疫苗','optional',0,'百日咳、白喉、破伤风、b 型流感嗜血杆菌感染',
   '3 月龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：吸附无细胞百白破 b 型流感嗜血杆菌（结合）联合疫苗说明书',110),
  ('hib','Hib 疫苗','optional',0,'b 型流感嗜血杆菌感染','2 月龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：b 型流感嗜血杆菌结合疫苗说明书',120),
  ('ipv','脊灰灭活疫苗（自费）','optional',0,'脊髓灰质炎','2 月龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：脊髓灰质炎灭活疫苗说明书',130),
  ('pcv13','13 价肺炎球菌结合疫苗','optional',0,'肺炎球菌感染','6 周龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：13 价肺炎球菌多糖结合疫苗说明书',140),
  ('pcv23','23 价肺炎球菌多糖疫苗','optional',0,'肺炎球菌感染','2 岁以上高危人群','皮下 / 肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：23 价肺炎球菌多糖疫苗说明书',150),
  ('var','水痘疫苗','optional',0,'水痘-带状疱疹病毒感染','12 月龄以上儿童','皮下注射','以接种门诊公示价格为准',
   'TODO 待核对：水痘减毒活疫苗说明书',160),
  ('rv5','五价轮状病毒疫苗','optional',0,'轮状病毒胃肠炎','6 周龄–32 周龄婴幼儿','口服','以接种门诊公示价格为准',
   'TODO 待核对：口服五价重配轮状病毒减毒活疫苗说明书（首剂周龄上限必须核）',170),
  ('rv1','单价轮状病毒疫苗','optional',0,'轮状病毒胃肠炎','2 月龄以上婴幼儿','口服','以接种门诊公示价格为准',
   'TODO 待核对：口服轮状病毒活疫苗说明书（剂次与首剂周龄上限必须核）',180),
  ('ev71','EV71 手足口病疫苗','optional',0,'EV71 感染导致的手足口病','6 月龄–5 岁儿童','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：肠道病毒 71 型灭活疫苗说明书',190),
  -- 流感只有 1 个剂次槽位、auto_add=0。「每年一次」= 每年再添加一次；
  -- 「首次且 9 岁以下通常需 2 剂」只写进 intro_text，不进字段、不进代码（设计稿 D8）。
  ('flu','流感疫苗','optional',0,'流行性感冒','6 月龄以上人群','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：流感病毒裂解疫苗说明书（三价 / 四价剂型差异写入 intro_text）',200),
  ('mpsv-ac-conj','ACYW135 四价流脑结合疫苗','optional',0,'A、C、Y、W135 群流行性脑脊髓膜炎',
   '3 月龄以上婴幼儿','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：ACYW135 群脑膜炎球菌多糖结合疫苗说明书（起始月龄与剂次必须核）',210),
  ('mpsv-ac-ps','ACYW135 四价流脑多糖疫苗','optional',0,'A、C、Y、W135 群流行性脑脊髓膜炎',
   '3 岁以上儿童','皮下注射','以接种门诊公示价格为准',
   'TODO 待核对：ACYW135 群脑膜炎球菌多糖疫苗说明书',220),
  ('hepa-iv','甲肝灭活疫苗','optional',0,'甲型病毒性肝炎','18 月龄以上儿童','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：甲型肝炎灭活疫苗说明书',230),
  ('je-iv','乙脑灭活疫苗','optional',0,'流行性乙型脑炎','6 月龄以上儿童','肌肉注射','以接种门诊公示价格为准',
   'TODO 待核对：乙型脑炎灭活疫苗说明书（剂次必须核，与减毒活是两套程序）',240)
) AS v;

-- 简介 / 注意事项由已有列拼出：不新增医学结论，只是把「预防什么、谁打、怎么打」搬到详情页。
-- 真正逐条抄说明书原文是运营的事，这里不做，也不假装做了。
UPDATE vaccine
   SET intro_text = '预防' || COALESCE(prevent_diseases, '相应传染病') || '。'
                 || '接种对象：' || COALESCE(target_group, '以说明书为准') || '；'
                 || '接种途径：' || COALESCE(route_text, '以说明书为准') || '。'
                 || '具体程序与注意事项以疫苗说明书和接种门诊安排为准。',
       contra_text = '有发热、急性疾病、严重过敏史，或既往接种同种疫苗后出现严重反应时，'
                  || '请先告知接种医生；能否接种以医生判断和说明书为准。';

-- 流感的年龄规则只落文案（设计稿 D8：代码不下医学判断）
UPDATE vaccine
   SET intro_text = intro_text || '6 月龄起每年接种；首次接种且 9 岁以下通常需 2 剂，间隔 ≥4 周。'
  WHERE code = 'flu';

-- --------------------------------------------------------------- 方案种子

-- 23 个品种各一个标准方案（pentavalent 单独两套，见下）
INSERT INTO vaccine_scheme (vaccine_id, code, name, desc_text, start_month, auto_add, is_default, sort_no)
SELECT v.id, 'std', '标准程序', NULL, s.column2, v.auto_add, 1, 1
FROM (VALUES
  ('hepb',0),('bcg',0),('polio',2),('dtap',2),('mmr',8),('je',8),
  ('mpsv-a',6),('mpsv-ac',36),('hepa',18),
  ('tetra',3),('hib',2),('ipv',2),('pcv13',2),('pcv23',24),('var',12),
  ('rv5',2),('rv1',2),('ev71',6),('flu',6),
  ('mpsv-ac-conj',3),('mpsv-ac-ps',36),('hepa-iv',18),('je-iv',8)
) AS s
JOIN vaccine v ON v.code = s.column1;

-- 五联两种起始方案：剂次月龄不同，这正是「目录做三层」的理由
INSERT INTO vaccine_scheme (vaccine_id, code, name, desc_text, start_month, auto_add, is_default, sort_no)
SELECT v.id, s.column2, s.column3, s.column4, s.column5, 0, s.column6, s.column7
FROM (VALUES
  ('pentavalent','a','方案一：2 月龄开始','3 剂基础针（2、3、4 月龄）+ 1 剂加强针（18 月龄）',2,1,1),
  ('pentavalent','b','方案二：3 月龄开始','3 剂基础针（3、4、5 月龄）+ 1 剂加强针（18 月龄）',3,0,2)
) AS s
JOIN vaccine v ON v.code = s.column1;

-- --------------------------------------------------------------- 剂次种子

-- (疫苗 code, 方案 code, dose_no, 月龄, 是否免费, 最短间隔天数, 备注)
INSERT INTO vaccine_dose (scheme_id, dose_no, age_month, is_free, min_interval_days, note)
SELECT sch.id, d.column3, d.column4, d.column5, d.column6, d.column7
FROM (VALUES
  -- 免疫规划 22 剂（建档自动写入的就是这 22 行）
  ('hepb','std',1,0,1,NULL,NULL), ('hepb','std',2,1,1,28,NULL), ('hepb','std',3,6,1,180,NULL),
  ('bcg','std',1,0,1,NULL,NULL),
  ('polio','std',1,2,1,NULL,'IPV'), ('polio','std',2,3,1,28,'IPV'),
  ('polio','std',3,4,1,28,'bOPV'), ('polio','std',4,48,1,NULL,'bOPV'),
  ('dtap','std',1,2,1,NULL,NULL), ('dtap','std',2,4,1,28,NULL), ('dtap','std',3,6,1,28,NULL),
  ('dtap','std',4,18,1,180,NULL), ('dtap','std',5,72,1,NULL,'6 周岁；2025 年起白破并入本剂'),
  ('mmr','std',1,8,1,NULL,NULL), ('mmr','std',2,18,1,180,NULL),
  ('je','std',1,8,1,NULL,NULL), ('je','std',2,24,1,365,NULL),
  ('mpsv-a','std',1,6,1,NULL,NULL), ('mpsv-a','std',2,9,1,90,NULL),
  ('mpsv-ac','std',1,36,1,NULL,NULL), ('mpsv-ac','std',2,72,1,365,NULL),
  ('hepa','std',1,18,1,NULL,NULL),
  -- 五联两套方案
  ('pentavalent','a',1,2,0,NULL,NULL), ('pentavalent','a',2,3,0,28,NULL),
  ('pentavalent','a',3,4,0,28,NULL),   ('pentavalent','a',4,18,0,180,'加强针'),
  ('pentavalent','b',1,3,0,NULL,NULL), ('pentavalent','b',2,4,0,28,NULL),
  ('pentavalent','b',3,5,0,28,NULL),   ('pentavalent','b',4,18,0,180,'加强针'),
  -- 非免疫规划
  ('tetra','std',1,3,0,NULL,NULL), ('tetra','std',2,4,0,28,NULL),
  ('tetra','std',3,5,0,28,NULL),   ('tetra','std',4,18,0,180,'加强针'),
  ('hib','std',1,2,0,NULL,NULL), ('hib','std',2,3,0,28,NULL),
  ('hib','std',3,4,0,28,NULL),   ('hib','std',4,18,0,180,'加强针'),
  ('ipv','std',1,2,0,NULL,NULL), ('ipv','std',2,3,0,28,NULL),
  ('ipv','std',3,4,0,28,NULL),   ('ipv','std',4,18,0,180,'加强针'),
  ('pcv13','std',1,2,0,NULL,NULL), ('pcv13','std',2,4,0,28,NULL),
  ('pcv13','std',3,6,0,28,NULL),   ('pcv13','std',4,12,0,60,NULL),
  ('pcv23','std',1,24,0,NULL,NULL),
  ('var','std',1,12,0,NULL,NULL), ('var','std',2,48,0,90,NULL),
  ('rv5','std',1,2,0,NULL,'首剂有周龄上限，见说明书'), ('rv5','std',2,3,0,28,NULL), ('rv5','std',3,4,0,28,NULL),
  ('rv1','std',1,2,0,NULL,'TODO 待核对'), ('rv1','std',2,3,0,28,NULL), ('rv1','std',3,4,0,28,NULL),
  ('ev71','std',1,6,0,NULL,NULL), ('ev71','std',2,7,0,28,NULL),
  -- 流感：只有这一剂。「每年一次」靠重复添加，「首次 2 剂」只写在 intro_text 里
  ('flu','std',1,6,0,NULL,'每年 1 剂；首次接种且 9 岁以下通常需 2 剂，间隔 ≥4 周'),
  ('mpsv-ac-conj','std',1,3,0,NULL,'TODO 待核对'), ('mpsv-ac-conj','std',2,6,0,28,NULL),
  ('mpsv-ac-conj','std',3,9,0,28,NULL), ('mpsv-ac-conj','std',4,12,0,28,NULL),
  ('mpsv-ac-ps','std',1,36,0,NULL,NULL), ('mpsv-ac-ps','std',2,72,0,365,NULL),
  ('hepa-iv','std',1,18,0,NULL,NULL), ('hepa-iv','std',2,24,0,180,NULL),
  ('je-iv','std',1,8,0,NULL,'TODO 待核对'), ('je-iv','std',2,9,0,28,NULL),
  ('je-iv','std',3,24,0,365,NULL), ('je-iv','std',4,48,0,365,NULL)
) AS d
JOIN vaccine v ON v.code = d.column1
JOIN vaccine_scheme sch ON sch.vaccine_id = v.id AND sch.code = d.column2;

-- --------------------------------------------------------------- 迁移自检
-- SQLite 的 RAISE() 只能出现在触发器里，所以用「CHECK (v = 0) 的临时表」当断言：
-- 任何一条计数不为 0 或不为期望值，CHECK 失败 → 整个迁移回滚，不留半个状态。

CREATE TEMP TABLE IF NOT EXISTS _assert_zero (v INTEGER NOT NULL CHECK (v = 0));

-- 品种数：9 免疫规划 + 15 非免疫规划 = 24
INSERT INTO _assert_zero (v) SELECT ABS(COUNT(*) - 24) FROM vaccine;
INSERT INTO _assert_zero (v) SELECT ABS(COUNT(*) - 9) FROM vaccine WHERE auto_add = 1;
INSERT INTO _assert_zero (v) SELECT ABS(COUNT(*) - 15) FROM vaccine WHERE auto_add = 0;

-- 建档会写入 22 行：这是「免疫规划 9 品种 22 剂」唯一的硬检查，改种子改错了会在这里炸
INSERT INTO _assert_zero (v)
SELECT ABS(COUNT(*) - 22)
  FROM vaccine_dose d
  JOIN vaccine_scheme s ON s.id = d.scheme_id
 WHERE s.auto_add = 1;

-- 每个品种至少一个方案，每个方案至少一剂（防止上面的 VALUES 拼错一行导致静默缺数据）
INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM vaccine v
 WHERE NOT EXISTS (SELECT 1 FROM vaccine_scheme s WHERE s.vaccine_id = v.id);

INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM vaccine_scheme s
 WHERE NOT EXISTS (SELECT 1 FROM vaccine_dose d WHERE d.scheme_id = s.id);

-- 每个品种最多一个自动写入方案（部分唯一索引已保证，这里断言索引没被别的路径绕过）
INSERT INTO _assert_zero (v)
SELECT COUNT(*) FROM (SELECT vaccine_id FROM vaccine_scheme WHERE auto_add = 1
                       GROUP BY vaccine_id HAVING COUNT(*) > 1);

-- 流感的剂次数必须是 1：多一剂就等于把「首次 2 剂」写回库里了（设计稿 D8）
INSERT INTO _assert_zero (v)
SELECT ABS(COUNT(*) - 1)
  FROM vaccine_dose d JOIN vaccine_scheme s ON s.id = d.scheme_id
  JOIN vaccine v ON v.id = s.vaccine_id
 WHERE v.code = 'flu';

DROP TABLE _assert_zero;
