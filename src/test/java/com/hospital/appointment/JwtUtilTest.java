package com.hospital.appointment;

import com.hospital.appointment.util.JwtUtil;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JwtUtilTest {

    @Test
    void createAndParseToken() {
        JwtUtil jwtUtil = new JwtUtil("hospital-appointment-jwt-secret-key-please-change-2026", 3_600_000L);

        String token = jwtUtil.createToken(1001L, "alice");
        Claims claims = jwtUtil.parseToken(token);

        assertEquals("1001", claims.getSubject());
        assertEquals("alice", claims.get("username", String.class));
    }
}
