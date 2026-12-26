package com.hospital.appointment.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.appointment.common.Result;
import com.hospital.appointment.common.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

/**
 * 令牌桶限流拦截器（Redis + Lua 原子实现）
 * <p>
 * 规则：桶容量 10 个令牌，每秒补充 5 个。
 * 登录用户按 userId 限流，未登录（登录/注册）按 IP 限流。
 * 令牌不够时返回 HTTP 429 + {"code":429,"msg":"请求太频繁，请稍后再试"}。
 */
@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    /** 桶容量：允许的最大突发请求数 */
    private static final long CAPACITY = 10;

    /** 每秒补充的令牌数（即长期平均 QPS 上限） */
    private static final long RATE = 5;

    /**
     * 令牌桶 Lua 脚本：
     * KEYS[1] = 桶的 key（Hash：tokens 当前令牌数、ts 上次补充时间）
     * ARGV[1] = 容量，ARGV[2] = 每秒补充速率
     * 用 Redis 的 TIME 命令取时间，避免多台服务器时钟不一致
     */
    private static final DefaultRedisScript<Long> TOKEN_BUCKET_SCRIPT = new DefaultRedisScript<>("""
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local rate = tonumber(ARGV[2])
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            local bucket = redis.call('HMGET', key, 'tokens', 'ts')
            local tokens = tonumber(bucket[1])
            local ts = tonumber(bucket[2])
            if tokens == nil then
                tokens = capacity
                ts = now
            end
            local delta = math.max(0, now - ts) / 1000.0
            tokens = math.min(capacity, tokens + delta * rate)
            local allowed = 0
            if tokens >= 1 then
                tokens = tokens - 1
                allowed = 1
            end
            redis.call('HMSET', key, 'tokens', tokens, 'ts', now)
            redis.call('EXPIRE', key, math.ceil(capacity / rate) + 1)
            return allowed
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        Long userId = UserContext.getUserId();
        String dimension = userId != null ? "u:" + userId : "ip:" + request.getRemoteAddr();
        String key = "rate:limit:" + dimension;

        Long allowed = redisTemplate.execute(TOKEN_BUCKET_SCRIPT, List.of(key),
                String.valueOf(CAPACITY), String.valueOf(RATE));
        if (allowed != null && allowed == 1L) {
            return true;
        }

        response.setStatus(429);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(Result.error(429, "请求太频繁，请稍后再试")));
        return false;
    }
}
