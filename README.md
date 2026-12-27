# 医院预约挂号系统

> 一个可完整跑通的预约挂号后端：查医生 → 查号源 → 预约 → 支付 / 取消 → 超时未支付自动释放号源。

![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-6DB33F?logo=springboot&logoColor=white)
![JDK](https://img.shields.io/badge/JDK-17%2B-007396?logo=openjdk&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-6%2B-DC382D?logo=redis&logoColor=white)
![RocketMQ](https://img.shields.io/badge/RocketMQ-5.x-FF6600)
![JWT](https://img.shields.io/badge/Auth-JWT-000000?logo=jsonwebtokens&logoColor=white)

## 目录

- [核心特性](#核心特性)
- [业务流程](#业务流程)
- [技术栈](#技术栈)
- [核心设计](#核心设计)
- [接口清单](#接口清单)
- [快速开始](#快速开始)
- [项目结构](#项目结构)
- [验证记录](#验证记录)
- [已知限制与后续优化](#已知限制与后续优化)
- [面试问答速记](#面试问答速记)

## 核心特性

- **防超卖**：预约扣号用一条带条件的 `UPDATE`（`remain_count > 0`），判断与扣减原子完成。
- **幂等防重**：生成列唯一索引 `uk_user_schedule_active` 兜底，重复提交只保留一张有效单；取消后可重新预约同一排班。
- **超时释放**：RocketMQ 延迟消息实现「30 分钟未支付自动取消」，消费者用状态机条件更新保证幂等，取消后回补号源。
- **读缓存**：Redis 缓存号源列表，空值缓存防穿透、随机 TTL 防雪崩，号源变化时主动删缓存。
- **无状态鉴权**：JWT（HS384）+ 拦截器 + `ThreadLocal` 传递当前用户，密码 BCrypt 加盐哈希存储。
- **接口限流**：Redis + Lua 令牌桶（桶容量 10、每秒补 5 个），按用户 / IP 维度限流，超限返回 `429`。

## 业务流程

```mermaid
flowchart LR
    A["注册 / 登录<br/>获取 JWT"] --> B["查医生 / 查号源<br/>Redis 缓存"]
    B --> C["预约挂号<br/>扣号源 + 插单 + 发延迟消息"]
    C --> D{"30 分钟内是否支付"}
    D -- "支付" --> E["已支付<br/>status = 1"]
    D -- "主动取消 / 消息到期" --> F["已取消<br/>status = 2，回补号源"]
```

请求处理链路：

```
HTTP 请求
  └─▶ JwtInterceptor（order 1，解析 Bearer token → UserContext）
        └─▶ RateLimitInterceptor（order 2，Redis + Lua 令牌桶）
              └─▶ Controller ─▶ Service（接口 + Impl）─▶ Mapper ─▶ MySQL / Redis / RocketMQ
```

## 技术栈

| 技术 | 版本 | 用途 |
|---|---|---|
| Spring Boot | 3.2.5 | 基础框架、Web、校验、事务 |
| JDK | 17+ | 运行环境 |
| MyBatis-Plus | 3.5.7 | 单表 CRUD、Lambda 条件、雪花 ID（`ASSIGN_ID`） |
| MySQL | 8.0 | 4 张表：`t_user` / `t_doctor` / `t_schedule` / `t_appointment` |
| Redis | 6+ | 号源查询缓存（空值 + 随机 TTL）；令牌桶限流（Lua 原子脚本） |
| RocketMQ | 5.x | 延迟消息：30 分钟未支付自动取消 |
| jjwt | 0.12.5 | JWT 签发与校验（HS384，2 小时过期） |
| spring-security-crypto | - | BCrypt 密码哈希（只引入加密模块，不引入完整 Spring Security） |
| spring-boot-starter-validation | - | `@Valid` 请求体参数校验 |
| Lombok | - | 简化实体 / 依赖注入代码 |

## 核心设计

### 1. 防超卖：条件更新

```sql
UPDATE t_schedule
SET remain_count = remain_count - 1
WHERE id = #{scheduleId} AND remain_count > 0
```

一条 SQL 完成「判断 + 扣减」，靠 InnoDB 行锁保证并发下不会扣成负数；`rows == 0` 直接返回「号源已约满」。对应 `ScheduleMapper.decreaseRemain`。

### 2. 幂等防重：生成列唯一索引

```sql
active_flag TINYINT GENERATED ALWAYS AS (IF(status = 2, NULL, 1)) STORED,
UNIQUE KEY uk_user_schedule_active (user_id, schedule_id, active_flag)
```

- 待支付 / 已支付：`active_flag = 1`，参与唯一约束 → 同一用户同一排班最多只能有一张**有效单**。
- 已取消：`active_flag = NULL`，MySQL 唯一索引不约束 `NULL` → **取消或超时取消后可以重新预约同一排班**。
- 接口层先 `selectCount`（只查 `status != 2`）快速失败；并发场景由唯一索引兜底：冲突抛 `DuplicateKeyException` → `@Transactional` 整体回滚，**连带前面扣掉的号源一起撤销**。

### 3. 超时释放号源：RocketMQ 延迟消息

```mermaid
sequenceDiagram
    participant U as 用户
    participant A as 应用
    participant DB as MySQL
    participant MQ as RocketMQ
    U->>A: POST /api/appointments
    A->>DB: 条件更新扣号源
    A->>DB: 插入预约单（唯一索引兜底）
    A->>MQ: 延迟消息（topic: appointment-delay-cancel）
    A-->>U: 返回预约单 id
    Note over MQ: 30 分钟后投递（delayLevel = 16）
    MQ->>A: 消费消息（预约单 id）
    A->>DB: status=0 才取消并回补号源
```

- 延迟档位由 `appointment.timeout-minutes` 经 `DelayLevels` 映射（默认 30 分钟 → `delayLevel = 16`）。
- 消费者 `AppointmentTimeoutConsumer` 调用 `timeoutCancel`：`UPDATE t_appointment SET status=2 WHERE id=? AND status=0`，已支付 / 已取消直接跳过，**消息重复消费也幂等**。
- 取消成功后 `remain_count + 1` 回补号源并删除号源缓存；消费异常由 RocketMQ 自动重试。
- 对比定时扫表 / Redis ZSet 轮询：没有轮询延迟、多实例不会重复扫、消费组可水平扩展。

### 4. 读缓存：防穿透 + 防雪崩

- key：`schedule:list:{doctorId}:{date}`，值为号源列表 JSON。
- 正常数据 TTL：`60 + 随机 0~19 秒`（随机化防止大量 key 同时失效造成雪崩）。
- 查不到数据：缓存空字符串 `""` 30 秒（防止不存在的排班反复打库，造成穿透）。
- 预约 / 取消 / 超时取消后调用 `evictCache` 主动删缓存，下次查询重建。

### 5. 鉴权与限流

- 登录成功签发 JWT（`sub = userId`，`username` 放在自定义 claim，有效期 2 小时），存于客户端，服务端无状态。
- `JwtInterceptor` 解析 `Authorization: Bearer <token>`，把 userId 放进 `UserContext`（ThreadLocal），`afterCompletion` 中清理防内存泄漏；`/api/auth/**` 放行。
- `RateLimitInterceptor` 注册在鉴权之后（`order(2)`）：登录用户按 `rate:limit:u:{userId}`、未登录（登录 / 注册）按 `rate:limit:ip:{ip}` 限流；取令牌、补令牌、写回放在一段 Lua 脚本里原子执行，时间取 Redis `TIME` 避免多实例时钟不一致；key 自带 TTL 自动清理。
- 超限返回 HTTP `429`：`{"code":429,"msg":"请求太频繁，请稍后再试","data":null}`。

## 接口清单

统一返回结构：`{"code": 0, "msg": "success", "data": ...}`，`code = 0` 表示成功；失败时 `code` 为 400 / 401 / 404 / 405 / 409 / 429 / 500。

| 方法 | 路径 | 说明 | 入参 | 需要 token |
|---|---|---|---|---|
| POST | `/api/auth/register` | 注册 | Body：`username`、`password`（6~20 位）、`phone`（可选） | 否 |
| POST | `/api/auth/login` | 登录，返回 JWT | Body：`username`、`password` | 否 |
| GET | `/api/doctors` | 医生列表 | `department`（可选，不传返回全部） | 是 |
| GET | `/api/schedules` | 查某医生某天号源（走缓存） | `doctorId`、`date`（`yyyy-MM-dd`） | 是 |
| POST | `/api/appointments` | 预约挂号 | Body：`{"scheduleId": 10}` | 是 |
| POST | `/api/appointments/{id}/pay` | 模拟支付（0 → 1） | 路径参数：预约单 id | 是 |
| POST | `/api/appointments/{id}/cancel` | 取消预约（0 → 2，回补号源） | 路径参数：预约单 id | 是 |
| GET | `/api/appointments/my` | 我的预约列表 | 无 | 是 |

示例返回值：

```json
// POST /api/auth/login
{"code":0,"msg":"success","data":{"token":"eyJhbGciOiJIUzM4NCJ9..."}}

// GET /api/schedules?doctorId=6&date=2026-12-26
{"code":0,"msg":"success","data":[
  {"id":10,"doctorId":6,"doctorName":"周医生","scheduleDate":"2026-12-26","period":1,"totalCount":20,"remainCount":16}
]}

// 业务失败
{"code":400,"msg":"您已预约过该号源","data":null}
```

## 快速开始

### 环境要求

| 依赖 | 说明 |
|---|---|
| JDK 17+ / Maven 3.8+ | 构建运行 |
| MySQL 8 | 默认 `localhost:3306`，库名 `hospital_appointment` |
| Redis 6+ | 默认 `localhost:6379` |
| RocketMQ 5.x | 需先启动 NameServer（9876）与 Broker（10911） |

### 1. 建表

```bash
mysql -uroot -p < sql/schema.sql
```

### 2. 导入演示数据（可选）

`demo-data.sql` 与 `more-data.sql` 均为 `INSERT IGNORE`，可重复执行。包含 12 位医生、28 个排班（日期 2026-12-26 ~ 2026-12-29）、39 张预约单；演示账号 `alice / bob / carol / david / emma ...`，密码统一 `123456`。

```bash
mysql -uroot -p hospital_appointment < sql/demo-data.sql
mysql -uroot -p hospital_appointment < sql/more-data.sql
```

### 3. 修改配置

`src/main/resources/application.yml` 中按本机环境改 MySQL 账号密码、Redis 地址、RocketMQ NameServer：

```yaml
spring:
  datasource:
    username: root
    password: 123456
  data:
    redis:
      host: localhost
      port: 6379

rocketmq:
  name-server: 127.0.0.1:9876
```

### 4. 启动 RocketMQ

```bash
# 以 RocketMQ 5.x 发行包为例
bin/mqnamesrv
bin/mqbroker -n 127.0.0.1:9876
```

Windows 本机可直接双击根目录的 `start-all.cmd`：依次打开 NameServer、Broker、项目三个窗口（脚本里的 `MQ_HOME`、`APP_HOME` 按你的安装路径修改，三个窗口不要关闭）。

### 5. 启动项目

```bash
mvn spring-boot:run
```

启动成功后访问 `http://localhost:8080/api/doctors` 应返回 `{"code":401,"msg":"未登录","data":null}`。

### 6. 走一遍完整链路（curl）

```bash
BASE=http://localhost:8080

# 登录（演示账号 david / 123456）
TOKEN=$(curl -s -X POST $BASE/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"david","password":"123456"}' \
  | sed -E 's/.*"token":"([^"]+)".*/\1/')

# 查医生 → 查号源 → 预约 → 支付 → 我的预约
curl -s "$BASE/api/doctors?department=骨科" -H "Authorization: Bearer $TOKEN"
curl -s "$BASE/api/schedules?doctorId=6&date=2026-12-26" -H "Authorization: Bearer $TOKEN"
curl -s -X POST $BASE/api/appointments -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"scheduleId":10}'
curl -s -X POST $BASE/api/appointments/{预约单id}/pay -H "Authorization: Bearer $TOKEN"
curl -s $BASE/api/appointments/my -H "Authorization: Bearer $TOKEN"
```

> 也可以在 Apifox / Postman 里调试：除注册、登录外，所有接口在 Header 中带 `Authorization: Bearer <token>`。注意预约单 id 是 19 位雪花数字，超出 JS 精确整数范围，复制时从响应原文取。

## 项目结构

```
hospital-appointment/
├── pom.xml
├── start-all.cmd                         # Windows 一键启动 NameServer / Broker / 项目
├── sql/
│   ├── schema.sql                        # 建库建表（含生成列唯一索引）
│   ├── demo-data.sql                     # 演示数据（用户 / 医生 / 排班 / 预约单）
│   └── more-data.sql                     # 扩充演示数据
└── src/main/java/com/hospital/appointment/
    ├── AppointmentApplication.java
    ├── common/                           Result / BizException / GlobalExceptionHandler / UserContext
    ├── config/                           WebConfig（拦截器顺序） / PasswordConfig（BCrypt）
    ├── controller/                       Auth / Doctor / Schedule / Appointment
    ├── dto/
    │   ├── request/                      LoginReq / RegisterReq / CreateAppointmentReq
    │   └── response/                     LoginResp / DoctorVO / ScheduleVO / AppointmentVO
    ├── entity/                           UserDO / DoctorDO / ScheduleDO / AppointmentDO
    ├── interceptor/                      JwtInterceptor（鉴权） / RateLimitInterceptor（令牌桶）
    ├── mapper/                           UserMapper / DoctorMapper / ScheduleMapper / AppointmentMapper
    ├── service/                          接口：Auth / Doctor / Schedule / Appointment
    │   └── impl/                         实现：*ServiceImpl
    ├── mq/                               AppointmentDelayProducer / AppointmentTimeoutConsumer / DelayLevels
    └── util/                             JwtUtil
```

## 验证记录

以下为本地实测结果（MySQL 8 + Redis + RocketMQ 5.3.1，2026-12-26）：

| 场景 | 结果 |
|---|---|
| 未带 token 访问业务接口 | HTTP `401`，`{"code":401,"msg":"未登录"}` |
| 重复预约同一排班（已有有效单） | `400 您已预约过该号源` |
| 约满的排班再预约 | `400 号源已约满` |
| 取消后重新预约同一排班 | 预约成功（生成列唯一索引允许） |
| 支付后再次支付 | `400 当前状态不可支付` |
| 20 并发请求 `GET /api/doctors` | 出现 HTTP `429` 限流，其余 `200`；约 2 秒后恢复 |
| 号源对账 | 28 个排班 `total_count - remain_count` 与有效预约数全部一致 |

## 已知限制与后续优化

**已知限制**

- JWT 无状态，**无法主动失效**（缺退出登录 / token 黑名单或双令牌）；
- 无角色权限体系（医生 / 排班管理接口未开放，管理员能力缺失）；
- 支付为模拟状态流转，未接入真实支付与退款；
- 雪花 ID 以 `Long` 返回 JSON，前端直接解析 19 位数字会丢精度（应序列化为字符串）；
- 延迟消息在事务提交前发送：极端回滚会产生「幽灵消息」，消费端因查不到单自动跳过（幂等兜底），但更稳妥是 `afterCommit` 发送或事务消息；
- 缓存删除发生在事务内，极端竞态可能短暂回填旧余量（可改延迟双删）；
- 自动化测试只有 `JwtUtilTest`，缺业务集成测试与压测；`application.yml` 中的数据库密码与 JWT secret 为本地演示值。

**Roadmap**

- [ ] 退出登录 + Redis token 黑名单（TTL = 剩余有效期）
- [ ] Long 类型 id 全局序列化为字符串
- [ ] 延迟消息改为事务提交后发送 / 事务消息
- [ ] 角色权限（`@RequireRole` + 医生 / 排班管理接口）
- [ ] 预约 / 参数异常 / 限流的集成测试与 JMeter 压测
- [ ] 缓存击穿防护（热点排班互斥锁或逻辑过期）

## 面试问答速记

| 问题 | 一句话答案 |
|---|---|
| 怎么防超卖？ | `UPDATE ... WHERE remain_count > 0` 条件更新，一条 SQL 判断 + 扣减，InnoDB 行锁保证 |
| 怎么防重复预约？ | `(user_id, schedule_id, active_flag)` 唯一索引，已取消的 `active_flag` 为 `NULL` 不参与约束，取消后可重新预约 |
| 取消后怎么还能约同一排班？ | 生成列把已取消单排除在唯一索引之外，接口预判也只查 `status != 2` 的有效单 |
| 超时未支付怎么取消？ | RocketMQ 延迟消息（30 分钟，`delayLevel=16`）；消费者用 `status=0` 条件更新做状态机幂等，取消后回补号源 |
| 为什么用延迟消息不用定时扫表？ | 无轮询延迟、多实例不重复扫、消费组可水平扩展；失败可重试 |
| 为什么用雪花 ID？ | 本地生成、趋势递增、不依赖数据库；MyBatis-Plus `ASSIGN_ID` 默认就是雪花 |
| 缓存怎么防雪崩 / 穿透？ | TTL 60 + 随机 0~19 秒；空结果缓存空字符串 30 秒 |
| JWT 怎么校验？ | 拦截器取 `Bearer` token → `JwtUtil.parseToken` → userId 放 `ThreadLocal`，请求结束清理 |
| 限流怎么实现？ | Redis + Lua 令牌桶，按 userId / IP 维度，桶容量 10、每秒补 5 个，超限 429；Lua 原子执行防超发 |
| 事务为什么不生效？ | `@Transactional` 只能加在 public 方法；同类自调用不经过代理 |
| 为什么不用分布式锁？ | 条件更新（单条带条件 SQL）+ 唯一索引已足够；分布式锁适合更复杂的多步操作 |

---

> 个人学习项目，用于练习 Spring Boot + MySQL + Redis + RocketMQ 的业务落地，欢迎交流。
