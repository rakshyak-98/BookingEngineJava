package com.booking.engine.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/** A refused room-inventory operation. {@code code} is a stable machine-readable reason, e.g. SOLD_OUT. */
@Getter
public class RoomInventoryException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final transient Object details;

    public RoomInventoryException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public RoomInventoryException(HttpStatus status, String code, String message, Object details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public static RoomInventoryException validation(String message) {
        return new RoomInventoryException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    public static RoomInventoryException unprocessable(String code, String message, Object details) {
        return new RoomInventoryException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, details);
    }

    public static RoomInventoryException notFound(String code, String message, Object details) {
        return new RoomInventoryException(HttpStatus.NOT_FOUND, code, message, details);
    }
}
