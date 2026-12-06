package com.booking.engine.event;

import java.time.LocalDate;
import java.util.List;

/** Room availability changed on these nights. Carries IDs and dates only, never entities. */
public record InventoryChangedEvent(Long propertyId, Long roomTypeId, List<LocalDate> stayDates, String sourceSystem) {
}
