package com.hospital.appointment.dto.response;

import com.hospital.appointment.entity.DoctorDO;

/**
 * 医生列表出参（不直接暴露数据库实体）
 */
public record DoctorVO(
        Long id,
        String name,
        String department,
        String title
) {
    public static DoctorVO from(DoctorDO doctor) {
        return new DoctorVO(doctor.getId(), doctor.getName(), doctor.getDepartment(), doctor.getTitle());
    }
}
