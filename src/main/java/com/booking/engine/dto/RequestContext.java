package com.booking.engine.dto;

/**
 * Who is asking and under which request id.
 *
 * @param requestId unique per call; a retry with the same id is answered from the ledger and writes nothing
 */
public record RequestContext(Long propertyId, String requestId, Long actorUserId, String sourceSystem) {
}
