package com.hospital.appointment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hospital.appointment.entity.AppointmentDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface AppointmentMapper extends BaseMapper<AppointmentDO> {

    /** 只有「待支付」才能取消（状态机 + 幂等） */
    @Update("UPDATE t_appointment SET status = 2, update_time = NOW() WHERE id = #{id} AND status = 0")
    int cancelIfPending(@Param("id") Long id);

    /** 只有「待支付」才能支付 */
    @Update("UPDATE t_appointment SET status = 1, update_time = NOW() WHERE id = #{id} AND status = 0")
    int payIfPending(@Param("id") Long id);
}
