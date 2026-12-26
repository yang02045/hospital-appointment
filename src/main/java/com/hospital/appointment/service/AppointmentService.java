package com.hospital.appointment.service;

import com.hospital.appointment.dto.response.AppointmentVO;

import java.util.List;

/**
 * 预约挂号服务
 */
public interface AppointmentService {

    /** 预约挂号，返回预约单 ID */
    Long create(Long userId, Long scheduleId);

    /** 模拟支付：待支付 → 已支付 */
    void pay(Long userId, Long appointmentId);

    /** 用户主动取消：待支付 → 已取消，并回补号源 */
    void cancel(Long userId, Long appointmentId);

    /** 超时未支付自动取消（幂等，供延迟消息消费者调用） */
    boolean timeoutCancel(Long appointmentId);

    /** 我的预约列表 */
    List<AppointmentVO> listMy(Long userId);
}
