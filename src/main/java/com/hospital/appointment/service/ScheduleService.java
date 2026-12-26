package com.hospital.appointment.service;

import com.hospital.appointment.dto.response.ScheduleVO;

import java.time.LocalDate;
import java.util.List;

/**
 * 号源服务
 */
public interface ScheduleService {

    /** 查询某医生某天的号源（走 Redis 缓存） */
    List<ScheduleVO> listByDoctorAndDate(Long doctorId, LocalDate date);

    /** 号源变化后删除缓存（先改库，再删缓存） */
    void evictCache(Long doctorId, LocalDate date);
}
