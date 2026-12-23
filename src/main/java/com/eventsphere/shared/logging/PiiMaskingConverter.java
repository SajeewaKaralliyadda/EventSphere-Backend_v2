package com.eventsphere.shared.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

/**
 * RSK-06 — Logback pattern converter that masks PII in the formatted log message.
 *
 * <p>Registered in {@code logback-spring.xml} as the conversion word {@code maskedMsg}
 * and used in place of the default {@code %msg}, so every log line is passed through
 * {@link PiiMasker} regardless of which class produced it. This makes secure logging a
 * cross-cutting guarantee instead of relying on each call site to mask by hand.
 */
public class PiiMaskingConverter extends MessageConverter {

    @Override
    public String convert(ILoggingEvent event) {
        return PiiMasker.mask(super.convert(event));
    }
}
