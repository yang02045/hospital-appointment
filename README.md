# 医院预约挂号系统

> Spring Boot 3 + MySQL + Redis + RocketMQ + JWT + 雪花 ID + 唯一索引幂等 + 延迟取消

一个单模块的医院预约挂号系统：患者查科室/医生 → 查号源 → 预约挂号 → 模拟支付 → 超时未支付自动取消并回补号源。

## 技术栈

| 技术 | 用途 |
|---|---|
| Spring Boot 3.2 / JDK 17 | 基础框架 |
| MyBatis-Plus | CRUD、雪花 ID（`@TableId(type = IdType.ASSIGN_ID)`） |
| MySQL 8 | 4 张表：user / doctor / schedule / appointment |
| Redis | 号源查询缓存（空值缓存 + 随机 TTL）；令牌桶限流（Lua 脚本原子执行） |
| RocketMQ | 延迟消息：预约后 30 分钟未支付自动取消并回补号源 |
| JWT (jjwt) | 登录鉴权：签发 + 拦截器校验 |
| BCrypt | 密码加盐哈希 |

## 架构

```
        POST /api/appointments
用户 ────────────────▶ Controller ──▶ AppointmentService（接口）/ AppointmentServiceImpl
   │                                     │
   │  Authorization: Bearer <jwt>         ├─ ① 查号源（ScheduleMapper）
   ▼                                     ├─ ② 条件更新扣号源  update ... where remain_count > 0
 JwtInterceptor                          ├─ ③ 插预约单（唯一索引 uk_user_schedule_active 兜底幂等）
   │                                     ├─ ④ 发 RocketMQ 延迟消息（30 分钟，delayLevel=16）
   ▼                                     └─ ⑤ 删号源缓存
UserContext                                  │
                                             ▼
                                    AppointmentTimeoutConsumer
                                      └─ 消息到期 → timeoutCancel → 仍待支付则取消 + 回补号源
```

## 快速开始

### 1. 建库

```bash
mysql -uroot -p < sql/schema.sql
```

### 2. 改配置

`src/main/resources/application.yml` 里改 MySQL / Redis / RocketMQ 连接：

```yaml
spring:
  datasource:
    username: root
    password: root
  data:
    redis:
      host: localhost
      port: 6379

rocketmq:
  name-server: 127.0.0.1:9876
```

### 3. 启动 RocketMQ

本地需先启动 NameServer（9876）和 Broker（10911），例如 RocketMQ 4.x / 5.x 发行包：

```bash
nohup sh bin/mqnamesrv &
nohup sh bin/mqbroker -n localhost:9876 &
```

### 4. 启动

```bash
mvn spring-boot:run
```

### 5. 接口测试（curl）

```bash
# 注册
curl -X POST http://localhost:8080/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"123456","phone":"13800000000"}'

# 登录 → 拿到 token
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"123456"}'
# → {"code":0,"data":{"token":"xxx"}}

TOKEN=填上面拿到的token

# 查医生
curl http://localhost:8080/api/doctors -H "Authorization: Bearer $TOKEN"

# 查号源（date 用今天 —— 测试数据是 CURDATE()）
curl "http://localhost:8080/api/schedules?doctorId=1&date=$(date +%F)" \
  -H "Authorization: Bearer $TOKEN"

# 预约（scheduleId 填上面查到的 id）
curl -X POST http://localhost:8080/api/appointments \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"scheduleId":1}'

# 模拟支付
curl -X POST http://localhost:8080/api/appointments/{预约单id}/pay -H "Authorization: Bearer $TOKEN"

# 取消
curl -X POST http://localhost:8080/api/appointments/{预约单id}/cancel -H "Authorization: Bearer $TOKEN"

# 我的预约
curl http://localhost:8080/api/appointments/my -H "Authorization: Bearer $TOKEN"
```

## 接口清单

| 方法 | 路径 | 说明 | 是否需要登录 |
|---|---|---|---|
| POST | /api/auth/register | 注册 | 否 |
| POST | /api/auth/login | 登录 → JWT | 否 |
| GET | /api/doctors | 医生列表（可选 department） | 是 |
| GET | /api/schedules?doctorId=&date= | 查某医生某天的号源（走 Redis 缓存） | 是 |
| POST | /api/appointments | 预约挂号 | 是 |
| POST | /api/appointments/{id}/pay | 模拟支付 | 是 |
| POST | /api/appointments/{id}/cancel | 取消预约 | 是 |
| GET | /api/appointments/my | 我的预约列表 | 是 |

## 四个核心设计（面试讲这四个就够）

### 1. 防超卖：条件更新

```sql
UPDATE t_schedule SET remain_count = remain_count - 1
WHERE id = #{scheduleId} AND remain_count > 0
```

一条 SQL 完成「判断 + 扣减」，靠 InnoDB 行锁保证并发下不会扣成负数。
`rows == 0` 就返回「号源已约满」。

### 2. 幂等：唯一索引兜底

```sql
active_flag TINYINT GENERATED ALWAYS AS (IF(status = 2, NULL, 1)) STORED,
UNIQUE KEY uk_user_schedule_active (user_id, schedule_id, active_flag)
```

同一用户同一排班最多只能有一张**有效单**（待支付/已支付，`active_flag = 1`）。重复提交时 `insert` 抛 `DuplicateKeyException` → 捕获后返回「您已预约过该号源」。
已取消的单 `active_flag = NULL`，不参与唯一约束，所以取消或超时取消后可以重新预约同一排班。
> 接口层先 `selectCount`（只查 `status != 2`）预判 + 数据库唯一索引兜底。

### 3. 超时未支付自动取消（RocketMQ 延迟消息）

- 预约成功时发送延迟消息到 topic `appointment-delay-cancel`，消息体为预约单 ID
- 延迟档位由 `appointment.timeout-minutes` 映射（默认 30 分钟 → `delayLevel=16`，见 `DelayLevels`）
- `AppointmentTimeoutConsumer` 监听该 topic，消息到期后调 `timeoutCancel`
- 取消条件：`UPDATE t_appointment SET status=2 WHERE id=? AND status=0`（状态机幂等），已支付/已取消直接跳过
- 取消后 `remain_count + 1` 回补号源，并删号源缓存
- 处理抛异常时由 RocketMQ 自动重试；消费组可水平扩展，不再依赖单机定时轮询

> 和 Redis ZSet 延迟队列对比：ZSet + 定时扫描实现简单，但有轮询间隔（实际取消会滞后）、多实例会重复扫；
> RocketMQ 延迟消息由 Broker 定时投递，支持失败重试与消费组扩容。RocketMQ 4.x 只有 18 个固定档位，
> 5.x 的定时消息支持任意时间戳；需要更高可靠性时可以把“发送消息”放进本地事务的 afterCommit 或改用事务消息。

### 4. JWT 登录

- 登录成功 → `JwtUtil.createToken(userId, username)` 生成 token
- `JwtInterceptor` 从 `Authorization: Bearer xxx` 解析，`UserContext`（ThreadLocal）存 userId
- 请求结束 `afterCompletion` 清 ThreadLocal（防内存泄漏）
- `/api/auth/**` 放行

### 5. 令牌桶限流（Redis + Lua）

- `RateLimitInterceptor` 在 `JwtInterceptor` 之后执行（`order(2)`）：登录用户按 `rate:limit:u:{userId}`、未登录按 `rate:limit:ip:{ip}` 限流
- 桶容量 10，每秒补充 5 个令牌（`CAPACITY=10`、`RATE=5`），允许短时突发、长期平均 QPS ≤ 5
- 取令牌 + 补充令牌 + 写回放在一段 Lua 脚本里，由 Redis 单线程原子执行，并发下不会超发
- 时间取 Redis 的 `TIME` 命令，避免多实例时钟不一致；key 带 TTL 自动清理
- 令牌不足返回 HTTP 429 + `{"code":429,"msg":"请求太频繁，请稍后再试"}`

## 项目结构

```
hospital-appointment/
├── pom.xml
├── sql/schema.sql
├── src/main/java/com/hospital/appointment/
│   ├── AppointmentApplication.java
│   ├── common/            Result / BizException / GlobalExceptionHandler / UserContext
│   ├── config/            WebConfig（注册拦截器） / PasswordConfig（BCrypt）
│   ├── controller/        Auth / Doctor / Schedule / Appointment
│   ├── dto/
│   │   ├── request/       入参：LoginReq / RegisterReq / CreateAppointmentReq
│   │   └── response/      出参：LoginResp / DoctorVO / ScheduleVO / AppointmentVO
│   ├── entity/            数据库实体（DO）：UserDO / DoctorDO / ScheduleDO / AppointmentDO
│   ├── interceptor/       JwtInterceptor（鉴权） / RateLimitInterceptor（令牌桶限流）
│   ├── mapper/            UserMapper / DoctorMapper / ScheduleMapper / AppointmentMapper
│   ├── service/          接口：Auth / Doctor / Schedule / Appointment
│   │   └── impl/         实现：AuthServiceImpl / DoctorServiceImpl / ScheduleServiceImpl / AppointmentServiceImpl
│   ├── mq/               AppointmentDelayProducer / AppointmentTimeoutConsumer / DelayLevels
│   └── util/              JwtUtil
└── src/main/resources/application.yml
```

## 面试问答速记

| 问题 | 一句话答案 |
|---|---|
| 怎么防超卖？ | `UPDATE ... WHERE remain_count > 0` 条件更新，一条 SQL 判断+扣减，InnoDB 行锁保证 |
| 怎么防重复预约？ | `(user_id, schedule_id, active_flag)` 唯一索引（已取消为 NULL 不参与约束），冲突返回已预约；取消后可重新预约 |
| 怎么防超卖的重复? | 唯一索引 + `selectCount` 预判，外层再做幂等 |
| 超时未支付怎么取消？ | RocketMQ 延迟消息（30 分钟档位）；到期消费者查状态，`status=0` 才取消并回补号源，状态机保证幂等 |
| 为什么用雪花 ID？ | 本地生成、趋势递增、不依赖数据库；MyBatis-Plus `ASSIGN_ID` 默认就是雪花 |
| Redis 缓存怎么防雪崩？ | 随机 TTL（60 + 随机 0~19 秒） |
| 怎么防缓存穿透？ | 查不到的数据缓存空字符串 30 秒 |
| JWT 怎么验？ | 拦截器取 Bearer token → `JwtUtil.parseToken` → 拿到 userId 放 ThreadLocal |
| 事务为什么不生效？ | `@Transactional` 只能加在 public 方法上；同类自调用不经过代理，事务不生效 |
| 为什么不用分布式锁？ | 条件更新（单条 SQL 带条件）足够，不需要额外锁；分布式锁适合更复杂的多步操作 |
| 接口怎么限流？ | Redis + Lua 令牌桶，按 userId/IP 维度，桶容量 10、每秒补 5 个，超限返回 429；Lua 原子执行防超发 |

## 扩展（想加分再做）

- **RocketMQ 5.x 任意时间定时消息 / 事务消息**：替换固定 delayLevel，保证“预约成功”与“发送延迟消息”原子性
- **缓存击穿**：热点号源加互斥锁或逻辑过期
- **压测**：JMeter 200 并发抢 20 个号 → 验证 remain_count 不变负数、唯一索引生效

---

内容由 AI 生成
