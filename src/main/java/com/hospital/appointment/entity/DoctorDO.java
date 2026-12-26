package com.hospital.appointment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 医生表实体（对应 t_doctor）
 */
@Data
@TableName("t_doctor")
public class DoctorDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String name;

    private String department;

    private String title;

    private LocalDateTime createTime;
}
