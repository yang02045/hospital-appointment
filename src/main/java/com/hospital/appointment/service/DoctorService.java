package com.hospital.appointment.service;

import com.hospital.appointment.dto.response.DoctorVO;

import java.util.List;

/**
 * 医生服务
 */
public interface DoctorService {

    /** 医生列表，department 可为空 */
    List<DoctorVO> list(String department);
}
