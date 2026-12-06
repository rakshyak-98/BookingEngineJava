package com.booking.engine.dto;

import java.time.LocalDate;

/** A night whose cached counters differ from what the ledger adds up to. */
public record CounterDriftDTO(
    Long roomTypeId, LocalDate stayDate, boolean hasRow, Counters counters, Counters ledger) {

    public record Counters(int reserved, int held, int group, int dayUse) {
    }
}
