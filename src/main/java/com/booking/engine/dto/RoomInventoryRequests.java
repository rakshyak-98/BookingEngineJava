package com.booking.engine.dto;

import com.booking.engine.entity.LedgerKind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/** Request bodies of the room-inventory endpoints. Every body carries the request id that makes a retry safe. */
public final class RoomInventoryRequests {

    private RoomInventoryRequests() {
    }

    public record Entry(
        @NotNull LedgerKind kind, @NotNull Long sourceId, @NotNull Long roomTypeId, @NotNull LocalDate stayDate,
        int change, @NotBlank @Size(max = 30) String reason) {
    }

    public record PostEntries(
        @NotBlank @Size(max = 64) String requestId, boolean allowOverbook, boolean allowPast,
        @NotEmpty List<@Valid Entry> entries) {
    }

    public record SetCapacity(
        @NotNull Long roomTypeId, @NotNull LocalDate dateFrom, @NotNull LocalDate dateTo,
        @NotNull NightCapacityChanges changes, @Size(max = 64) String requestId, boolean allowBelowBooked,
        boolean allowPast) {
    }

    public record Hold(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long roomTypeId, @NotNull LocalDate arrivalDate,
        @NotNull LocalDate departureDate, @Min(1) int rooms, String sessionToken, String temporaryReservationId,
        @Min(1) int holdMinutes) {
    }

    public record Release(@NotBlank @Size(max = 64) String requestId, boolean expired) {
    }

    public record Book(
        @NotBlank @Size(max = 64) String requestId, @NotEmpty List<Long> reservationIds, boolean allowOverbook) {
    }

    public record BookDirect(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long roomTypeId, @NotNull LocalDate arrivalDate,
        @NotNull LocalDate departureDate, @NotEmpty List<Long> reservationIds, boolean allowOverbook) {
    }

    public record Cancel(@NotBlank @Size(max = 64) String requestId, Long roomTypeId, boolean noShow) {
    }

    public record ChangeStay(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long roomTypeId, @NotNull LocalDate arrivalDate,
        @NotNull LocalDate departureDate, Integer rooms, boolean allowOverbook, boolean allowPast) {
    }

    public record MoveRoomType(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long fromRoomTypeId, @NotNull Long toRoomTypeId,
        LocalDate effectiveDate, boolean allowOverbook) {
    }

    public record SetGroupBlock(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long roomTypeId, @NotNull LocalDate arrivalDate,
        @NotNull LocalDate departureDate, @Min(0) int rooms, boolean allowOverbook) {
    }

    public record ReleaseGroupBlock(@NotBlank @Size(max = 64) String requestId, Long roomTypeId) {
    }

    public record PickupGroupBlock(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long reservationId, @NotNull Long roomTypeId,
        @NotNull LocalDate arrivalDate, @NotNull LocalDate departureDate, Integer rooms) {
    }

    public record ReturnToGroupBlock(
        @NotBlank @Size(max = 64) String requestId, @NotNull Long reservationId, Long roomTypeId) {
    }
}
