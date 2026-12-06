package com.booking.engine.dto;

import java.time.LocalDate;

/**
 * @param allowBelowBooked true only with the override permission: capacity may drop below what is booked
 * @param allowPast true only with an explicit permission: allow changing nights before the business date
 */
public record SetNightCapacityCommand(
    Long propertyId, Long roomTypeId, LocalDate dateFrom, LocalDate dateTo, NightCapacityChanges changes,
    Long actorUserId, String sourceSystem, String requestId, boolean allowBelowBooked, boolean allowPast) {
}
