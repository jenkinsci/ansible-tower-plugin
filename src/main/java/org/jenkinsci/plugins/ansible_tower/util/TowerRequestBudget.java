package org.jenkinsci.plugins.ansible_tower.util;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One logical HTTP request: attempts, authentication and backoff share its deadline. */
final class TowerRequestBudget {
    private final LongSupplier clock;
    private final long started;
    private final long durationNanos;
    private int failures;
    private volatile boolean expired;

    TowerRequestBudget(int seconds) {
        this(seconds, System::nanoTime);
    }

    TowerRequestBudget(int seconds, LongSupplier clock) {
        this(clock, seconds * 1000L);
    }

    private TowerRequestBudget(LongSupplier clock, long milliseconds) {
        this.clock = clock;
        this.started = clock.getAsLong();
        this.durationNanos = TimeUnit.MILLISECONDS.toNanos(milliseconds);
    }

    TowerRequestBudget limitToMillis(long milliseconds) {
        return new TowerRequestBudget(clock, Math.min(milliseconds, remainingMillis()));
    }

    void expire() { expired = true; }

    long remainingMillis() {
        if(expired) { return 0; }
        long nanos = durationNanos - (clock.getAsLong() - started);
        return nanos <= 0 ? 0 : Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }

    int timeoutMillis(int seconds) {
        return (int) Math.min(seconds * 1000L, Math.min(Integer.MAX_VALUE, remainingMillis()));
    }

    long nextDelayMillis() {
        long ceiling = Math.min(30000L, 2000L << Math.min(failures++, 4));
        return ThreadLocalRandom.current().nextLong(ceiling / 2, ceiling + 1);
    }

    static long retryAfterMillis(String value, long nowMillis) {
        if(value == null) { return 0; }
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds < 0 ? 0 : seconds > Long.MAX_VALUE / 1000 ? Long.MAX_VALUE : seconds * 1000;
        } catch(NumberFormatException ignored) {
            try {
                return Math.max(0, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli() - nowMillis);
            } catch(DateTimeParseException invalidDate) { return 0; }
        }
    }
}
