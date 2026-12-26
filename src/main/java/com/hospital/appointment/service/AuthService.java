package com.hospital.appointment.service;

import com.hospital.appointment.dto.request.LoginReq;
import com.hospital.appointment.dto.request.RegisterReq;

/**
 * 认证服务
 */
public interface AuthService {

    /** 注册 */
    void register(RegisterReq req);

    /** 登录，成功返回 JWT */
    String login(LoginReq req);
}
