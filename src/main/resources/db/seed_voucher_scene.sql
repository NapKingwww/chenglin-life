-- =============================================================================
-- Day09 独立迁移脚本 B：演示数据（种子）
-- 覆盖验收要求的场景：多场景匹配 / 超预算 / 停用 / 过期 / 无库存 / 低预算
-- 依赖：先执行 ddl_voucher_scene.sql 建表；演示券自建在 tb_voucher + tb_seckill_voucher。
-- 回退：
--   DELETE FROM tb_voucher_scene WHERE voucher_id >= 100;
--   DELETE FROM tb_seckill_voucher WHERE voucher_id >= 100;
--   DELETE FROM tb_voucher WHERE id >= 100;
-- =============================================================================

-- 1) 演示券（id 用 100~107 显式指定，避免与真实券 1/10/11/12 冲突）
INSERT INTO tb_voucher (`id`,`shop_id`,`title`,`sub_title`,`rules`,`pay_value`,`actual_value`,`type`,`status`)
VALUES
  (100, 1, 'Day09演示·亲友聚餐券',      '多人聚餐通用',  '仅限堂食', 1000, 1100, 1, 1),   -- 可入选：聚餐,10元
  (101, 1, 'Day09演示·家庭套餐券',      '家庭聚餐适用',  '仅限堂食', 2000, 2400, 1, 1),   -- 可入选：聚餐,20元
  (102, 2, 'Day09演示·浪漫双人下午茶券','双人约会下午茶','仅限双人', 3000, 3600, 1, 1),   -- 仅约会场景
  (103, 3, 'Day09演示·高端聚餐券',      '商务宴请',      '仅限堂食', 8000, 10000,1, 1),   -- 超预算（80元）
  (104, 1, 'Day09演示·聚餐体验券',      '体验券',        '仅限堂食', 1000, 1200, 1, 1),   -- 场景映射 enabled=0（停用）
  (105, 1, 'Day09演示·聚餐过期秒杀券',  '已过期',        '仅限堂食', 1500, 1800, 1, 1),   -- 秒杀已过期
  (106, 1, 'Day09演示·聚餐无库存券',    '零库存',        '仅限堂食', 2000, 2400, 1, 1),   -- 库存0
  (107, 4, 'Day09演示·5元低预算券',     '低价小额',      '仅限堂食',  500,  600, 1, 1);   -- 仅低预算场景

-- 2) 秒杀库存与时间窗（演示券标配；105 已过期，106 库存为 0）
INSERT INTO tb_seckill_voucher (`voucher_id`,`stock`,`begin_time`,`end_time`)
VALUES
  (100, 50, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),
  (101, 30, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),
  (102, 20, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),
  (103, 10, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),
  (104, 10, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),
  (105, 10, DATE_SUB(NOW(), INTERVAL 3 DAY), DATE_SUB(NOW(), INTERVAL 1 DAY)),  -- 已过期
  (106,  0, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY)),  -- 零库存
  (107,100, DATE_SUB(NOW(), INTERVAL 1 DAY), DATE_ADD(NOW(), INTERVAL 1 DAY));

-- 3) 场景映射（优先级数值越小越靠前；组合唯一(voucher_id,scene_code)）
--    100 同时配 聚餐(jucan,pri=1) 与 约会(yuehui,pri=2)：演示一张券多场景
--    104 配 聚餐 但 enabled=0：演示停用
INSERT INTO tb_voucher_scene (`voucher_id`,`scene_code`,`priority`,`enabled`)
VALUES
  (100, 'jucan',     1, 1),
  (100, 'yuehui',    2, 1),
  (101, 'jucan',     1, 1),
  (102, 'yuehui',    1, 1),
  (103, 'jucan',     1, 1),
  (104, 'jucan',     1, 0),
  (105, 'jucan',     1, 1),
  (106, 'jucan',     1, 1),
  (107, 'diyusuan',  1, 1);