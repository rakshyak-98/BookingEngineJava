package com.booking.engine.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/**
 * The business date of a property: the night that is still open for changes. Nights before it are
 * closed. Today it is the calendar date; when night audit exists it moves forward only when the
 * audit completes, and this is the one place to change.
 */
@Component
@RequiredArgsConstructor
public class BusinessDateResolver {

    private final Clock clock;

    public LocalDate currentFor(Long propertyId) {
        return LocalDate.now(clock);
    }
}
