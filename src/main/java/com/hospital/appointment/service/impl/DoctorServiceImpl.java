package com.hospital.appointment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hospital.appointment.dto.response.DoctorVO;
import com.hospital.appointment.entity.DoctorDO;
import com.hospital.appointment.mapper.DoctorMapper;
import com.hospital.appointment.service.DoctorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
@RequiredArgsConstructor
public class DoctorServiceImpl implements DoctorService {

    private final DoctorMapper doctorMapper;

    @Override
    public List<DoctorVO> list(String department) {
        LambdaQueryWrapper<DoctorDO> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(department)) {
            wrapper.eq(DoctorDO::getDepartment, department);
        }
        wrapper.orderByAsc(DoctorDO::getId);
        return doctorMapper.selectList(wrapper).stream()
                .map(DoctorVO::from)
                .toList();
    }
}
