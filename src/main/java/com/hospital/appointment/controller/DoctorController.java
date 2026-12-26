package com.hospital.appointment.controller;

import com.hospital.appointment.common.Result;
import com.hospital.appointment.dto.response.DoctorVO;
import com.hospital.appointment.service.DoctorService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/doctors")
@RequiredArgsConstructor
public class DoctorController {

    private final DoctorService doctorService;

    @GetMapping
    public Result<List<DoctorVO>> list(@RequestParam(required = false) String department) {
        return Result.success(doctorService.list(department));
    }
}
