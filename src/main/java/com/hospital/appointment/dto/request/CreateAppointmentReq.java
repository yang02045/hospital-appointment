package com.hospital.appointment.dto.request;

import jakarta.validation.constraints.NotNull;

/**
 * 创建预约入参
 */
public record CreateAppointmentReq(
        @NotNull(message = "scheduleId 不能为空")
        Long scheduleId
) {
}
