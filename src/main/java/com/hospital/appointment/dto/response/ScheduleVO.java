package com.hospital.appointment.dto.response;

import com.hospital.appointment.entity.ScheduleDO;

import java.time.LocalDate;

/**
 * 号源列表出参
 */
public record ScheduleVO(
        Long id,
        Long doctorId,
        String doctorName,
        LocalDate scheduleDate,
        Integer period,
        Integer totalCount,
        Integer remainCount
) {
    public static ScheduleVO from(ScheduleDO schedule, String doctorName) {
        return new ScheduleVO(
                schedule.getId(),
                schedule.getDoctorId(),
                doctorName,
                schedule.getScheduleDate(),
                schedule.getPeriod(),
                schedule.getTotalCount(),
                schedule.getRemainCount());
    }
}
