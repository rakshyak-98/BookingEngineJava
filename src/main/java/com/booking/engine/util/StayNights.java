package com.booking.engine.util;

import com.booking.engine.exception.RoomInventoryException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class StayNights {

    private StayNights() {
    }

    /**
     * Overnight stay dates: arrival up to the night before departure. A same-day stay (day use) has none.
     */
    public static List<LocalDate> of(LocalDate arrival, LocalDate departure) {
        if (arrival == null || departure == null) {
            throw RoomInventoryException.validation("Arrival and departure dates are required");
        }
        if (departure.isBefore(arrival)) {
            throw RoomInventoryException.validation("Departure is before arrival");
        }
        List<LocalDate> nights = new ArrayList<>();
        for (LocalDate d = arrival; d.isBefore(departure); d = d.plusDays(1)) {
            nights.add(d);
        }
        return nights;
    }
}
