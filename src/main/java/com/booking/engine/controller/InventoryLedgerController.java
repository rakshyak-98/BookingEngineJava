package com.booking.engine.controller;

import com.booking.engine.dto.InventoryBalanceDTO;
import com.booking.engine.dto.InventoryTraceDTO;
import com.booking.engine.dto.LedgerEntryDTO;
import com.booking.engine.dto.LedgerEntryRequest;
import com.booking.engine.dto.ReversalRequest;
import com.booking.engine.service.InventoryLedgerService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

/** Append-only by design: there are no PUT, PATCH or DELETE endpoints. Corrections are reversals. */
@RestController
@RequestMapping("/inventory")
@RequiredArgsConstructor
public class InventoryLedgerController {

    private final InventoryLedgerService inventoryLedgerService;

    @PostMapping("/{inventoryKey}/entries")
    public ResponseEntity<LedgerEntryDTO> record(
        @PathVariable String inventoryKey,
        @Valid @RequestBody LedgerEntryRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(inventoryLedgerService.record(inventoryKey, request));
    }

    @PostMapping("/entries/{entryId}/reversal")
    public ResponseEntity<LedgerEntryDTO> reverse(
        @PathVariable Long entryId,
        @Valid @RequestBody ReversalRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(inventoryLedgerService.reverse(entryId, request));
    }

    @GetMapping("/{inventoryKey}/balance")
    public ResponseEntity<InventoryBalanceDTO> getBalance(
        @PathVariable String inventoryKey,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        Instant asOf) {
        return ResponseEntity.ok(inventoryLedgerService.getBalance(inventoryKey, asOf));
    }

    @GetMapping("/{inventoryKey}/entries")
    public ResponseEntity<Page<LedgerEntryDTO>> getLedger(
        @PathVariable String inventoryKey,
        Pageable pageable) {
        return ResponseEntity.ok(inventoryLedgerService.getLedger(inventoryKey, pageable));
    }

    @GetMapping("/{inventoryKey}/trace")
    public ResponseEntity<InventoryTraceDTO> trace(@PathVariable String inventoryKey) {
        return ResponseEntity.ok(inventoryLedgerService.trace(inventoryKey));
    }
}
