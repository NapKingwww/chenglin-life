-- =============================================================================
-- Day14 联调专用演示数据（宽时间窗，避免原演示券 end_time=20:18 稍后过期导致不可复现）
-- 依赖：先执行 ddl_voucher_scene.sql 建表（tb_voucher_scene 已存在则跳过）
-- 演示券自建在 tb_voucher + tb_seckill_voucher + tb_voucher_scene，id 用 200~209 避免与旧数据冲突。
-- 时间窗：begin = 现在-1天，end = 现在+2天，联调与并发时段内都保持有效。
-- 回退：
--   DELETE FROM tb_voucher_scene WHERE voucher_id >= 200;
--   DELETE FROM tb_seckill_voucher WHERE voucher_id >= 200;
--   DELETE FROM tb_voucher WHERE id >= 200;
-- =============================================================================

-- 0) 先清除旧的 DAY14 同名数据（幂等，便于反复执行/回退）
DELETE FROM tb_voucher_scene WHERE voucher_id >= 200;
DELETE FROM tb_seckill_voucher WHERE voucher_id >= 200;
DELETE FROM tb_voucher WHERE id >= 200;

-- 1) 演示券：200~209
--     200 聚餐·家庭套餐(20元)  正常可抢
--     201 聚餐·高端聚餐(80元)  超20元预算（用于"预算刚够"边界 80>20）
--     202 约会·下午茶(30元)    约会场景
--     203 聚餐·低预算5元       聚餐场景下的低预算（用于预算刚好=5）
--     204 聚餐·停用券           场景映射 enabled=0（下架/配置停用）
--     205 聚餐·过期券           秒杀窗口已过期（活动中途结束）
--     206 聚餐·无库存券         库存=0（无库存）
--     207 低预算·甜品券(5元)    仅 diyusuan 场景（低预算空结果对比用）
--     208 约会·高档套餐(100元)  用于越权查结果的"他人订单"来源
--     209 聚餐·并发专用(库存3)  多用户争抢少量库存
INSERT INTO tb_voucher (`id`,`shop_id`,`title`,`sub_title`,`rules`,`pay_value`,`actual_value`,`type`,`status`)
VALUES
  (200, 1, 'Day14·聚餐家庭套餐',   '家庭聚餐20元',    '仅限堂食', 2000, 2400, 1, 1),
  (201, 1, 'Day14·聚餐高端宴请',   '商务宴请80元',    '仅限堂食', 8000, 10000,1, 1),
  (202, 2, 'Day14·约会双人下午茶', '双人约会30元',    '仅限双人', 3000, 3600, 1, 1),
  (203, 1, 'Day14·聚餐5元体验券',  '低价5元',        '仅限堂食',  500,  600, 1, 1),
  (204, 1, 'Day14·聚餐停用体验券',  '场景已停用',     '仅限堂食', 1000, 1200, 1, 1),
  (205, 1, 'Day14·聚餐已过期券',    '已过期',         '仅限堂食', 1500, 1800, 1, 1),
  (206, 1, 'Day14·聚餐无库存券',    '零库存',         '仅限堂食', 2000, 2400, 1, 1),
  (207, 4, 'Day14·低预算甜品券',    '低价甜品5元',    '仅限堂食',  500,  600, 1, 1),
  (208, 2, 'Day14·约会高档套餐',    '约会100元',      '仅限双人',10000,12000,1, 1),
  (209, 1, 'Day14·并发专用券',      '并发库存3',      '仅限堂食', 2000, 2400, 1, 1);

-- 2) 秒杀库存与时间窗（宽窗口；204 停用照配有库存；205 已过期；206 库存0）
INSERT INTO tb_seckill_voucher (`voucher_id`,`stock`,`begin_time`,`end_time`)
VALUES
  (200, 50, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (201, 10, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (202, 20, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (203, 20, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (204, 10, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (205, 10, DATE_SUB(NOW(), INTERVAL 3 DAY), DATE_SUB(NOW(), INTERVAL 1 DAY)),   -- 已过期
  (206,  0, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),   -- 零库存
  (207, 30, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (208, 10, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY)),
  (209,  3, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 2 DAY));

-- 3) 场景映射（204 的 enabled=0 演示停用；205 过期映射照配；priority 越小越靠前）
INSERT INTO tb_voucher_scene (`voucher_id`,`scene_code`,`priority`,`enabled`)
VALUES
  (200, 'jucan',    1, 1),
  (201, 'jucan',    1, 1),
  (202, 'yuehui',   1, 1),
  (203, 'jucan',    1, 1),
  (204, 'jucan',    1, 0),
  (205, 'jucan',    1, 1),
  (206, 'jucan',    1, 1),
  (207, 'diyusuan', 1, 1),
  (208, 'yuehui',   1, 1),
  (209, 'jucan',    1, 1);