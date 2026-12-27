# 医院预约挂号系统

基于 Spring Boot 3 的医院预约挂号后端项目，实现了从注册登录、查询医生和号源、预约挂号，到支付、取消预约的完整流程。预约后 30 分钟未支付，会通过 RocketMQ 延迟消息自动取消并释放号源。

## 技术栈

- Spring Boot 3.2.5、JDK 17
- MyBatis-Plus 3.5.7、MySQL 8.0
- Redis（号源缓存、令牌桶限流）
- RocketMQ 5.x（延迟消息，超时自动取消）
- JWT（jjwt 0.12.5）+ BCrypt（密码加密）
- spring-boot-starter-validation（参数校验）

## 功能清单

| 方法 | 路径 | 说明 | 需要 token |
|---|---|---|---|
| POST | `/api/auth/register` | 注册 | 否 |
| POST | `/api/auth/login` | 登录，返回 JWT | 否 |
| GET | `/api/doctors` | 查询医生列表（可按科室筛选） | 是 |
| GET | `/api/schedules` | 查询某医生某天的号源 | 是 |
| POST | `/api/appointments` | 预约挂号 | 是 |
| POST | `/api/appointments/{id}/pay` | 支付 | 是 |
| POST | `/api/appointments/{id}/cancel` | 取消预约 | 是 |
| GET | `/api/appointments/my` | 我的预约列表 | 是 |

统一返回结构：

```json
{"code": 0, "msg": "success", "data": {}}
```

`code` 为 0 表示成功，失败时为 400 / 401 / 404 / 405 / 409 / 429 / 500。

## 核心设计

**1. 防超卖**

扣减号源用一条带条件的 SQL，判断和扣减在一次操作中完成：

```sql
UPDATE t_schedule
SET remain_count = remain_count - 1
WHERE id = ? AND remain_count > 0
```

影响行数为 0 说明号源已满，直接返回「号源已约满」。

**2. 防止重复预约**

`t_appointment` 表增加了生成列 `active_flag`，并建立唯一索引：

```sql
active_flag TINYINT GENERATED ALWAYS AS (IF(status = 2, NULL, 1)) STORED,
UNIQUE KEY uk_user_schedule_active (user_id, schedule_id, active_flag)
```

待支付和已支付的单 `active_flag = 1`，参与唯一约束，保证同一用户同一排班只有一张有效单；已取消的单 `active_flag = NULL`，不受唯一约束，所以取消后可以重新预约。并发插入冲突时抛出 `DuplicateKeyException`，事务回滚，前面扣掉的号源一并恢复。

**3. 超时未支付自动取消**

创建预约单后发送一条 RocketMQ 延迟消息（topic：`appointment-delay-cancel`，30 分钟对应 `delayLevel = 16`）。到期后消费者执行：

```sql
UPDATE t_appointment SET status = 2 WHERE id = ? AND status = 0
```

已支付或已取消的单不会被重复处理，之后回补号源并删除对应的号源缓存。

**4. 号源缓存**

号源查询结果缓存在 Redis，key 为 `schedule:list:{doctorId}:{date}`。正常数据 TTL 为 60 秒加 0~19 秒随机值，防止缓存同时失效；查不到数据时缓存空字符串 30 秒，TTL 为 30 秒，防止穿透。预约、取消、超时取消后主动删除缓存。

**5. 登录鉴权**

登录成功后签发 JWT（HS384，有效期 2 小时），请求时在 Header 中携带 `Authorization: Bearer <token>`。`JwtInterceptor` 校验通过后将 userId 放入 `UserContext`（ThreadLocal），请求结束后清理。除 `/api/auth/**` 外，所有 `/api/**` 接口都需要登录。

**6. 令牌桶限流**

`RateLimitInterceptor` 使用 Redis + Lua 实现令牌桶（桶容量 10，每秒补充 5 个令牌）。已登录用户按 userId 限流，未登录用户按 IP 限流，超出限制返回 HTTP 429：

```json
{"code": 429, "msg": "请求太频繁，请稍后再试", "data": null}
```

## 数据库表

| 表名 | 说明 |
|---|---|
| `t_user` | 用户表，用户名唯一，密码为 BCrypt 哈希 |
| `t_doctor` | 医生表，包含姓名、科室、职称 |
| `t_schedule` | 排班表，包含出诊日期、上午/下午、总号数、剩余号数 |
| `t_appointment` | 预约单表，status：0 待支付，1 已支付，2 已取消 |

## 快速开始

环境要求：JDK 17+、Maven、MySQL 8、Redis、RocketMQ 5.x。

**1. 初始化数据库**

```bash
mysql -uroot -p < sql/schema.sql
mysql -uroot -p hospital_appointment < sql/demo-data.sql
mysql -uroot -p hospital_appointment < sql/more-data.sql   # 可选，扩充演示数据
```

演示数据包含 12 位医生、28 个排班（2026-12-26 至 2026-12-29）、39 张预约单。演示账号有 `alice`、`bob`、`carol`、`david`、`emma` 等，密码都是 `123456`。

**2. 修改配置**

在 `src/main/resources/application.yml` 中修改数据库账号密码、Redis 地址和 RocketMQ NameServer 地址。

**3. 启动 RocketMQ**

```bash
bin/mqnamesrv
bin/mqbroker -n 127.0.0.1:9876
```

Windows 下可以直接双击项目根目录的 `start-all.cmd`，会依次打开 NameServer、Broker 和项目三个窗口，窗口不要关闭。脚本里的 `MQ_HOME` 和 `APP_HOME` 按本机路径修改。

**4. 启动项目**

```bash
mvn spring-boot:run
```

启动后访问 `http://localhost:8080/api/doctors`，返回 `{"code":401,"msg":"未登录","data":null}` 说明启动成功。

**5. 调用示例**

```bash
BASE=http://localhost:8080

# 登录
TOKEN=$(curl -s -X POST $BASE/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"david","password":"123456"}' \
  | sed -E 's/.*"token":"([^"]+)".*/\1/')

# 查医生
curl -s "$BASE/api/doctors?department=骨科" -H "Authorization: Bearer $TOKEN"

# 查号源
curl -s "$BASE/api/schedules?doctorId=6&date=2026-12-26" -H "Authorization: Bearer $TOKEN"

# 预约（scheduleId 从上一步返回结果中取）
curl -s -X POST $BASE/api/appointments -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"scheduleId":10}'

# 支付（预约单 id 从预约接口返回的 data 中取）
curl -s -X POST $BASE/api/appointments/{预约单id}/pay -H "Authorization: Bearer $TOKEN"

# 我的预约
curl -s $BASE/api/appointments/my -H "Authorization: Bearer $TOKEN"
```

## 项目结构

```
hospital-appointment/
├── pom.xml
├── start-all.cmd                  # Windows 一键启动脚本
├── sql/
│   ├── schema.sql                 # 建库建表
│   ├── demo-data.sql              # 基础演示数据
│   └── more-data.sql              # 扩充演示数据
└── src/main/java/com/hospital/appointment/
    ├── AppointmentApplication.java
    ├── common/                    # Result、BizException、GlobalExceptionHandler、UserContext
    ├── config/                    # WebConfig、PasswordConfig
    ├── controller/                # AuthController、DoctorController、ScheduleController、AppointmentController
    ├── dto/request/               # 请求参数：LoginReq、RegisterReq、CreateAppointmentReq
    ├── dto/response/              # 返回对象：LoginResp、DoctorVO、ScheduleVO、AppointmentVO
    ├── entity/                    # 实体：UserDO、DoctorDO、ScheduleDO、AppointmentDO
    ├── interceptor/               # JwtInterceptor、RateLimitInterceptor
    ├── mapper/                    # Mapper 接口
    ├── mq/                        # 延迟消息生产者、消费者、延迟档位映射
    ├── service/                   # Service 接口
    │   └── impl/                  # Service 实现
    └── util/                      # JwtUtil
```

## 已知问题与待改进

- JWT 没有退出登录和黑名单机制，token 只能等 2 小时自然过期；
- 没有角色权限，医生和排班数据目前只能直接操作数据库；
- 支付是模拟状态流转，没有接入真实支付；
- 雪花 ID 是 19 位 Long，直接返回给前端会丢精度，应该序列化成字符串；
- 延迟消息在事务提交前发送，极端情况下会产生无效消息（消费端查不到预约单会跳过）；
- 单元测试只有 `JwtUtilTest`，缺少业务集成测试；
- 配置文件里的数据库密码和 JWT 密钥是本地演示值，正式使用需要改成环境变量。
