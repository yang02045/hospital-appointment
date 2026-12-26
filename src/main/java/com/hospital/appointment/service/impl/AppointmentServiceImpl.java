package com.hospital.appointment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hospital.appointment.common.BizException;
import com.hospital.appointment.dto.response.AppointmentVO;
import com.hospital.appointment.entity.AppointmentDO;
import com.hospital.appointment.entity.DoctorDO;
import com.hospital.appointment.entity.ScheduleDO;
import com.hospital.appointment.mapper.AppointmentMapper;
import com.hospital.appointment.mapper.DoctorMapper;
import com.hospital.appointment.mapper.ScheduleMapper;
import com.hospital.appointment.mq.AppointmentDelayProducer;
import com.hospital.appointment.service.AppointmentService;
import com.hospital.appointment.service.ScheduleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class AppointmentServiceImpl implements AppointmentService {

    private final AppointmentMapper appointmentMapper;
    private final ScheduleMapper scheduleMapper;
    private final DoctorMapper doctorMapper;
    private final ScheduleService scheduleService;
    private final AppointmentDelayProducer delayProducer;

    @Value("${appointment.timeout-minutes:30}")
    private long timeoutMinutes;

    /**
     * 预约挂号
     * 防超卖：条件更新 remain_count > 0
     * 幂等：唯一索引 uk_user_schedule 兜底
     * 超时取消：发送 RocketMQ 延迟消息，到期后由消费者检查并取消
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long create(Long userId, Long scheduleId) {
        ScheduleDO schedule = scheduleMapper.selectById(scheduleId);
        if (schedule == null) {
            throw new BizException("号源不存在");
        }

        // 只检查「有效单」（待支付/已支付）：已取消的单不拦，允许用户重新预约同一排班
        Long existed = appointmentMapper.selectCount(new LambdaQueryWrapper<AppointmentDO>()
                .eq(AppointmentDO::getUserId, userId)
                .eq(AppointmentDO::getScheduleId, scheduleId)
                .ne(AppointmentDO::getStatus, 2));
        if (existed != null && existed > 0) {
            throw new BizException("您已预约过该号源");
        }

        // 防超卖：一条 SQL 完成「判断 + 扣减」
        int rows = scheduleMapper.decreaseRemain(scheduleId);
        if (rows == 0) {
            throw new BizException("号源已约满");
        }

        AppointmentDO appointment = new AppointmentDO();
        appointment.setUserId(userId);
        appointment.setScheduleId(scheduleId);
        appointment.setDoctorId(schedule.getDoctorId());
        appointment.setStatus(0);
        LocalDateTime now = LocalDateTime.now();
        appointment.setCreateTime(now);
        appointment.setUpdateTime(now);

        try {
            appointmentMapper.insert(appointment);
        } catch (DuplicateKeyException e) {
            // 唯一索引冲突 → 抛 RuntimeException → 事务回滚（上面扣的号源也一起回滚）
            throw new BizException("您已预约过该号源");
        }

        // 发送延迟消息：到期后消费者检查是否仍待支付，是则取消并回补号源
        delayProducer.sendDelayCancel(appointment.getId(), timeoutMinutes);

        scheduleService.evictCache(schedule.getDoctorId(), schedule.getScheduleDate());
        return appointment.getId();
    }

    /** 模拟支付：0 → 1；到期后延迟消息到达时会被 timeoutCancel 直接跳过 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void pay(Long userId, Long appointmentId) {
        getOwned(userId, appointmentId);
        int rows = appointmentMapper.payIfPending(appointmentId);
        if (rows == 0) {
            throw new BizException("当前状态不可支付");
        }
    }

    /** 用户主动取消：0 → 2，并回补号源 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long userId, Long appointmentId) {
        AppointmentDO appointment = getOwned(userId, appointmentId);
        int rows = appointmentMapper.cancelIfPending(appointmentId);
        if (rows == 0) {
            throw new BizException("当前状态不可取消");
        }
        scheduleMapper.increaseRemain(appointment.getScheduleId());

        ScheduleDO schedule = scheduleMapper.selectById(appointment.getScheduleId());
        if (schedule != null) {
            scheduleService.evictCache(schedule.getDoctorId(), schedule.getScheduleDate());
        }
    }

    /** 延迟消息到期检查：仍待支付则取消 + 回补号源；已支付/已取消直接跳过（幂等） */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean timeoutCancel(Long appointmentId) {
        AppointmentDO appointment = appointmentMapper.selectById(appointmentId);
        if (appointment == null || !Objects.equals(appointment.getStatus(), 0)) {
            return false;
        }
        int rows = appointmentMapper.cancelIfPending(appointmentId);
        if (rows == 0) {
            return false;
        }
        scheduleMapper.increaseRemain(appointment.getScheduleId());

        ScheduleDO schedule = scheduleMapper.selectById(appointment.getScheduleId());
        if (schedule != null) {
            scheduleService.evictCache(schedule.getDoctorId(), schedule.getScheduleDate());
        }
        return true;
    }

    @Override
    public List<AppointmentVO> listMy(Long userId) {
        List<AppointmentDO> list = appointmentMapper.selectList(new LambdaQueryWrapper<AppointmentDO>()
                .eq(AppointmentDO::getUserId, userId)
                .orderByDesc(AppointmentDO::getCreateTime));

        List<AppointmentVO> result = new ArrayList<>();
        for (AppointmentDO a : list) {
            ScheduleDO schedule = scheduleMapper.selectById(a.getScheduleId());
            DoctorDO doctor = schedule == null ? null : doctorMapper.selectById(schedule.getDoctorId());
            result.add(AppointmentVO.from(a, schedule, doctor));
        }
        return result;
    }

    private AppointmentDO getOwned(Long userId, Long appointmentId) {
        AppointmentDO appointment = appointmentMapper.selectById(appointmentId);
        if (appointment == null || !Objects.equals(appointment.getUserId(), userId)) {
            throw new BizException("预约单不存在");
        }
        return appointment;
    }
}
