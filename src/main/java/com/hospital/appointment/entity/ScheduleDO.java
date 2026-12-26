package com.hospital.appointment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 排班/号源表实体（对应 t_schedule）
 */
@Data
@TableName("t_schedule")
public class ScheduleDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long doctorId;

    private LocalDate scheduleDate;

    /** 1 上午，2 下午 */
    private Integer period;

    private Integer totalCount;

    private Integer remainCount;

    private LocalDateTime createTime;
}
