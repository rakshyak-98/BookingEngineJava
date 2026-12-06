package com.booking.engine.dto;

/** Capacity inputs of a night. A null field is left unchanged. */
public record NightCapacityChanges(
    Integer physicalRooms, Integer oooRooms, Integer oosRooms, Integer overbookingLimit,
    Boolean stopSell, Boolean closedToArrival, Boolean closedToDeparture,
    Integer minLengthOfStay, Integer maxLengthOfStay) {

    public boolean isEmpty() {
        return physicalRooms == null && oooRooms == null && oosRooms == null && overbookingLimit == null
            && stopSell == null && closedToArrival == null && closedToDeparture == null
            && minLengthOfStay == null && maxLengthOfStay == null;
    }

    public boolean changesSupply() {
        return physicalRooms != null || oooRooms != null || oosRooms != null;
    }
}
