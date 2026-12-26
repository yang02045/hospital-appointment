package com.hospital.appointment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.appointment.dto.response.ScheduleVO;
import com.hospital.appointment.entity.DoctorDO;
import com.hospital.appointment.entity.ScheduleDO;
import com.hospital.appointment.mapper.DoctorMapper;
import com.hospital.appointment.mapper.ScheduleMapper;
import com.hospital.appointment.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class ScheduleServiceImpl implements ScheduleService {

    private static final String CACHE_KEY_PREFIX = "schedule:list:";
    private static final long CACHE_TTL_SECONDS = 60;

    private final ScheduleMapper scheduleMapper;
    private final DoctorMapper doctorMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /**
     * 查某医生某天的号源，先查 Redis 缓存：
     * - 命中空字符串 → 空值缓存（防穿透）
     * - 未命中 → 查 DB → 回填缓存（随机 TTL，防雪崩）
     */
    @Override
    public List<ScheduleVO> listByDoctorAndDate(Long doctorId, LocalDate date) {
        String key = CACHE_KEY_PREFIX + doctorId + ":" + date;
        String cached = redisTemplate.opsForValue().get(key);
        if (cached != null) {
            if (cached.isEmpty()) {
                return List.of();
            }
            return readFromCache(cached);
        }

        List<ScheduleDO> schedules = scheduleMapper.selectList(new LambdaQueryWrapper<ScheduleDO>()
                .eq(ScheduleDO::getDoctorId, doctorId)
                .eq(ScheduleDO::getScheduleDate, date)
                .orderByAsc(ScheduleDO::getPeriod));

        if (schedules.isEmpty()) {
            redisTemplate.opsForValue().set(key, "", 30, TimeUnit.SECONDS);
            return List.of();
        }

        DoctorDO doctor = doctorMapper.selectById(doctorId);
        String doctorName = doctor == null ? "" : doctor.getName();
        List<ScheduleVO> result = schedules.stream()
                .map(s -> ScheduleVO.from(s, doctorName))
                .toList();

        try {
            long ttl = CACHE_TTL_SECONDS + ThreadLocalRandom.current().nextInt(20);
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(result), ttl, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            // 序列化失败不影响主流程
        }
        return result;
    }

    @Override
    public void evictCache(Long doctorId, LocalDate date) {
        if (doctorId == null || date == null) {
            return;
        }
        redisTemplate.delete(CACHE_KEY_PREFIX + doctorId + ":" + date);
    }

    private List<ScheduleVO> readFromCache(String cached) {
        try {
            return objectMapper.readValue(cached, new TypeReference<List<ScheduleVO>>() {
            });
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }
}
