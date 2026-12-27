<div align="center">

# 医院预约挂号系统

**Spring Boot 3 · MyBatis-Plus · MySQL 8 · Redis · RocketMQ · JWT**

一个可完整跑通的预约挂号后端：查医生 → 查号源 → 预约 → 支付 / 取消 → 超时未支付自动释放号源

![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-6DB33F?logo=springboot&logoColor=white)
![JDK](https://img.shields.io/badge/JDK-17%2B-007396?logo=openjdk&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-6%2B-DC382D?logo=redis&logoColor=white)
![RocketMQ](https://img.shields.io/badge/RocketMQ-5.x-FF6600)
![JWT](https://img.shields.io/badge/Auth-JWT-000000?logo=jsonwebtokens&logoColor=white)

[核心特性](#核心特性) · [系统架构](#系统架构) · [核心设计](#核心设计) · [数据模型](#数据模型) · [接口清单](#接口清单) · [快速开始](#快速开始) · [面试问答](#面试问答速记)

</div>

---

## 核心特性

| 能力 | 实现方式 | 解决的问题 |
|---|---|---|
| **防超卖** | `UPDATE t_schedule SET remain_count = remain_count - 1 WHERE id = ? AND remain_count > 0` | 判断与扣减在一条 SQL 内原子完成，InnoDB 行锁保证并发下余号不为负 |
| **幂等防重** | 生成列 `active_flag` + 唯一索引 `uk_user_schedule_active(user_id, schedule_id, active_flag)` | 同一用户同一排班最多一张有效单；已取消单不参与约束，**取消后可重新预约** |
| **超时释放号源** | RocketMQ 延迟消息（30 分钟，`delayLevel = 16`） | 到期由消费者按状态机条件更新取消并回补号源，消息重复投递也幂等 |
| **号源读缓存** | Redis 缓存号源列表，空值缓存 30s 防穿透，TTL 60 + 随机 0~19s 防雪崩 | 读多写少接口不压数据库，号源变化时主动删缓存 |
| **无状态鉴权** | JWT（HS384）+ 拦截器 + `ThreadLocal`；BCrypt 加盐存储密码 | 服务端不存 session，请求头 `Authorization: Bearer <token>` 即可识别用户 |
| **接口限流** | Redis + Lua 令牌桶（桶容量 10、每秒补 5 个），按用户 / IP 维度 | 原子取令牌防超发，超限返回 HTTP `429`，挡住刷号与暴力尝试 |

## 系统架构

```mermaid
flowchart TB
    C["客户端 / Apifox"]

    subgraph WEB["Web 层"]
        direction LR
        J["JwtInterceptor<br/>order 1 · 解析 token → UserContext"]
        R["RateLimitInterceptor<br/>order 2 · Redis + Lua 令牌桶"]
        CT["Controller × 4<br/>Auth / Doctor / Schedule / Appointment"]
    end

    subgraph APP["业务层"]
        S["Service 接口 + ServiceImpl<br/>Auth / Doctor / Schedule / Appointment"]
    end

    subgraph INFRA["基础设施"]
        MP["Mapper（MyBatis-Plus）"]
        DB[("MySQL 8<br/>4 张表")]
        RC[("Redis<br/>号源缓存 + 限流 key")]
        MQ[("RocketMQ 5<br/>appointment-delay-cancel")]
    end

    C -->|"HTTP 请求"| J --> R --> CT --> S
    S --> MP --> DB
    S -->|"读 / 写 / 删缓存"| RC
    S -->|"发送延迟消息"| MQ
    MQ -->|"30 分钟后投递"| CO["AppointmentTimeoutConsumer<br/>timeoutCancel"]
    CO --> S
```

请求处理链路（注册、登录除外，其余 `/api/**` 都要经过两层拦截器）：

```
HTTP 请求
  └─▶ JwtInterceptor（order 1，解析 Bearer token → UserContext）
        └─▶ RateLimitInterceptor（order 2，Redis + Lua 令牌桶）
              └─▶ Controller ─▶ Service ─▶ Mapper ─▶ MySQL / Redis / RocketMQ
```

预约状态机：

```mermaid
stateDiagram-v2
    state "待支付 status = 0" as PENDING
    state "已支付 status = 1" as PAID
    state "已取消 status = 2" as CANCELLED

    [*] --> PENDING: 预约成功（扣号源、发延迟消息）
    PENDING --> PAID: 用户支付（status = 0 → 1）
    PENDING --> CANCELLED: 用户取消 或 30 分钟消息到期（回补号源）
    PAID --> [*]
    CANCELLED --> [*]
```

## 核心设计

### 1. 防超卖：条件更新

```sql
UPDATE t_schedule
SET remain_count = remain_count - 1
WHERE id = #{scheduleId} AND remain_count > 0
```

`ScheduleMapper.decreaseRemain` 影响行数为 `0` 即表示余号已被抢完，直接返回「号源已约满」，不依赖先查询再判断。

### 2. 幂等防重：生成列唯一索引

```sql
active_flag TINYINT GENERATED ALWAYS AS (IF(status = 2, NULL, 1)) STORED,
UNIQUE KEY uk_user_schedule_active (user_id, schedule_id, active_flag)
```

| 预约单状态 | `active_flag` | 是否参与唯一约束 |
|---|---|---|
| 待支付（0）/ 已支付（1） | `1` | 是 → 同一用户同一排班只能有一张有效单 |
| 已取消（2） | `NULL` | 否（MySQL 唯一索引不约束 `NULL`）→ 可重新预约 |

- 接口层先 `selectCount`（只统计 `status != 2` 的有效单）快速失败；
- 并发下两个请求同时通过预判：唯一索引只让一个 `insert` 成功，另一个抛 `DuplicateKeyException`，被 `@Transactional(rollbackFor = Exception.class)` 整体回滚，**前面扣掉的号源一并撤销**。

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
    A->>DB: status = 0 才取消并回补号源
```

- `DelayLevels` 把 `appointment.timeout-minutes`（默认 30）映射到不小于目标值的最小档位，30 分钟 → `delayLevel = 16`，最大档位 2 小时；
- 消费者调用 `timeoutCancel`：`UPDATE t_appointment SET status = 2 WHERE id = ? AND status = 0`，已支付 / 已取消直接跳过，**重复消费幂等**；
- 取消成功后 `remain_count + 1` 回补号源并删除对应缓存；消费异常交给 RocketMQ 自动重试；
- 相比定时扫表 / Redis ZSet 轮询：没有轮询延迟、多实例不会重复扫、消费组可水平扩展。

### 4. 读缓存：防穿透 + 防雪崩

- key：`schedule:list:{doctorId}:{date}`，值为号源列表 JSON；
- 正常数据 TTL = `60 + 随机 0~19 秒`（随机化防止大量 key 同一时刻失效）；
- 查不到数据时缓存空字符串 `""`，TTL 30 秒（防穿透：不存在的排班不反复打库）；
- 预约 / 取消 / 超时取消都会调用 `evictCache` 主动删缓存，下次查询重新回填。

读取流程：`GET → Redis 命中则直接返回 → 未命中查 DB → 写缓存`；写入流程：`预约 / 取消 / 超时取消 → 删缓存`。

### 5. 鉴权与限流

- 登录成功签发 JWT（`sub = userId`，用户名放自定义 claim，有效期 2 小时），服务端无状态；
- `JwtInterceptor` 解析 `Authorization: Bearer <token>` → `JwtUtil.parseToken` 验签 → userId 放入 `UserContext`（ThreadLocal）→ `afterCompletion` 清理防内存泄漏；`/api/auth/**` 放行；
- `RateLimitInterceptor` 注册在鉴权之后：已登录按 `rate:limit:u:{userId}`、未登录（登录 / 注册）按 `rate:limit:ip:{ip}` 限流；
- 令牌桶用一段 Lua 脚本完成「取令牌 + 按时间补充 + 写回 + 设置 TTL」，Redis 单线程执行保证原子性；时间取 Redis `TIME`，避免多实例时钟不一致；
- 超限返回 HTTP `429`：`{"code":429,"msg":"请求太频繁，请稍后再试","data":null}`。

## 数据模型

```mermaid
erDiagram
    t_user ||--o{ t_appointment : "下单"
    t_doctor ||--o{ t_schedule : "出诊"
    t_schedule ||--o{ t_appointment : "被预约"

    t_user {
        BIGINT id PK "雪花ID"
        VARCHAR username UK "用户名"
        VARCHAR password "BCrypt 哈希"
        VARCHAR phone "手机号"
    }
    t_doctor {
        BIGINT id PK "医生ID"
        VARCHAR name "姓名"
        VARCHAR department "科室"
        VARCHAR title "职称"
    }
    t_schedule {
        BIGINT id PK "排班ID"
        BIGINT doctor_id FK "医生ID"
        DATE schedule_date "出诊日期"
        TINYINT period "1上午 2下午"
        INT total_count "总号数"
        INT remain_count "剩余号数"
    }
    t_appointment {
        BIGINT id PK "预约单ID"
        BIGINT user_id FK "用户ID"
        BIGINT schedule_id FK "排班ID"
        BIGINT doctor_id FK "医生ID"
        TINYINT status "0待支付 1已支付 2已取消"
        TINYINT active_flag "生成列：已取消为NULL"
    }
```

## 技术栈

| 技术 | 版本 | 用途 |
|---|---|---|
| Spring Boot | 3.2.5 | 基础框架、Web、校验、事务 |
| JDK | 17+ | 运行环境 |
| MyBatis-Plus | 3.5.7 | 单表 CRUD、`LambdaQueryWrapper`、雪花 ID（`ASSIGN_ID`） |
| MySQL | 8.0 | 4 张表：`t_user` / `t_doctor` / `t_schedule` / `t_appointment` |
| Redis | 6+ | 号源查询缓存（空值 + 随机 TTL）；令牌桶限流（Lua 原子脚本） |
| RocketMQ | 5.x（starter 2.3.0） | 延迟消息：30 分钟未支付自动取消 |
| jjwt | 0.12.5 | JWT 签发与校验（HS384，2 小时过期） |
| spring-security-crypto | - | BCrypt 密码哈希（只引入加密模块，不引入完整 Spring Security） |
| spring-boot-starter-validation | - | `@Valid` + `@NotBlank / @Size` 请求体校验 |
| Lombok | - | 简化实体与构造器注入代码 |

## 接口清单

统一返回结构 `{"code": 0, "msg": "success", "data": ...}`，`code = 0` 成功，失败时 `code` 为 `400`（业务 / 参数）/ `401`（未登录）/ `404`（路径不存在）/ `405`（方法不支持）/ `409`（数据冲突）/ `429`（限流）/ `500`（系统异常）。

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

```jsonc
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
| JDK 17+ / Maven 3.8+ | 构建与运行 |
| MySQL 8 | 默认 `localhost:3306`，库名 `hospital_appointment` |
| Redis 6+ | 默认 `localhost:6379` |
| RocketMQ 5.x | 先启动 NameServer（9876）与 Broker（10911） |

### 1. 建表与导入演示数据

```bash
mysql -uroot -p < sql/schema.sql
mysql -uroot -p hospital_appointment < sql/demo-data.sql
mysql -uroot -p hospital_appointment < sql/more-data.sql   # 可选，扩充数据
```

`demo-data.sql` 与 `more-data.sql` 均为 `INSERT IGNORE`，可重复执行。演示数据含 12 位医生、28 个排班（2026-12-26 ~ 2026-12-29）、39 张预约单；账号 `alice / bob / carol / david / emma ...`，密码统一 `123456`。

### 2. 修改配置

`src/main/resources/application.yml` 按本机环境调整：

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

### 3. 启动 RocketMQ

```bash
bin/mqnamesrv
bin/mqbroker -n 127.0.0.1:9876
```

Windows 可直接双击根目录 `start-all.cmd`：依次打开 NameServer、Broker、项目三个窗口（脚本里的 `MQ_HOME`、`APP_HOME` 按实际安装路径修改，三个窗口都不要关闭）。

### 4. 启动项目

```bash
mvn spring-boot:run
```

启动成功后访问 `http://localhost:8080/api/doctors` 应返回 `{"code":401,"msg":"未登录","data":null}`。

### 5. 走一遍完整链路（curl）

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

> 用 Apifox / Postman 调试时，除注册、登录外都需要在 Header 带 `Authorization: Bearer <token>`；预约单 id 是 19 位雪花数字，超出 JS 精确整数范围，复制时从响应原文取。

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
    ├── config/                           WebConfig（拦截器顺序）/ PasswordConfig（BCrypt）
    ├── controller/                       Auth / Doctor / Schedule / Appointment
    ├── dto/
    │   ├── request/                      LoginReq / RegisterReq / CreateAppointmentReq
    │   └── response/                     LoginResp / DoctorVO / ScheduleVO / AppointmentVO
    ├── entity/                           UserDO / DoctorDO / ScheduleDO / AppointmentDO
    ├── interceptor/                      JwtInterceptor（鉴权）/ RateLimitInterceptor（令牌桶）
    ├── mapper/                           UserMapper / DoctorMapper / ScheduleMapper / AppointmentMapper
    ├── service/                          接口：Auth / Doctor / Schedule / Appointment
    │   └── impl/                         实现：*ServiceImpl
    ├── mq/                               AppointmentDelayProducer / AppointmentTimeoutConsumer / DelayLevels
    └── util/                             JwtUtil
```

## 验证记录

以下为本地实测结果（MySQL 8 + Redis + RocketMQ 5.3.1）：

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
- 延迟消息在事务提交前发送：极端回滚会产生「幽灵消息」，消费端因查不到单自动跳过（幂等兜底），更稳妥是 `afterCommit` 发送或事务消息；
- 缓存删除发生在事务内，极端竞态可能短暂回填旧余量（可改延迟双删）；
- 自动化测试只有 `JwtUtilTest`，缺业务集成测试与压测；`application.yml` 中数据库密码与 JWT secret 为本地演示值。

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
| 怎么防重复预约？ | `(user_id, schedule_id, active_flag)` 唯一索引，已取消的 `active_flag` 为 `NULL` 不参与约束 |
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

<div align="center">

个人学习项目，用于练习 Spring Boot + MySQL + Redis + RocketMQ 的业务落地，欢迎交流。

</div>
