package com.oxtore.backend.stock.controller;

import com.oxtore.backend.common.security.RequireStoreRole;
import com.oxtore.backend.common.security.StoreAccess;
import com.oxtore.backend.staff.enums.StaffRole;
import com.oxtore.backend.stock.service.DropshippingSettlementService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The dropshipping margin ledger: what a source owes each reseller carrying one of its dropshipping products,
 * and what a reseller is owed by each of its sources. Mirrors {@code ResellerActivityController} but for the
 * opposite debtor (source owes reseller, not reseller owes source) — lives in the stock package for the same
 * reason, so StockExceptionHandler turns AccessDeniedException into a 403.
 */
@RestController
@RequiredArgsConstructor
public class DropshippingActivityController {

    private final DropshippingSettlementService settlementService;

    /** Source side: each reseller carrying one of its dropshipping products, what they earned and were paid. */
    @GetMapping("/api/boutiques/{sourceStoreId}/dropshipping-resellers")
    @RequireStoreRole(value = {StaffRole.SUPERVISOR, StaffRole.MANAGER}, pathParam = "sourceStoreId")
    public ResponseEntity<Map<String, Object>> resellerBalances(@PathVariable("sourceStoreId") Long sourceStoreId) {
        return ResponseEntity.ok(Map.of("data", settlementService.resellerBalances(sourceStoreId)));
    }

    /** Reseller side: each source whose dropshipping products it sells, what it earned and was paid. */
    @GetMapping("/api/boutiques/{resellerStoreId}/dropshipping-earnings")
    @RequireStoreRole(value = {StaffRole.SUPERVISOR, StaffRole.MANAGER}, pathParam = "resellerStoreId")
    public ResponseEntity<Map<String, Object>> sourceBalances(@PathVariable("resellerStoreId") Long resellerStoreId) {
        return ResponseEntity.ok(Map.of("data", settlementService.sourceBalances(resellerStoreId)));
    }

    /** The source pays a reseller some or all of the margin it owes them. */
    @PostMapping("/api/boutiques/{sourceStoreId}/dropshipping-payouts")
    @RequireStoreRole(value = {StaffRole.SUPERVISOR, StaffRole.MANAGER}, pathParam = "sourceStoreId")
    public ResponseEntity<?> recordPayout(@PathVariable("sourceStoreId") Long sourceStoreId,
                                          @RequestBody Map<String, Object> body, HttpServletRequest http) {
        Long resellerStoreId = body.get("resellerStoreId") == null ? null
                : Long.valueOf(String.valueOf(body.get("resellerStoreId")));
        BigDecimal amount = body.get("amount") == null ? null : new BigDecimal(String.valueOf(body.get("amount")));
        String note = body.get("note") == null ? null : String.valueOf(body.get("note"));
        if (resellerStoreId == null) throw new IllegalArgumentException("resellerStoreId is required");

        var payout = settlementService.recordPayout(
                sourceStoreId, resellerStoreId, amount, note, StoreAccess.currentUserId(http));
        return ResponseEntity.status(201).body(Map.of(
                "id", payout.getId(),
                "sourceStoreId", sourceStoreId,
                "resellerStoreId", resellerStoreId,
                "amount", payout.getAmount(),
                "note", payout.getNote() == null ? "" : payout.getNote(),
                "paidAt", payout.getPaidAt()));
    }
}
