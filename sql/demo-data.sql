
USE hospital_appointment;
SET NAMES utf8mb4;

-- 1. 用户（密码统一 123456）
INSERT IGNORE INTO t_user (id, username, password, phone) VALUES
(2136697358474481665, 'alice', '$2a$10$89zR0mGHGeeK52BUKLb/iusfCVx6UfQ2cyLJ/kxBU/Wr56aGA7NpO', '13800000000'),
(2136702832024424449, 'bob',   '$2a$10$AnHzl2YA.w4R.Tzc1d7YUuyVcZdRwrm5kk2KAQXNRfZHFlqPfcgkq', '13900000001'),
(2136702833173663745, 'carol', '$2a$10$JyShl/hPtwb/TzBEPPXlYer1M916H3GA/KkmdTPy6OWhJ3BnHve4O', '13900000002');

-- 2. 医生（1~3 为项目自带，4~5 为新增）
INSERT IGNORE INTO t_doctor (id, name, department, title) VALUES
(1, '张医生', '内科',   '主任医师'),
(2, '李医生', '呼吸科', '副主任医师'),
(3, '王医生', '外科',   '主任医师'),
(4, '赵医生', '内科',   '主治医师'),
(5, '孙医生', '儿科',   '副主任医师');

-- 3. 排班 / 号源（period：1 上午 2 下午）
--    remain_count 与下面的预约单保持一致：
--    1 号 19/20（alice 待支付占用 1 个）、5 号 4/5（bob 已支付占用 1 个）
--    6 号 10/10（carol 取消已回补）、9 号 0/1（bob 待支付占用，已约满）
INSERT IGNORE INTO t_schedule (id, doctor_id, schedule_date, period, total_count, remain_count) VALUES
(1, 1, '2026-12-26', 1, 20, 19),
(2, 1, '2026-12-26', 2, 20, 20),
(3, 2, '2026-12-26', 1, 15, 15),
(4, 3, '2026-12-26', 1, 10, 10),
(5, 4, '2026-12-26', 1,  5,  4),
(6, 5, '2026-12-26', 2, 10, 10),
(7, 1, '2026-12-27', 1, 20, 20),
(8, 4, '2026-12-27', 2,  5,  5),
(9, 5, '2026-12-27', 1,  1,  0);

-- 4. 预约单（覆盖三种状态：0 待支付、1 已支付、2 已取消）
INSERT IGNORE INTO t_appointment (id, user_id, schedule_id, doctor_id, status, create_time, update_time) VALUES
-- alice 待支付 30 分钟未付 → 会被超时取消
(2136701056034476033, 2136697358474481665, 1, 1, 0, '2026-12-26 13:50:04', '2026-12-26 13:50:04'),
-- bob 已支付
(2136702880678350849, 2136702832024424449, 5, 4, 1, '2026-12-26 13:57:19', '2026-12-26 13:57:20'),
-- bob 待支付（9 号排班仅 1 个号）
(2136702921270824961, 2136702832024424449, 9, 5, 0, '2026-12-26 13:57:29', '2026-12-26 13:57:29'),
-- carol 主动取消，号源已回补
(2136702925712592898, 2136702833173663745, 6, 5, 2, '2026-12-26 13:57:30', '2026-12-26 13:57:30');

-- 5. 导入结果核对
SELECT '--- 用户 ---' AS section;
SELECT id, username, phone, create_time FROM t_user ORDER BY create_time;

SELECT '--- 医生 ---' AS section;
SELECT id, name, department, title FROM t_doctor ORDER BY id;

SELECT '--- 排班号源 ---' AS section;
SELECT id, doctor_id, schedule_date, period, total_count, remain_count FROM t_schedule ORDER BY id;

SELECT '--- 预约单 ---' AS section;
SELECT a.id, u.username, a.schedule_id, a.doctor_id, a.status,
       CASE a.status WHEN 0 THEN '待支付' WHEN 1 THEN '已支付' WHEN 2 THEN '已取消' END AS status_desc,
       a.create_time, a.update_time
FROM t_appointment a JOIN t_user u ON u.id = a.user_id
ORDER BY a.create_time;

SELECT '--- 对账：每个号源 total - remain 应等于有效预约数(0/1) ---' AS section;
SELECT s.id AS schedule_id, s.total_count, s.remain_count,
       (s.total_count - s.remain_count) AS deducted,
       SUM(CASE WHEN a.status IN (0, 1) THEN 1 ELSE 0 END) AS active_rows
FROM t_schedule s LEFT JOIN t_appointment a ON a.schedule_id = s.id
GROUP BY s.id, s.total_count, s.remain_count
ORDER BY s.id;
