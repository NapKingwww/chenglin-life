# 双实例消费与 pending 恢复：定位、修复和复跑

更新日期：2026-10-31。实际请求、订单、库存、消息归属及清理记录见 [完整证据](stream-pending-evidence.json)。

## 现象与已确认原因

之前一个实例收到抢券 HTTP 请求，另一个实例负责消费时，可能出现：Redis 已扣库存、接口已返回订单号，但数据库没有订单，消息反复留在 pending。

控制复现中，消费者启动后没有收到任何抢券 HTTP 请求；通过项目同一份 Lua 生成有效订单消息后，实际记录到：

```text
Cannot invoke IVoucherOrderService.createVoucherOrder(...) because this.proxy is null
```

源码把 `proxy = AopContext.currentProxy()` 放在 `seckillVoucher` 的 HTTP 请求路径。Java 对象属于各自 JVM；A 实例为字段赋值，不会替 B 实例赋值。B 只消费时字段始终为 null，重试同一条消息也不会自动修复这个字段。

这是已复现的确定代码缺陷。最初 IDEA 旧进程的异常日志未取得，因此不声称追溯到了那一次旧故障的全部原因。

## 已实现的修复

1. `@Autowired @Lazy` 注入事务代理，去掉 HTTP 路径中的赋值。消费者无需先接收抢券请求；仍通过代理调用 `@Transactional createVoucherOrder`，避免直接 `this` 调用绕过事务。
2. 消费者名改为每个实例独有的 `order-{UUID}`，组名仍为 `g1`，消息流仍为 `stream.orders`。
3. 每秒有界重试当前消费者的 pending；再用 XPENDING 查询其他消费者的闲置消息，以 XCLAIM 接管并处理。兼容本机 Redis 5，未使用 XAUTOCLAIM。
4. 锁冲突或调用事务后订单仍未落库时抛异常，保留消息，不 ACK；同订单 ID 已存在则幂等确认。失败批次结束后继续读取新消息，不在单条消息上无限循环。
5. 正常关闭时停止消费者线程；Redisson 数据库跟随 `spring.redis.database`，使测试隔离时锁与消息位于同一 Redis 库。

默认接管闲置时间为 30000 毫秒。只在本地测试快速验证时可设置 `--hmdp.order.pending-idle-ms=2000`。闲置不等于进程一定死亡，慢处理也可能被接管；仍须依靠订单幂等和锁保护处理重复投递。

## 已运行的验证

| 验证 | 实际结果 |
|---|---|
| 旧代码的纯消费者复现 | proxy 空指针，pending 增加，未落库 |
| 新消费者无抢券 HTTP 请求 | 自动接管旧 c1 消息，落库并 ACK，无再次 XADD |
| 两实例同时运行 | 8082/8083 共用隔离 DB15，15 项接口验收通过 |
| 锁冲突 | 消息保留 pending，其他用户的新订单仍能落库 |
| 停止持有 pending 的实例再启动另一实例 | 同一消息自动转移消费者，释放锁后落库，无新 HTTP 或重新 XADD |
| 2026-10-31 真实 8081 | 默认 30 秒闲置配置下，3 项 pending 验证及 15 项接口验收通过 |
| 消费单元测试 | 3 项通过：拿锁失败不 ACK、未落库不 ACK、同订单重复消息不重复建单 |

每轮核对受理订单实际落库、MySQL 与 Redis 库存、pending 和未投递消息。小规模功能验证不代表生产容量、QPS 或所有故障情形。

## 一条命令复跑 pending 验证

先在本地启动本项目，确认 MySQL/Redis/stream.orders 的 g1 消费组可用，无未完成消息。Python 需要 redis、pymysql、requests 包。在项目根目录执行：

```powershell
python .\concurrency_day14.py --pending-probe --cleanup-fixtures
```

脚本创建 3 张新测试券，使用同一份 Lua 原子预扣和入队；在 Redis MULTI 中让模拟的停止消费者先读消息，再等应用自动接管。随后用带 TTL 的测试锁制造锁冲突，核对保留 pending、其他用户可继续下单、释放后恢复。

此模式不登录、不发送抢券 HTTP，也不会再次 XADD 待恢复消息。它模拟消费者遗留 pending；真实停止 JVM 的场景另已在 2026-10-30 手动控制进程验证，证据保留。

- 默认等待接管上限 45 秒，覆盖默认 30 秒闲置阈值；若修改了阈值，用 `--pending-wait-seconds` 同步增大。
- 默认访问 8081 和 Redis DB0；`--base-url`、`--redis-db` 必须与待测应用一致。
- `--cleanup-fixtures` 仅在成功且队列收敛后删除本轮精确新建 ID，以及对应库存/防重/状态键；失败时保留现场。不会清空消息流、旧订单或旧券库存。测试锁用 Lua 校验归属后释放，15 秒 TTL 兜底。
- 输出默认在 `target/day14-acceptance/`，含带时间戳的 JSON；不记录密码/Cookie。测试只使用本地现有用户 1、2、4，请勿与手工并发改数据的操作同时进行。

完整接口回归：

```powershell
python .\concurrency_day14.py --run --cleanup-fixtures
```

两个模式一次只选一个。测试会新增真实本地测试数据，不是只读命令。

## 单元测试复跑

```powershell
mvn -o '-Dtest=VoucherOrderConsumerTest' '-DskipTests=false' test
```

本机没有 mvn 的 PATH，可使用 IDEA 的 Maven 可执行文件，示例路径：

```powershell
& 'D:\IntelliJ IDEA 2026.1.2\plugins\maven\lib\maven3\bin\mvn.cmd' -o '-Dtest=VoucherOrderConsumerTest' '-DskipTests=false' test
```

该测试不启动 Spring 和真实后台消费者，不会抢读现有 Stream。

## 双实例重现环境

在确认 Redis DB15 空闲、无其他用途后，首次准备隔离消费组：

```powershell
python -c "import redis; r=redis.Redis(db=15); assert r.dbsize()==0; r.xgroup_create('stream.orders','g1','0',mkstream=True)"
```

分别用两个终端启动同一份新代码（Maven 路径按本机调整）：

```powershell
mvn -o spring-boot:run '-Dspring-boot.run.arguments=--server.port=8082 --spring.redis.database=15 --hmdp.order.pending-idle-ms=2000'
mvn -o spring-boot:run '-Dspring-boot.run.arguments=--server.port=8083 --spring.redis.database=15 --hmdp.order.pending-idle-ms=2000'
```

这两条各自会占用一个终端，第二条在另一个终端执行。再在第三个终端运行：

```powershell
python .\concurrency_day14.py --run --base-url http://127.0.0.1:8083 --redis-db 15 --cleanup-fixtures
python .\concurrency_day14.py --pending-probe --base-url http://127.0.0.1:8083 --redis-db 15 --cleanup-fixtures
```

测试后停止两个临时实例；不要对共享 Redis 或默认 DB0 执行 FLUSHDB、删除 stream.orders 或重建 g1。

## 当前边界

每轮自己的 pending 最多处理 10 条，其他消费者的 PEL 只扫描前 100 条；尚无覆盖巨大积压的游标扫描保证。未实现死信队列、永久失败补偿和所有停机时点的事务恢复测试。消息至少一次投递，依靠幂等处理，不承诺分布式 exactly-once。
