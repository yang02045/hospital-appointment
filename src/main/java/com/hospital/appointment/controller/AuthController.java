package com.hospital.appointment.controller;

import com.hospital.appointment.common.Result;
import com.hospital.appointment.dto.request.LoginReq;
import com.hospital.appointment.dto.request.RegisterReq;
import com.hospital.appointment.dto.response.LoginResp;
import com.hospital.appointment.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/register")
    public Result<Void> register(@RequestBody @Valid RegisterReq req) {
        authService.register(req);
        return Result.success();
    }

    @PostMapping("/login")
    public Result<LoginResp> login(@RequestBody @Valid LoginReq req) {
        return Result.success(new LoginResp(authService.login(req)));
    }
}
