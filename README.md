# 城邻生活：场景优惠券推荐与异步秒杀

基于黑马点评学习工程进行的个人 Java 后端改造。用户输入消费场景和买券预算，获取带规则理由的推荐券，再通过 Redis Lua + Redis Stream 秒杀链路下单，并查询异步订单处理结果。

预算指购买优惠券的金额上限，不是整顿饭的消费预算。推荐规则由维护者配置，不调用大模型，不生成用户画像。

> 当前验收状态（2026-10-31）：下架校验及纯消费者 proxy 初始化缺陷已修复。已验证双实例 15 项接口回归、停止消费者后的 pending 接管；今天 8081 再次通过 15 项接口验收、3 项 pending 验证和 3 个消费单元测试。详见 [Day14 验收报告](docs/Day14验收报告.md) 与 [双实例排查及复跑说明](docs/双实例pending排查.md)。验证范围及未实现的恢复能力见文档，不宣称生产级完整故障恢复。

## 来源与个人改造

工程来源为黑马程序员 Redis 实战课程及黑马点评代码，保留原作者声明及既有许可证要求。

- [黑马程序员 Redis 实战课程](https://www.bilibili.com/video/BV1cr4y1671t)
- 原工程 README 中提供的代码仓库：`https://github.com/cs001020/hmdp.git`。
- 课程基础：商铺查询、登录、优惠券秒杀、分布式锁及 Stream 消费链路等；练习和修改不应全部表述为独立原创架构。
- 个人新增业务：场景映射表、预算推荐、固定排序和推荐理由、候选集缓存、异步处理结果查询与归属校验、独立接口联调与边界验收。
- 登录当前使用 HttpSession；测试账号密码比较采用明文形式，属于现有学习实现，不能写成已实现安全认证体系。

## 公开版本运行说明

数据库账号通过环境变量 DB_USERNAME 提供，默认为 root。数据库密码通过 DB_PASSWORD 提供，启动应用和运行 Python 验收脚本前均需设置。

发布版 hmdp.sql 中的用户为合成演示数据，用户 ID 为 1–5，手机号为 13800000001–13800000005，演示密码均为 demo-only。验收脚本使用其中的 1、2、4 号用户。仅在独立本地学习数据库导入，SQL 包含建表与初始化语句。项目沿用学习代码的明文密码比较逻辑。

仓库保留源码、静态前端资源、SQL、历史验收报告及可复跑脚本。Nginx 可执行程序、压缩包、运行日志、Cookie 和本地调试文件已排除，前端需要自行准备 Nginx。历史验收日期以各报告为准。2026-12-08 发布副本编译成功，VoucherOrderConsumerTest 的 3 项 Mock 单元测试通过，失败及错误均为 0。Python 验收脚本的语法和环境变量读取已检查。本次没有重跑完整接口联调。

原课程代码的作者声明及前端依赖许可证继续保留。本仓库未为上游代码追加新的整体许可证。

## 已核对技术栈

| 技术 | 当前配置 |
|---|---|
| Spring Boot | 2.7.4 |
| Java | 本机 JDK 17；Maven source/target 为 8 |
| MyBatis-Plus | 3.5.2 |
| Redisson | 3.17.0 |
| Hutool | 5.8.8 |
| MySQL | 本轮本机实例 9.6.0；项目使用 MySQL Connector/J |
| Redis | 本轮本机实例 5.0.14.1；使用 Lua、Stream、库存及候选集缓存 |

## 核心行为

- 场景：聚餐 `jucan`、约会 `yuehui`、低预算 `diyusuan`；支持代码中定义的别名。
- 推荐过滤：场景配置启用、秒杀券、券已上架、活动在有效期内、DB 有库存、买券价格不超过预算。
- 金额：接口预算为整数元；券的 pay_value/actual_value 为整数分。
- 排序：priority 升序 → pay_value/actual_value 比例升序 → 券 ID 升序，先排序再分页。
- 推荐理由：由真实场景、价格和抵扣额字段生成；不声称存在销量、距离或用户画像依据。
- 缓存：`recommend:scene:{scene}:v1` 只保存候选券 ID 和 priority；普通候选 60–75 秒，空候选 30–45 秒。预算、券状态、活动时间及 DB 库存实时过滤。场景 enabled 的变更可能受候选缓存 TTL 影响。
- 抢券：Lua 校验库存、一人一单和活动时间，原子扣 Redis 库存并写入 Stream；消费者通过 Redisson 锁及事务完成 DB 扣库建单。
- 结果查询：优先核对 DB 订单，否则读取短时处理记录；只允许本人查询。可见状态包括 PROCESSING、CREATED、RETRYING，不代表已有自动补偿和永久失败闭环。

**已修复**：秒杀入口独立查询券的上架状态，status!=1 时拒绝请求，发生在扣库存和入队之前。该实现不承诺对运行中并发上下架的强一致校验。已补充并验证唯一消费者名、闲置 pending 接管和失败不 ACK；巨大积压、死信及永久失败补偿尚未覆盖。

场景映射 enabled=0 只控制是否参与推荐，不等同于优惠券下架。

## 结构与流程

```mermaid
flowchart LR
    Client[客户端或终端测试] --> API[Spring Boot API]
    API --> Rec[场景推荐服务]
    Rec --> Cache[Redis 候选集缓存]
    Rec --> DB[(MySQL)]
    API --> Order[秒杀与结果服务]
    Order --> Lua[Redis Lua 库存/防重/时间校验]
    Lua --> Stream[stream.orders]
    Stream --> Consumer[消费组 g1]
    Consumer --> Lock[Redisson 用户锁]
    Lock --> DB
    Consumer --> Result[Redis 处理状态]
    Order --> Result
    Order --> DB
```

```mermaid
sequenceDiagram
    participant U as 用户
    participant R as 推荐接口
    participant O as 秒杀接口
    participant S as Redis Lua/Stream
    participant C as 消费者
    participant D as MySQL
    U->>R: scene + budget
    R-->>U: 推荐券及规则理由
    U->>O: 登录后提交券 ID
    O->>D: 校验券存在且已上架、读取活动时间
    O->>S: 库存/一人一单/活动时间校验
    S->>S: 原子扣库存并 XADD
    O-->>U: 受理订单 ID
    S->>C: g1 消费消息
    C->>D: 事务扣库存、创建订单
    C->>S: 更新处理状态、ACK
    U->>O: 查询本人订单结果
    O->>D: 优先核对落库订单和归属
    O-->>U: CREATED 或处理状态
```

接口返回订单 ID 表示已受理；应等待结果查询与 DB 证据确认创建完成。

## 本地启动

1. 准备 MySQL、Redis 和 JDK。当前默认 HTTP 端口 8081、数据库 hmdp、Redis 127.0.0.1:6379。按自己的环境修改 application.yaml，勿在公开文档或截图中暴露密码。
2. 首次空库先导入原始 hmdp.sql；确认不存在 tb_voucher_scene 后，再执行 `src/main/resources/db/ddl_voucher_scene.sql`。**该 DDL 含 DROP TABLE，有表时不要重跑**。需要保留已有表时直接跳过，先核对结构。
3. **暂不要直接执行原 seed_day14_demo.sql**：它包含 `voucher_id >= 200` 的宽范围删除，需先收窄至精确测试 ID，并核对已有订单。Redis 复位脚本也不能随意重置已有订单券的库存及防重集合。
4. 首次创建 Stream 消费组。已有 g1 时保留现有状态，不删除或重建消息队列：

```text
XGROUP CREATE stream.orders g1 0 MKSTREAM
```

5. 运行 `com.hmdp.HmDianPingApplication`，或在 Maven 可用的环境执行：

```powershell
mvn spring-boot:run
```

本机 PATH 缺少 mvn 时，可使用已经核实存在的 IDEA 内置 Maven：

```powershell
& 'D:\IntelliJ IDEA 2026.1.2\plugins\maven\lib\maven3\bin\mvn.cmd' '-f' 'D:\hm_dianping\hmdp-init\pom.xml' spring-boot:run
```

Java/Lua 改动后重新构建并重启，避免把运行旧代码的结果当作新代码验收。

## 接口调试

| 方法与路径 | 用途 | 登录 |
|---|---|---|
| POST /user/login | 以现有账号登录，保留 Session Cookie | 否 |
| GET /voucher/recommend?scene=jucan&budget=20&page=1&pageSize=10 | 聚餐场景、买券预算 20 元 | 否 |
| POST /voucher-order/seckill/{voucherId} | 提交抢券请求 | 是 |
| GET /voucher-order/result/{orderId} | 查询本人异步订单结果 | 是 |

可使用 curl、Postman 或 Python requests。先登录并保持同一 Cookie；应用重启后重新登录。订单 ID 为 Long，客户端应避免用 JavaScript 浮点 Number 保存造成精度损失。

```powershell
curl.exe 'http://127.0.0.1:8081/voucher/recommend?scene=jucan&budget=20'
```

## 真实验收与当前限制

本轮终端验收已覆盖：三个推荐场景、预算边界、低预算空结果、缓存过期重建、匿名抢券、未开始/已结束/活动中途结束、本人及越权查询、重复消息和两组小规模并发。

- 同用户同券：12 个同时在途请求，最终 1 单。
- 3 用户争抢 2 份库存：12 个同时在途请求，最终 2 单，两侧剩余库存均为 0。
- 结束时 g1 pending=0，无未投递消息；受理订单均核对实际落库。
- 下架券直接抢购：修复后拒绝，订单、库存及 Stream 不变。
- 共享 Stream 的最初失败记录保留；后续复现 proxy 未初始化，修复后双实例回归和停止消费者接管验证通过。

详细记录见 [Day14 验收报告](docs/Day14验收报告.md)，原始证据见 [最终 15 项结果](docs/day14-acceptance.json) 和 [8081 冒烟及清理](docs/day14-8081-smoke.json)。复用根目录 `concurrency_day14.py` 执行真实并发与边界验收，默认输出到 target/day14-acceptance，不记录密码或 Cookie。今天的完整证据另见 [消费恢复证据](docs/stream-pending-evidence.json)。

```powershell
python .\concurrency_day14.py --run --cleanup-fixtures
```

需要本机 Python 的 requests、pymysql、redis 包；须先按本地环境准备 MySQL、Redis、消费组并启动一个待测应用。脚本会新增独立测试券和真实测试订单；省略 --cleanup-fixtures 时保留，带此参数时仅在通过且队列收敛后清理本轮精确 ID，不对旧券复位。只用于本地测试库。pending 接管复跑使用 `python .\concurrency_day14.py --pending-probe --cleanup-fixtures`，详细步骤与验证边界见 [排查说明](docs/双实例pending排查.md)。

不包含真实支付、核销闭环、AI 推荐、附近距离检索或生产级压力测试。已运行 VoucherOrderConsumerTest，3 项通过；未运行所有 JUnit 测试，不将这 3 项或接口验收等同于完整测试套件通过。
