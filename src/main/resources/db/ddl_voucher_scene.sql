-- =============================================================================
-- Day09 独立迁移脚本 A：建表 tb_voucher_scene
-- 与原始初始化 SQL（hmdp.sql）解耦，可独立在测试库执行。
-- 回退：DROP TABLE tb_voucher_scene;
-- =============================================================================

DROP TABLE IF EXISTS `tb_voucher_scene`;

CREATE TABLE `tb_voucher_scene` (
  `id`          bigint(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `voucher_id`  bigint(20) UNSIGNED NOT NULL COMMENT '关联的优惠券id，逻辑关联 tb_voucher.id（不建物理外键，沿用工程风格）',
  `scene_code`  varchar(32)  NOT NULL COMMENT '场景编码：jucan-聚餐、yuehui-约会、diyusuan-低预算',
  `priority`    int(8)       NOT NULL DEFAULT 100 COMMENT '推荐优先级，数值越小越靠前',
  `enabled`     tinyint(1)   NOT NULL DEFAULT 1 COMMENT '是否启用：1-启用 0-停用',
  `update_time` timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_voucher_scene` (`voucher_id`, `scene_code`)
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_general_ci COMMENT = '优惠券-消费场景映射表' ROW_FORMAT = Compact;