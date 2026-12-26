package com.hospital.appointment.mq;

import com.hospital.appointment.service.AppointmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

/**
 * 延迟消息消费者：消息到期后检查预约单是否仍待支付，是则取消并回补号源。
 * 已支付 / 已取消的消息会被幂等跳过；处理异常时抛出，由 RocketMQ 重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
        topic = AppointmentDelayProducer.TOPIC,
        consumerGroup = "hospital-appointment-delay-cancel-consumer")
public class AppointmentTimeoutConsumer implements RocketMQListener<String> {

    private final AppointmentService appointmentService;

    @Override
    public void onMessage(String message) {
        Long appointmentId = Long.valueOf(message);
        boolean canceled = appointmentService.timeoutCancel(appointmentId);
        log.info("处理延迟取消消息 appointmentId={}, 本次是否取消={}", appointmentId, canceled);
    }
}
