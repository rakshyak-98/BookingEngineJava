package com.booking.engine.service.impl;

import com.booking.engine.dto.CapacityChangeResult;
import com.booking.engine.dto.NightCapacityChanges;
import com.booking.engine.dto.NightFailureDTO;
import com.booking.engine.dto.NightStateDTO;
import com.booking.engine.dto.PostEntriesCommand;
import com.booking.engine.dto.PostEntriesResult;
import com.booking.engine.dto.RoomLedgerEntryInput;
import com.booking.engine.dto.SetNightCapacityCommand;
import com.booking.engine.entity.InventoryCapacityLog;
import com.booking.engine.entity.LedgerKind;
import com.booking.engine.entity.RoomInventory;
import com.booking.engine.entity.RoomNightLedgerEntry;
import com.booking.engine.event.InventoryChangedEvent;
import com.booking.engine.exception.RoomInventoryException;
import com.booking.engine.repository.sql.InventoryCapacityLogRepository;
import com.booking.engine.repository.sql.RoomInventoryRepository;
import com.booking.engine.repository.sql.RoomNightLedgerRepository;
import com.booking.engine.service.RoomNightLedgerService;
import com.booking.engine.util.StayNights;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Concurrency: every touched night is locked (SELECT ... FOR UPDATE) in a fixed (room type, date) order, so
 * overlapping calls cannot deadlock. Because the nights are locked before the request id is looked up, two
 * simultaneous sends of one request line up behind each other and the second one is answered as a replay.
 */
@Service
@RequiredArgsConstructor
public class RoomNightLedgerServiceImpl implements RoomNightLedgerService {

    /** One capacity change may cover at most this many nights; stops a typo like 2028 for 2026. */
    static final int MAX_CAPACITY_RANGE_NIGHTS = 400;
    private static final int MAX_REASON_LENGTH = 30;

    private final RoomInventoryRepository inventoryRepository;
    private final RoomNightLedgerRepository ledgerRepository;
    private final InventoryCapacityLogRepository capacityLogRepository;
    private final BusinessDateResolver businessDate;
    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** (room type, night) in lock order. */
    record NightKey(Long roomTypeId, LocalDate stayDate) implements Comparable<NightKey> {
        @Override
        public int compareTo(NightKey o) {
            int c = roomTypeId.compareTo(o.roomTypeId);
            return c != 0 ? c : stayDate.compareTo(o.stayDate);
        }
    }

    /** Net change of one night. */
    private static final class Delta {
        int held;
        int reserved;
        int group;
        int dayUse;
        /** net change in rooms that reduce availability (everything except DAY_USE) */
        int consuming;
    }

    // ------------------------------------------------------------------ postEntries

    @Override
    @Transactional
    public PostEntriesResult postEntries(PostEntriesCommand cmd) {
        validate(cmd);
        List<RoomLedgerEntryInput> entries = cmd.entries();
        Long propertyId = cmd.propertyId();

        // 1. Lock every touched night in a fixed order.
        TreeSet<NightKey> nights = new TreeSet<>();
        for (RoomLedgerEntryInput e : entries) {
            nights.add(new NightKey(e.roomTypeId(), e.stayDate()));
        }
        Map<NightKey, RoomInventory> rows = new TreeMap<>();
        for (NightKey n : nights) {
            inventoryRepository.lockNight(propertyId, n.roomTypeId(), n.stayDate())
                .ifPresent(r -> rows.put(n, r));
        }

        // A repeat of an earlier successful call returns the current state and writes nothing.
        if (ledgerRepository.existsByPropertyIdAndRequestId(propertyId, cmd.requestId())) {
            return new PostEntriesResult(true, List.of(), List.of(), toStates(rows.values()));
        }

        // Past nights are closed, except giving back a HOLD: that must always work or expired holds
        // could never be cleaned up.
        if (!cmd.allowPast()) {
            LocalDate today = businessDate.currentFor(propertyId);
            TreeSet<LocalDate> past = new TreeSet<>();
            for (RoomLedgerEntryInput e : entries) {
                if (e.stayDate().isBefore(today) && !(e.kind() == LedgerKind.HOLD && e.change() < 0)) {
                    past.add(e.stayDate());
                }
            }
            if (!past.isEmpty()) {
                List<LocalDate> list = new ArrayList<>(past);
                throw RoomInventoryException.unprocessable("PAST_BUSINESS_DATE",
                    "Nights before the business date (" + today + ") are closed: " + preview(list),
                    Map.of("businessDate", today, "nights", list.subList(0, Math.min(20, list.size()))));
            }
        }

        List<NightKey> missing = nights.stream().filter(n -> !rows.containsKey(n)).toList();
        if (!missing.isEmpty()) {
            throw RoomInventoryException.notFound("INVENTORY_NOT_OPEN", "Inventory is not open for some nights", missing);
        }

        // 2a. Nobody can give back more than they hold: what the ledger already shows for the same
        //     (kind, source, room type, night) plus this call's entries must stay at zero or above.
        Map<String, Integer> thisCall = new HashMap<>();
        for (RoomLedgerEntryInput e : entries) {
            thisCall.merge(sourceKey(e), e.change(), Integer::sum);
        }
        Map<String, RoomLedgerEntryInput> giveBacks = new LinkedHashMap<>();
        for (RoomLedgerEntryInput e : entries) {
            if (e.change() < 0) {
                giveBacks.putIfAbsent(sourceKey(e), e);
            }
        }
        List<Map<String, Object>> bad = new ArrayList<>();
        for (Map.Entry<String, RoomLedgerEntryInput> g : giveBacks.entrySet()) {
            RoomLedgerEntryInput e = g.getValue();
            long have = ledgerRepository.netFor(propertyId, e.kind(), e.sourceId(), e.roomTypeId(), e.stayDate());
            if (have + thisCall.get(g.getKey()) < 0) {
                bad.add(Map.of("key", g.getKey(), "currentlyHas", have, "change", thisCall.get(g.getKey())));
            }
        }
        if (!bad.isEmpty()) {
            throw RoomInventoryException.unprocessable("NOTHING_TO_RELEASE",
                "Cannot give back rooms that this booking, hold or block does not currently have",
                bad.subList(0, Math.min(20, bad.size())));
        }

        // 2. Net change per night.
        Map<NightKey, Delta> deltas = new HashMap<>();
        for (RoomLedgerEntryInput e : entries) {
            Delta d = deltas.computeIfAbsent(new NightKey(e.roomTypeId(), e.stayDate()), k -> new Delta());
            switch (e.kind()) {
                case HOLD -> d.held += e.change();
                case RESERVATION -> d.reserved += e.change();
                case GROUP_BLOCK -> d.group += e.change();
                case DAY_USE -> d.dayUse += e.change();
            }
            if (e.kind().consumesAvailability()) {
                d.consuming += e.change();
            }
        }

        // 3. Check each night once, on the net change. A hold released and a reservation added on the same
        //    night net to zero, so they need no availability.
        List<NightFailureDTO> failures = new ArrayList<>();
        for (NightKey n : nights) {
            RoomInventory row = rows.get(n);
            Delta d = deltas.get(n);
            if (row.getHeldRooms() + d.held < 0 || row.getReservedRooms() + d.reserved < 0
                || row.getGroupBlockedRooms() + d.group < 0 || row.getDayUseRooms() + d.dayUse < 0) {
                throw RoomInventoryException.unprocessable("LEDGER_UNDERFLOW",
                    "Cannot give back more rooms than are taken on " + n.stayDate()
                        + " (room type " + n.roomTypeId() + ")", null);
            }
            if (d.consuming > 0) {
                if (row.isStopSell()) {
                    failures.add(new NightFailureDTO(n.roomTypeId(), n.stayDate(), d.consuming, 0,
                        NightFailureDTO.Reason.STOP_SELL));
                } else if (row.available() - d.consuming < -row.getOverbookingLimit()) {
                    failures.add(new NightFailureDTO(n.roomTypeId(), n.stayDate(), d.consuming, row.bookable(),
                        NightFailureDTO.Reason.SOLD_OUT));
                }
            }
        }
        if (!failures.isEmpty() && !cmd.allowOverbook()) {
            throw RoomInventoryException.unprocessable("INSUFFICIENT_INVENTORY",
                "Not enough rooms on some nights", failures);
        }
        Set<NightKey> forced = new HashSet<>();
        failures.forEach(f -> forced.add(new NightKey(f.roomTypeId(), f.stayDate())));

        // 4. Insert the entries.
        List<RoomNightLedgerEntry> toSave = new ArrayList<>();
        for (RoomLedgerEntryInput e : entries) {
            toSave.add(RoomNightLedgerEntry.builder()
                .propertyId(propertyId).roomTypeId(e.roomTypeId()).stayDate(e.stayDate())
                .kind(e.kind()).sourceId(e.sourceId()).delta(e.change()).reason(e.reason())
                .forced(e.change() > 0 && forced.contains(new NightKey(e.roomTypeId(), e.stayDate())))
                .requestId(cmd.requestId()).actorUserId(cmd.actorUserId()).sourceSystem(cmd.sourceSystem())
                .createdAt(clock.instant()).build());
        }
        List<Long> ids = ledgerRepository.saveAll(toSave).stream().map(RoomNightLedgerEntry::getId).toList();

        // 5. Move the counters by the same amounts, in the same transaction.
        for (NightKey n : nights) {
            RoomInventory row = rows.get(n);
            Delta d = deltas.get(n);
            row.setHeldRooms(row.getHeldRooms() + d.held);
            row.setReservedRooms(row.getReservedRooms() + d.reserved);
            row.setGroupBlockedRooms(row.getGroupBlockedRooms() + d.group);
            row.setDayUseRooms(row.getDayUseRooms() + d.dayUse);
        }
        inventoryRepository.saveAll(rows.values());
        publishChanged(propertyId, nights.stream().toList(), cmd.sourceSystem());

        return new PostEntriesResult(false, ids, failures, toStates(rows.values()));
    }

    private void validate(PostEntriesCommand cmd) {
        if (cmd.propertyId() == null || cmd.requestId() == null || cmd.requestId().isBlank()
            || cmd.sourceSystem() == null || cmd.sourceSystem().isBlank()) {
            throw RoomInventoryException.validation("propertyId, requestId and sourceSystem are required");
        }
        if (cmd.entries() == null || cmd.entries().isEmpty()) {
            throw RoomInventoryException.validation("postEntries needs at least one entry");
        }
        Set<String> seen = new HashSet<>();
        for (RoomLedgerEntryInput e : cmd.entries()) {
            if (e.kind() == null) {
                throw RoomInventoryException.validation("Ledger kind is required");
            }
            if (e.change() == 0) {
                throw RoomInventoryException.validation("Entry change must be a non-zero whole number");
            }
            if (e.sourceId() == null || e.roomTypeId() == null || e.stayDate() == null) {
                throw RoomInventoryException.validation("Entry needs sourceId, roomTypeId and stayDate");
            }
            if (e.reason() == null || e.reason().isBlank() || e.reason().length() > MAX_REASON_LENGTH) {
                throw RoomInventoryException.validation("Entry reason is required (max " + MAX_REASON_LENGTH + " chars)");
            }
            if (!seen.add(sourceKey(e))) {
                throw RoomInventoryException.validation(
                    "Duplicate entry for " + sourceKey(e) + "; merge them before calling");
            }
        }
    }

    private static String sourceKey(RoomLedgerEntryInput e) {
        return e.kind() + "|" + e.sourceId() + "|" + e.roomTypeId() + "|" + e.stayDate();
    }

    private static String preview(List<LocalDate> dates) {
        String head = String.join(", ", dates.stream().limit(3).map(LocalDate::toString).toList());
        return dates.size() > 3 ? head + "…" : head;
    }

    // ------------------------------------------------------------------ setNightCapacity

    @Override
    @Transactional
    public CapacityChangeResult setNightCapacity(SetNightCapacityCommand cmd) {
        NightCapacityChanges c = cmd.changes();
        if (c == null || c.isEmpty()) {
            throw RoomInventoryException.validation("No capacity change given");
        }
        if (cmd.dateFrom() == null || cmd.dateTo() == null || cmd.dateTo().isBefore(cmd.dateFrom())) {
            throw RoomInventoryException.validation("Invalid date range");
        }
        long wantedNights = ChronoUnit.DAYS.between(cmd.dateFrom(), cmd.dateTo()) + 1;
        if (wantedNights > MAX_CAPACITY_RANGE_NIGHTS) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR", "Date range is " + wantedNights
                + " nights; the limit is " + MAX_CAPACITY_RANGE_NIGHTS + ". Check the dates (typo in the year?)", null);
        }
        if (c.minLengthOfStay() != null && c.maxLengthOfStay() != null
            && c.minLengthOfStay() > c.maxLengthOfStay()) {
            throw RoomInventoryException.validation("Minimum stay is longer than maximum stay");
        }

        if (!cmd.allowPast()) {
            LocalDate today = businessDate.currentFor(cmd.propertyId());
            if (cmd.dateFrom().isBefore(today)) {
                throw RoomInventoryException.unprocessable("PAST_BUSINESS_DATE", "Nights before the business date ("
                    + today + ") are closed; the range starts on " + cmd.dateFrom(),
                    Map.of("businessDate", today, "dateFrom", cmd.dateFrom()));
            }
        }

        List<RoomInventory> rows = inventoryRepository.lockRange(
            cmd.propertyId(), cmd.roomTypeId(), cmd.dateFrom(), cmd.dateTo());
        if (rows.isEmpty()) {
            throw RoomInventoryException.notFound("INVENTORY_NOT_OPEN", "No inventory rows in that range", null);
        }
        // Never apply a change to "whatever part of the range happens to exist".
        if (rows.size() != wantedNights) {
            Set<LocalDate> have = new HashSet<>();
            rows.forEach(r -> have.add(r.getStayDate()));
            List<LocalDate> missing = new ArrayList<>();
            for (LocalDate d = cmd.dateFrom(); !d.isAfter(cmd.dateTo()); d = d.plusDays(1)) {
                if (!have.contains(d)) {
                    missing.add(d);
                }
            }
            throw RoomInventoryException.notFound("INVENTORY_NOT_OPEN", "Inventory is not open for " + missing.size()
                + " night(s) in that range (first: " + preview(missing) + "). Nothing was changed.",
                Map.of("missingNights", missing.subList(0, Math.min(20, missing.size()))));
        }

        // Taking rooms away (physical, out of order, out of service) may never use the overbooking allowance:
        // that allowance is for SELLING extra rooms, it does not make an out-of-order room usable.
        boolean supplyChanged = c.changesSupply();
        List<Map<String, Object>> worse = new ArrayList<>();
        for (RoomInventory r : rows) {
            int physical = orElse(c.physicalRooms(), r.getPhysicalRooms());
            int ooo = orElse(c.oooRooms(), r.getOooRooms());
            int oos = orElse(c.oosRooms(), r.getOosRooms());
            int overbook = orElse(c.overbookingLimit(), r.getOverbookingLimit());
            if (physical < 0 || ooo < 0 || oos < 0 || overbook < 0) {
                throw RoomInventoryException.validation("Room counts cannot be negative");
            }
            if (ooo + oos > physical) {
                throw RoomInventoryException.unprocessable("VALIDATION_ERROR",
                    "Out-of-order rooms exceed physical rooms on " + r.getStayDate(), null);
            }
            int avail = physical - ooo - r.getReservedRooms() - r.getHeldRooms() - r.getGroupBlockedRooms();
            // Only block a change that makes things worse than they already are.
            if (avail < (supplyChanged ? 0 : -overbook) && avail < r.available()) {
                worse.add(Map.of("stayDate", r.getStayDate(), "available", avail));
            }
        }
        if (!worse.isEmpty() && !cmd.allowBelowBooked()) {
            throw RoomInventoryException.unprocessable("CAPACITY_BELOW_BOOKED",
                "Change would drop capacity below rooms already booked", worse);
        }

        List<InventoryCapacityLog> log = new ArrayList<>();
        for (RoomInventory r : rows) {
            String before = snapshot(r);
            if (c.physicalRooms() != null) r.setPhysicalRooms(c.physicalRooms());
            if (c.oooRooms() != null) r.setOooRooms(c.oooRooms());
            if (c.oosRooms() != null) r.setOosRooms(c.oosRooms());
            if (c.overbookingLimit() != null) r.setOverbookingLimit(c.overbookingLimit());
            if (c.stopSell() != null) r.setStopSell(c.stopSell());
            if (c.closedToArrival() != null) r.setClosedToArrival(c.closedToArrival());
            if (c.closedToDeparture() != null) r.setClosedToDeparture(c.closedToDeparture());
            if (c.minLengthOfStay() != null) r.setMinLengthOfStay(c.minLengthOfStay());
            if (c.maxLengthOfStay() != null) r.setMaxLengthOfStay(c.maxLengthOfStay());
            log.add(InventoryCapacityLog.builder()
                .propertyId(cmd.propertyId()).roomTypeId(cmd.roomTypeId()).stayDate(r.getStayDate())
                .before(before).after(snapshot(r)).actorUserId(cmd.actorUserId())
                .sourceSystem(cmd.sourceSystem()).requestId(cmd.requestId()).createdAt(clock.instant()).build());
        }
        inventoryRepository.saveAll(rows);
        capacityLogRepository.saveAll(log);

        // Only physical / out-of-order / out-of-service changes move availability; stop-sell and restrictions
        // are not an availability push in the Node original either.
        if (supplyChanged) {
            publishChanged(cmd.propertyId(), rows.stream().map(r -> new NightKey(cmd.roomTypeId(), r.getStayDate())).toList(),
                cmd.sourceSystem());
        }
        return new CapacityChangeResult(rows.size(), toStates(rows));
    }

    private static int orElse(Integer value, int fallback) {
        return value != null ? value : fallback;
    }

    private String snapshot(RoomInventory r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("physicalRooms", r.getPhysicalRooms());
        m.put("oooRooms", r.getOooRooms());
        m.put("oosRooms", r.getOosRooms());
        m.put("reservedRooms", r.getReservedRooms());
        m.put("heldRooms", r.getHeldRooms());
        m.put("groupBlockedRooms", r.getGroupBlockedRooms());
        m.put("dayUseRooms", r.getDayUseRooms());
        m.put("overbookingLimit", r.getOverbookingLimit());
        m.put("stopSell", r.isStopSell());
        m.put("closedToArrival", r.isClosedToArrival());
        m.put("closedToDeparture", r.isClosedToDeparture());
        m.put("minLengthOfStay", r.getMinLengthOfStay());
        m.put("maxLengthOfStay", r.getMaxLengthOfStay());
        try {
            return objectMapper.writeValueAsString(m);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialise capacity snapshot", ex);
        }
    }

    // ------------------------------------------------------------------ bookDirect

    @Override
    @Transactional
    public PostEntriesResult bookDirect(BookDirectCommand cmd) {
        if (cmd.reservationIds() == null || cmd.reservationIds().isEmpty()) {
            throw RoomInventoryException.unprocessable("VALIDATION_ERROR", "At least one reservation id is required", null);
        }
        List<LocalDate> nights = StayNights.of(cmd.arrivalDate(), cmd.departureDate());
        boolean dayUse = nights.isEmpty();
        List<RoomLedgerEntryInput> entries = new ArrayList<>();
        for (Long reservationId : cmd.reservationIds()) {
            for (LocalDate stayDate : dayUse ? List.of(cmd.arrivalDate()) : nights) {
                entries.add(new RoomLedgerEntryInput(dayUse ? LedgerKind.DAY_USE : LedgerKind.RESERVATION,
                    reservationId, cmd.roomTypeId(), stayDate, 1, "BOOKED"));
            }
        }
        var ctx = cmd.context();
        return postEntries(new PostEntriesCommand(ctx.propertyId(), ctx.requestId(), ctx.actorUserId(),
            ctx.sourceSystem(), cmd.allowOverbook(), false, entries));
    }

    // ------------------------------------------------------------------ helpers

    private List<NightStateDTO> toStates(java.util.Collection<RoomInventory> rows) {
        return rows.stream()
            .sorted(Comparator.comparing(RoomInventory::getRoomTypeId).thenComparing(RoomInventory::getStayDate))
            .map(r -> new NightStateDTO(r.getRoomTypeId(), r.getStayDate(), r.getHeldRooms(), r.getReservedRooms(),
                r.getGroupBlockedRooms(), r.getDayUseRooms(), r.available(), r.bookable()))
            .toList();
    }

    private void publishChanged(Long propertyId, List<NightKey> nights, String source) {
        Map<Long, List<LocalDate>> byType = new TreeMap<>();
        nights.forEach(n -> byType.computeIfAbsent(n.roomTypeId(), k -> new ArrayList<>()).add(n.stayDate()));
        byType.forEach((roomTypeId, dates) ->
            events.publishEvent(new InventoryChangedEvent(propertyId, roomTypeId, dates, source)));
    }

}
