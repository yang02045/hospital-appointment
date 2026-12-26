package com.hospital.appointment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hospital.appointment.common.BizException;
import com.hospital.appointment.dto.request.LoginReq;
import com.hospital.appointment.dto.request.RegisterReq;
import com.hospital.appointment.entity.UserDO;
import com.hospital.appointment.mapper.UserMapper;
import com.hospital.appointment.service.AuthService;
import com.hospital.appointment.util.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    @Override
    public void register(RegisterReq req) {
        Long count = userMapper.selectCount(new LambdaQueryWrapper<UserDO>()
                .eq(UserDO::getUsername, req.username()));
        if (count != null && count > 0) {
            throw new BizException("用户名已存在");
        }

        UserDO user = new UserDO();
        user.setUsername(req.username());
        user.setPassword(passwordEncoder.encode(req.password()));  // BCrypt 加盐哈希
        user.setPhone(req.phone());
        user.setCreateTime(LocalDateTime.now());
        userMapper.insert(user);
    }

    @Override
    public String login(LoginReq req) {
        UserDO user = userMapper.selectOne(new LambdaQueryWrapper<UserDO>()
                .eq(UserDO::getUsername, req.username()));
        if (user == null || !passwordEncoder.matches(req.password(), user.getPassword())) {
            throw new BizException("用户名或密码错误");
        }
        return jwtUtil.createToken(user.getId(), user.getUsername());
    }
}
