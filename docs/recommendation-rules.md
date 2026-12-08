# Day09｜场景推荐规则说明（recommendation-rules）

## 一、业务定位

解决一个具体问题：**用户带着「消费场景 + 买券预算」进来，系统帮他筛出这批能买的券里「值得推荐」的那批**，并给出入选/排除原因。复用已有的秒杀下单链路，先出推荐，后续接下单。

### 第一版范围（锁定，不做）
- 只做**规则推荐**，三个固定场景：**聚餐、约会、低预算**
- **预算 = 购买优惠券的支付金额上限**，对应 `tb_voucher.pay_value`（单位：**分**）；**不是**一顿饭的总消费，也不是抵扣额
- 只推荐**本期秒杀券**（`type=1`）。推荐结果可直接进 Day07/08 的秒杀链路下单
- 不在本期：普通券购买、距离检索、AI/算法推荐、核销、真实支付

### 第一版不承诺
- **不做**「系统自动识别商户属于什么场景 / 识别用户偏好」。场景与优先级全部**由维护者在 `tb_voucher_scene` 手工配置**，本版本只是读取配置做筛选。

## 二、券字段语义核对（走读结论）

| 字段 | 含义 | 值 |
|---|---|---|
| `type` | 券类型 | 0=普通券，1=秒杀券 |
| `status` | 上下架状态 | 1=上架，2=下架，3=过期 |
| `pay_value` | 支付金额，**单位分**（表注释：200 代表 2 元） | bigint，整数 |
| `actual_value` | 抵扣金额，单位分 | bigint |
| `tb_seckill_voucher.stock` | 秒杀库存 | 剩余可抢数 |
| `begin_time / end_time` | 秒杀开始/结束 | 时间窗 |

> **金额单位结论**：`pay_value` / `actual_value` 均为「分」的整数（`bigint`）。Java 端统一使用 `Long`（整数分）参与预算比较，**不在比较链路出现小数或浮点运算，天然无精度误差**。界面展示元时再除以 100，仅用于展示。

## 三、三个场景定义

| scene_code | 名称 | 含义 |
|---|---|---|
| `jucan` | 聚餐 | 朋友/家庭/团队多人堂食聚餐 |
| `yuehui` | 约会 | 双人/情侣休闲约会 |
| `diyusuan` | 低预算 | 用户强调「预算有限」，倾向低价小额券 |

- 一张券可配多个场景（`tb_voucher_scene` 多行，组合唯一 `(voucher_id, scene_code)`）。
- 每个场景内 `priority` 越小越靠前推荐。

## 四、推荐判定规则（按顺序执行，全过关才入选）

给定 `sceneCode` 与 `budget`（单位分）：

1. **场景匹配**：`tb_voucher_scene.scene_code = sceneCode` 且 `enabled = 1`
2. **秒杀券**：`tb_voucher.type = 1`
3. **上架**：`tb_voucher.status = 1`
4. **在秒杀时间窗内**：`tb_seckill_voucher.begin_time <= NOW()` 且 `end_time >= NOW()`
5. **有库存**：`tb_seckill_voucher.stock > 0`
6. **不超预算**：`pay_value <= budget`

排序：先按 `priority` 升序，一张券同时命中多场景时按最高优先级映射计。

**排除原因分级**（给用户看）：
- 场景不匹配（这张券不是为这个场景配置的）
- 非秒杀券 / 已下架 / 已过期 / 秒杀未开始或已结束
- 无库存
- 超出预算（`pay_value > budget`）

## 五、数据模型 `tb_voucher_scene`

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | bigint PK AUTO | 主键 |
| `voucher_id` | bigint | 逻辑关联 `tb_voucher.id` |
| `scene_code` | varchar | 场景编码 |
| `priority` | int | 数值越小越优先 |
| `enabled` | tinyint | 1 启用 / 0 停用 |
| `update_time` | timestamp | DB 自动维护 |

**约束**
- 组合唯一：`UNIQUE(voucher_id, scene_code)` —— 同一张券同一场景只允许一条映射，重复插入被拒绝（验收项之一）
- **业务校验（逻辑外键，不建物理 FK，沿用工程风格）**：`voucher_id` 必须存在于 `tb_voucher`；插入前由调用方/维护脚本保证，否则会产生「幽灵映射」，推荐时 join 不到券即不展示

## 六、验收：给定「聚餐，买券预算 50 元」

`budget = 50 元 = 5000 分`，场景 `jucan`。基于迁移脚本的演示数据：

| voucher_id | 标题 | pay_value(分) | 场景 | 判定 | 原因 |
|---|---|---|---|---|---|
| 100 | Day09演示·亲友聚餐券 | 1000 | jucan | ✅ 入选 | 场景匹配、秒杀在售、有库存、10元≤50元 |
| 101 | Day09演示·家庭套餐券 | 2000 | jucan | ✅ 入选 | 同上，20元≤50元 |
| 102 | Day09演示·浪漫双人下午茶券 | 3000 | yuehui | ❌ 排除 | 场景不匹配（该券是约会场景） |
| 103 | Day09演示·高端聚餐券 | 8000 | jucan | ❌ 排除 | 超预算（80元>50元） |
| 104 | Day09演示·聚餐体验券 | 1000 | jucan(enabled=0) | ❌ 排除 | 该映射被停用 |
| 105 | Day09演示·聚餐过期秒杀券 | 1500 | jucan | ❌ 排除 | 秒杀已过期（end_time < NOW） |
| 106 | Day09演示·聚餐无库存券 | 2000 | jucan | ❌ 排除 | 无库存（stock=0） |
| 107 | Day09演示·5元低预算券 | 500 | diyusuan | ❌ 排除 | 场景不匹配（低预算场景） |

**结论**：入选 voucher 100、101；其余 6 张各有明确排除原因。

## 七、交付物清单

- `docs/recommendation-rules.md`（本文件）
- `src/main/resources/db/ddl_voucher_scene.sql` —— 独立建表/回退脚本，不改写原始 `hmdp.sql`
- `src/main/resources/db/seed_voucher_scene.sql` —— 独立演示数据脚本（含回退 DELETE），覆盖多场景/超预算/停用/过期/无库存
- `com.hmdp.entity.VoucherScene` + `com.hmdp.mapper.VoucherSceneMapper` + `IVoucherSceneService` / impl