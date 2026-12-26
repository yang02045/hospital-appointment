package com.hospital.appointment.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/**
 * 预约超时取消延迟消息生产者
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AppointmentDelayProducer {

    /** 延迟取消主题 */
    public static final String TOPIC = "appointment-delay-cancel";

    private final RocketMQTemplate rocketMQTemplate;

    /**
     * 发送延迟消息，消息体为预约单 ID
     *
     * @param appointmentId  预约单 ID
     * @param timeoutMinutes 延迟分钟数（映射到 RocketMQ 延迟档位）
     */
    public void sendDelayCancel(Long appointmentId, long timeoutMinutes) {
        int delayLevel = DelayLevels.ofMinutes(timeoutMinutes);
        Message<String> message = MessageBuilder.withPayload(String.valueOf(appointmentId)).build();
        rocketMQTemplate.syncSend(TOPIC, message, 3000, delayLevel);
        log.info("发送延迟取消消息成功 appointmentId={}, delayLevel={}, timeoutMinutes={}",
                appointmentId, delayLevel, timeoutMinutes);
    }
}
