package com.hmdp.controller;

import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.service.IVoucherRecommendService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 优惠券场景推荐 前端控制器
 * 接口：GET /voucher/recommend?scene=jucan&budget=50&page=1&pageSize=10
 *
 * @author hmdp
 * @since 2026-10-29
 */
@RestController
@RequestMapping("/voucher")
public class VoucherRecommendController {

    @Resource
    private IVoucherRecommendService voucherRecommendService;

    /**
     * 按场景和预算推荐正在进行的秒杀券
     *
     * @param scene    消费场景：jucan/yuehui/diyusuan（或 dinner/date/lowbudget）
     * @param budget   买券预算，单位：元
     * @param page     页码，默认 1
     * @param pageSize 每页大小，默认 10，最大 100
     * @return 推荐券列表（分页）
     */
    @GetMapping("/recommend")
    public Result recommend(@RequestParam(value = "scene", required = false) String scene,
                            @RequestParam(value = "budget", required = false) Integer budget,
                            @RequestParam(value = "page", defaultValue = "1") Integer page,
                            @RequestParam(value = "pageSize", defaultValue = "10") Integer pageSize) {
        RecommendQuery query = new RecommendQuery();
        query.setScene(scene);
        query.setBudget(budget);
        query.setPage(page);
        query.setPageSize(pageSize);
        return voucherRecommendService.recommend(query);
    }
}