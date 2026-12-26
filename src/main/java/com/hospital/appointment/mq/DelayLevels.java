package com.hospital.appointment.mq;

import java.util.concurrent.TimeUnit;

/**
 * RocketMQ 4.x/5.x 延迟消息固定档位（共 18 档），把业务上的分钟数映射为 delayLevel。
 */
public final class DelayLevels {

    /** 各延迟等级对应的毫秒数，下标 i 对应 delayLevel = i + 1 */
    private static final long[] LEVEL_MILLIS = {
            TimeUnit.SECONDS.toMillis(1),
            TimeUnit.SECONDS.toMillis(5),
            TimeUnit.SECONDS.toMillis(10),
            TimeUnit.SECONDS.toMillis(30),
            TimeUnit.MINUTES.toMillis(1),
            TimeUnit.MINUTES.toMillis(2),
            TimeUnit.MINUTES.toMillis(3),
            TimeUnit.MINUTES.toMillis(4),
            TimeUnit.MINUTES.toMillis(5),
            TimeUnit.MINUTES.toMillis(6),
            TimeUnit.MINUTES.toMillis(7),
            TimeUnit.MINUTES.toMillis(8),
            TimeUnit.MINUTES.toMillis(9),
            TimeUnit.MINUTES.toMillis(10),
            TimeUnit.MINUTES.toMillis(20),
            TimeUnit.MINUTES.toMillis(30),
            TimeUnit.HOURS.toMillis(1),
            TimeUnit.HOURS.toMillis(2)
    };

    private DelayLevels() {
    }

    /**
     * 取不小于目标延迟的最小档位；超过最大档位（2 小时）按最大档位处理。
     * 默认 30 分钟 → delayLevel = 16。
     */
    public static int ofMinutes(long minutes) {
        long target = TimeUnit.MINUTES.toMillis(minutes);
        for (int i = 0; i < LEVEL_MILLIS.length; i++) {
            if (LEVEL_MILLIS[i] >= target) {
                return i + 1;
            }
        }
        return LEVEL_MILLIS.length;
    }
}
