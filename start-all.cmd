@echo off
chcp 65001 >nul
rem =====================================================
rem One-click start: RocketMQ NameServer -> Broker -> hospital app
rem Requires: MySQL (3306), Redis (6379) already running
rem =====================================================

set MQ_HOME=C:\rocketmq\rocketmq-all-5.3.1-bin-release
set APP_HOME=C:\Users\Lenovo\Desktop\hospital-appointment

start "rocketmq-namesrv" cmd /k "cd /d %MQ_HOME%\bin && mqnamesrv.cmd"
ping -n 4 127.0.0.1 >nul

start "rocketmq-broker" cmd /k "cd /d %MQ_HOME%\bin && mqbroker.cmd -n 127.0.0.1:9876 -c ../conf/broker-hospital.conf"
ping -n 7 127.0.0.1 >nul

start "hospital-appointment" cmd /k "cd /d %APP_HOME% && mvn -DskipTests spring-boot:run"

echo.
echo Started: NameServer(9876), Broker(10911), App(8080). Keep the popped-up windows open!
echo Wait about 15s, then open http://localhost:8080/api/doctors (should return 401 JSON, meaning app is up).
