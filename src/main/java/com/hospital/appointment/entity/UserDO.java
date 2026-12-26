package com.hospital.appointment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户表实体（对应 t_user）
 */
@Data
@TableName("t_user")
public class UserDO {

    /** 雪花算法生成 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String username;

    /** BCrypt 加密后的密码 */
    private String password;

    private String phone;

    private LocalDateTime createTime;
}
