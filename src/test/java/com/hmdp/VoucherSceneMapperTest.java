package com.hmdp;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hmdp.entity.VoucherScene;
import com.hmdp.mapper.VoucherSceneMapper;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import javax.annotation.Resource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Day09：校验 VoucherScene 实体的 MyBatis-Plus 映射（下划线->驼峰）是否正确，
 * 并确认种子数据的场景映射能按 scene_code + enabled 查询出来。
 */
@Slf4j
@SpringBootTest
public class VoucherSceneMapperTest {

    @Resource
    private VoucherSceneMapper voucherSceneMapper;

    @Test
    void verifySceneMapping() {
        List<VoucherScene> list = voucherSceneMapper.selectList(
                new LambdaQueryWrapper<VoucherScene>()
                        .eq(VoucherScene::getSceneCode, "jucan")
                        .eq(VoucherScene::getEnabled, true)
                        .orderByAsc(VoucherScene::getPriority)
        );
        for (VoucherScene s : list) {
            log.info("scene map -> voucherId={} scene={} priority={} enabled={} updateTime={}",
                    s.getVoucherId(), s.getSceneCode(), s.getPriority(), s.getEnabled(), s.getUpdateTime());
        }
        // 应从种子数据中命中启用 + 聚餐场景的券
        assertTrue(list.stream().anyMatch(s -> Long.valueOf(100L).equals(s.getVoucherId())),
                "voucher 100 应作为启用状态、聚餐场景的映射被查出（字段映射正确）");
        assertTrue(list.stream().noneMatch(s -> Long.valueOf(104L).equals(s.getVoucherId())),
                "voucher 104 的场景映射是停用（enabled=0），不应被查出");
    }
}