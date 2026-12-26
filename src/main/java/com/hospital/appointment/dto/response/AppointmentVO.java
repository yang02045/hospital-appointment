package com.hospital.appointment.dto.response;

import com.hospital.appointment.entity.AppointmentDO;
import com.hospital.appointment.entity.DoctorDO;
import com.hospital.appointment.entity.ScheduleDO;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 我的预约列表出参
 */
public record AppointmentVO(
        Long id,
        Long scheduleId,
        Long doctorId,
        String doctorName,
        String department,
        LocalDate scheduleDate,
        Integer period,
        Integer status,
        LocalDateTime createTime
) {
    public static AppointmentVO from(AppointmentDO appointment, ScheduleDO schedule, DoctorDO doctor) {
        return new AppointmentVO(
                appointment.getId(),
                appointment.getScheduleId(),
                appointment.getDoctorId(),
                doctor == null ? "" : doctor.getName(),
                doctor == null ? "" : doctor.getDepartment(),
                schedule == null ? null : schedule.getScheduleDate(),
                schedule == null ? null : schedule.getPeriod(),
                appointment.getStatus(),
                appointment.getCreateTime());
    }
}
