package com.hospital.appointment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hospital.appointment.entity.ScheduleDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface ScheduleMapper extends BaseMapper<ScheduleDO> {

    /**
     * 扣减号源：remain_count > 0 才能扣成功。
     * 一条 SQL 完成「判断 + 扣减」，靠 InnoDB 行锁保证并发下不超卖。
     */
    @Update("UPDATE t_schedule SET remain_count = remain_count - 1 WHERE id = #{scheduleId} AND remain_count > 0")
    int decreaseRemain(@Param("scheduleId") Long scheduleId);

    /** 回补号源：不能超过 total_count */
    @Update("UPDATE t_schedule SET remain_count = remain_count + 1 WHERE id = #{scheduleId} AND remain_count < total_count")
    int increaseRemain(@Param("scheduleId") Long scheduleId);
}
