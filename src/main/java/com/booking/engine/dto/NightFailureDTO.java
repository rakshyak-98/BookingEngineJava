package com.booking.engine.dto;

import java.time.LocalDate;

public record NightFailureDTO(
    Long roomTypeId, LocalDate stayDate, int requested, int bookable, Reason reason) {

    public enum Reason { STOP_SELL, SOLD_OUT }
}
