package com.booking.engine.controller;

import com.booking.engine.dto.CapacityChangeResult;
import com.booking.engine.dto.ExpireHoldsResult;
import com.booking.engine.dto.HoldResult;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.ReconcileResult;
import com.booking.engine.dto.RequestContext;
import com.booking.engine.dto.RoomInventoryRequests;
import com.booking.engine.dto.RoomLedgerEntryInput;
import com.booking.engine.dto.SetNightCapacityCommand;
import com.booking.engine.dto.StayResult;
import com.booking.engine.service.InventoryHoldService;
import com.booking.engine.service.InventoryHoldService.BookCommand;
import com.booking.engine.service.InventoryHoldService.HoldCommand;
import com.booking.engine.service.InventoryHoldService.ReleaseHoldCommand;
import com.booking.engine.service.InventoryHoldService.ReleaseReason;
import com.booking.engine.service.RoomNightLedgerService;
import com.booking.engine.service.RoomNightLedgerService.BookDirectCommand;
import com.booking.engine.service.StayInventoryService;
import com.booking.engine.service.StayInventoryService.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

import static com.booking.engine.dto.RoomInventoryRequests.*;

/**
 * Room-night inventory of one property. The ledger behind it is append-only: there is no endpoint that edits or
 * deletes an entry, rooms are taken and given back by posting new entries. Every call carries a request id, and a
 * retry with the same id is answered from the ledger without writing again.
 */
@RestController
@RequestMapping("/properties/{propertyId}/room-inventory")
@RequiredArgsConstructor
public class RoomInventoryController {

    private static final String SOURCE = "API";

    private final RoomNightLedgerService ledgerService;
    private final InventoryHoldService holdService;
    private final StayInventoryService stayService;

    private static RequestContext ctx(Long propertyId, String requestId) {
        return new RequestContext(propertyId, requestId, null, SOURCE);
    }

    @PostMapping("/entries")
    public PostEntriesResult postEntries(@PathVariable Long propertyId, @Valid @RequestBody PostEntries body) {
        return ledgerService.postEntries(new PostEntriesCommand(propertyId, body.requestId(), null, SOURCE,
            body.allowOverbook(), body.allowPast(), body.entries().stream().map(e -> new RoomLedgerEntryInput(
                e.kind(), e.sourceId(), e.roomTypeId(), e.stayDate(), e.change(), e.reason())).toList()));
    }

    @PutMapping("/capacity")
    public CapacityChangeResult setCapacity(@PathVariable Long propertyId, @Valid @RequestBody SetCapacity body) {
        return ledgerService.setNightCapacity(new SetNightCapacityCommand(propertyId, body.roomTypeId(),
            body.dateFrom(), body.dateTo(), body.changes(), null, SOURCE, body.requestId(), body.allowBelowBooked(),
            body.allowPast()));
    }

    @PostMapping("/bookings")
    public PostEntriesResult bookDirect(@PathVariable Long propertyId, @Valid @RequestBody BookDirect body) {
        return ledgerService.bookDirect(new BookDirectCommand(ctx(propertyId, body.requestId()), body.roomTypeId(),
            body.arrivalDate(), body.departureDate(), body.reservationIds(), body.allowOverbook()));
    }

    // ---- holds

    @PostMapping("/holds")
    public HoldResult hold(@PathVariable Long propertyId, @Valid @RequestBody Hold body) {
        return holdService.hold(new HoldCommand(ctx(propertyId, body.requestId()), body.roomTypeId(),
            body.arrivalDate(), body.departureDate(), body.rooms(), body.sessionToken(),
            body.temporaryReservationId(), body.holdMinutes()));
    }

    @PostMapping("/holds/{holdId}/release")
    public InventoryHoldService.ReleaseResult release(@PathVariable Long propertyId, @PathVariable Long holdId,
                                                      @Valid @RequestBody Release body) {
        return holdService.releaseHold(new ReleaseHoldCommand(ctx(propertyId, body.requestId()), holdId,
            body.expired() ? ReleaseReason.EXPIRED : ReleaseReason.RELEASED));
    }

    @PostMapping("/holds/{holdId}/book")
    public InventoryHoldService.BookResult book(@PathVariable Long propertyId, @PathVariable Long holdId,
                                                @Valid @RequestBody Book body) {
        return holdService.book(new BookCommand(ctx(propertyId, body.requestId()), holdId, body.reservationIds(),
            body.allowOverbook()));
    }

    @PostMapping("/holds/expire")
    public ExpireHoldsResult expireHolds(@PathVariable Long propertyId,
                                         @RequestParam(defaultValue = "200") int limit) {
        return holdService.expireHolds(new InventoryHoldService.ExpireHoldsCommand(propertyId, null, null, limit));
    }

    // ---- reservations

    @PostMapping("/reservations/{reservationId}/cancel")
    public StayResult cancel(@PathVariable Long propertyId, @PathVariable Long reservationId,
                             @Valid @RequestBody Cancel body) {
        return stayService.cancelReservation(new CancelReservationCommand(ctx(propertyId, body.requestId()),
            reservationId, body.roomTypeId(), body.noShow() ? CancelReason.NO_SHOW : CancelReason.CANCELLED));
    }

    @PostMapping("/reservations/{reservationId}/change-stay")
    public StayResult changeStay(@PathVariable Long propertyId, @PathVariable Long reservationId,
                                 @Valid @RequestBody ChangeStay body) {
        return stayService.changeStay(new ChangeStayCommand(ctx(propertyId, body.requestId()), reservationId,
            body.roomTypeId(), body.arrivalDate(), body.departureDate(), body.rooms(), null, body.allowOverbook(),
            body.allowPast()));
    }

    @PostMapping("/reservations/{reservationId}/move-room-type")
    public StayResult moveRoomType(@PathVariable Long propertyId, @PathVariable Long reservationId,
                                   @Valid @RequestBody MoveRoomType body) {
        return stayService.moveRoomType(new MoveRoomTypeCommand(ctx(propertyId, body.requestId()), reservationId,
            body.fromRoomTypeId(), body.toRoomTypeId(), body.effectiveDate(), body.allowOverbook()));
    }

    // ---- group blocks

    @PutMapping("/groups/{groupId}/block")
    public StayResult setGroupBlock(@PathVariable Long propertyId, @PathVariable Long groupId,
                                    @Valid @RequestBody SetGroupBlock body) {
        return stayService.setGroupBlock(new SetGroupBlockCommand(ctx(propertyId, body.requestId()), groupId,
            body.roomTypeId(), body.arrivalDate(), body.departureDate(), body.rooms(), body.allowOverbook()));
    }

    @PostMapping("/groups/{groupId}/block/release")
    public StayResult releaseGroupBlock(@PathVariable Long propertyId, @PathVariable Long groupId,
                                        @Valid @RequestBody ReleaseGroupBlock body) {
        return stayService.releaseGroupBlock(
            new ReleaseGroupBlockCommand(ctx(propertyId, body.requestId()), groupId, body.roomTypeId()));
    }

    @PostMapping("/groups/{groupId}/block/pickup")
    public StayResult pickup(@PathVariable Long propertyId, @PathVariable Long groupId,
                             @Valid @RequestBody PickupGroupBlock body) {
        return stayService.pickupGroupBlock(new PickupGroupBlockCommand(ctx(propertyId, body.requestId()), groupId,
            body.reservationId(), body.roomTypeId(), body.arrivalDate(), body.departureDate(), body.rooms()));
    }

    @PostMapping("/groups/{groupId}/block/return")
    public StayResult returnToBlock(@PathVariable Long propertyId, @PathVariable Long groupId,
                                    @Valid @RequestBody ReturnToGroupBlock body) {
        return stayService.returnToGroupBlock(new ReturnToGroupBlockCommand(ctx(propertyId, body.requestId()),
            groupId, body.reservationId(), body.roomTypeId()));
    }

    // ---- reconcile

    /** Reports nights whose counters differ from the ledger; with repair=true rewrites them from the ledger. */
    @PostMapping("/reconcile")
    public ReconcileResult reconcile(
        @PathVariable Long propertyId,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @RequestParam(defaultValue = "false") boolean repair) {
        return stayService.reconcile(new ReconcileCommand(propertyId, from, to, repair));
    }
}
