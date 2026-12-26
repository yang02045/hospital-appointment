-- =====================================================
-- 医院预约挂号系统 建表脚本
-- MySQL 8，执行前先建库
-- =====================================================
CREATE DATABASE IF NOT EXISTS hospital_appointment DEFAULT CHARSET utf8mb4;
USE hospital_appointment;

-- 用户表
CREATE TABLE IF NOT EXISTS t_user
(
    id          BIGINT       NOT NULL COMMENT '用户ID（雪花算法）',
    username    VARCHAR(50)  NOT NULL COMMENT '用户名',
    password    VARCHAR(100) NOT NULL COMMENT '密码（BCrypt 加密）',
    phone       VARCHAR(20)  DEFAULT NULL COMMENT '手机号',
    create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

-- 医生表
CREATE TABLE IF NOT EXISTS t_doctor
(
    id          BIGINT      NOT NULL COMMENT '医生ID',
    name        VARCHAR(50) NOT NULL COMMENT '医生姓名',
    department  VARCHAR(50) NOT NULL COMMENT '科室',
    title       VARCHAR(50) DEFAULT NULL COMMENT '职称',
    create_time DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_department (department)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '医生表';

-- 排班/号源表
CREATE TABLE IF NOT EXISTS t_schedule
(
    id             BIGINT  NOT NULL COMMENT '排班ID',
    doctor_id      BIGINT  NOT NULL COMMENT '医生ID',
    schedule_date  DATE    NOT NULL COMMENT '出诊日期',
    period         TINYINT NOT NULL COMMENT '1上午 2下午',
    total_count    INT     NOT NULL COMMENT '总号数',
    remain_count   INT     NOT NULL COMMENT '剩余号数',
    create_time    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_doctor_date (doctor_id, schedule_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '排班号源表';

-- 预约单表
-- 关键：uk_user_schedule_active 唯一索引（含生成列 active_flag）——
--   有效单（0待支付/1已支付）active_flag = 1，已取消（2）为 NULL；
--   MySQL 唯一索引不约束 NULL，所以：同一用户同一排班最多只有一张有效单（幂等兜底），
--   而取消之后可以重新预约同一排班。
CREATE TABLE IF NOT EXISTS t_appointment
(
    id          BIGINT   NOT NULL COMMENT '预约单ID（雪花算法）',
    user_id     BIGINT   NOT NULL COMMENT '用户ID',
    schedule_id BIGINT   NOT NULL COMMENT '排班ID',
    doctor_id   BIGINT   NOT NULL COMMENT '医生ID',
    status      TINYINT  NOT NULL DEFAULT 0 COMMENT '0待支付 1已支付 2已取消',
    active_flag TINYINT GENERATED ALWAYS AS (IF(status = 2, NULL, 1)) STORED COMMENT '有效单标记：已取消为NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_schedule_active (user_id, schedule_id, active_flag),
    KEY idx_user (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '预约单表';


