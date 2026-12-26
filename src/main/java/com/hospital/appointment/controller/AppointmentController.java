package com.hospital.appointment.controller;

import com.hospital.appointment.common.Result;
import com.hospital.appointment.common.UserContext;
import com.hospital.appointment.dto.request.CreateAppointmentReq;
import com.hospital.appointment.dto.response.AppointmentVO;
import com.hospital.appointment.service.AppointmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/appointments")
@RequiredArgsConstructor
public class AppointmentController {

    private final AppointmentService appointmentService;

    /** 预约挂号 */
    @PostMapping
    public Result<Long> create(@RequestBody @Valid CreateAppointmentReq req) {
        return Result.success(appointmentService.create(UserContext.getUserId(), req.scheduleId()));
    }

    /** 模拟支付 */
    @PostMapping("/{id}/pay")
    public Result<Void> pay(@PathVariable Long id) {
        appointmentService.pay(UserContext.getUserId(), id);
        return Result.success();
    }

    /** 取消预约 */
    @PostMapping("/{id}/cancel")
    public Result<Void> cancel(@PathVariable Long id) {
        appointmentService.cancel(UserContext.getUserId(), id);
        return Result.success();
    }

    /** 我的预约 */
    @GetMapping("/my")
    public Result<List<AppointmentVO>> my() {
        return Result.success(appointmentService.listMy(UserContext.getUserId()));
    }
}
