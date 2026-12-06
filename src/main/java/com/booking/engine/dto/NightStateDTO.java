package com.booking.engine.dto;

import java.time.LocalDate;

public record NightStateDTO(
    Long roomTypeId, LocalDate stayDate, int held, int reserved, int groupBlocked, int dayUse,
    int available, int bookable) {
}
