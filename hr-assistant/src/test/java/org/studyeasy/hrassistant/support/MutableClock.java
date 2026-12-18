package org.studyeasy.hrassistant.support;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** A clock a test can set to a day, so that "a new version takes over on its date" can be checked on the day. */
public class MutableClock extends Clock {

    private volatile Instant fixed;

    public void on(String day) {
        fixed = LocalDate.parse(day).atTime(12, 0).toInstant(ZoneOffset.UTC);
    }

    /** Moves the clock on from now (or from the day it was set to). */
    public void advance(java.time.Duration time) {
        fixed = instant().plus(time);
    }

    public void real() {
        fixed = null;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return fixed != null ? fixed : Instant.now();
    }
}
