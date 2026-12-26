package com.hospital.appointment.common;

import lombok.Data;

/**
 * 统一返回结构：code=0 成功，非 0 失败
 * <p>
 * 成功：{"code":0,"msg":"success","data":{...}}
 * 失败：{"code":400,"msg":"您已预约过该号源","data":null}
 */
@Data
public class Result<T> {

    /** 业务状态码：0 成功，400 参数/业务错误，401 未登录，500 系统异常 */
    private int code;

    /** 提示信息 */
    private String msg;

    /** 业务数据，失败时为 null */
    private T data;

    /**
     * 成功并携带数据
     */
    public static <T> Result<T> success(T data) {
        Result<T> r = new Result<>();
        r.code = 0;
        r.msg = "success";
        r.data = data;
        return r;
    }

    /**
     * 成功但不返回数据
     */
    public static <T> Result<T> success() {
        return success(null);
    }

    /**
     * 失败：指定状态码和提示信息
     */
    public static <T> Result<T> error(int code, String msg) {
        Result<T> r = new Result<>();
        r.code = code;
        r.msg = msg;
        return r;
    }

    /**
     * 失败：默认 500 系统异常
     */
    public static <T> Result<T> error(String msg) {
        return error(500, msg);
    }
}
