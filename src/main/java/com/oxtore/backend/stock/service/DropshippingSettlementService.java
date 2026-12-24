package com.oxtore.backend.stock.service;

import com.oxtore.backend.notification.enums.NotificationType;
import com.oxtore.backend.notification.service.NotificationRecipients;
import com.oxtore.backend.notification.service.NotificationService;
import com.oxtore.backend.stock.entity.DropshippingPayout;
import com.oxtore.backend.stock.entity.StockActivity;
import com.oxtore.backend.stock.repository.DropshippingPayoutRepository;
import com.oxtore.backend.stock.repository.StockActivityRepository;
import com.oxtore.backend.store.entity.Store;
import com.oxtore.backend.store.repository.StoreRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Money a source owes a reseller: every dropshipping sale made through the reseller's own boutique (see
 * {@code Stock.dropshippingSource}) adds the margin earned (not the full sale price — that's the mirror-image
 * {@link ResellerSettlementService}, which goes reseller-to-source and tracks the full amount for
 * consignment/wholesale), every payout the source records takes it down. Deliberately simpler than
 * ResellerSettlementService: no per-sale settlement status, just a running total — StockActivity rows for a
 * dropshipping sale are never marked UNSETTLED there, since that field belongs to the other ledger.
 */
@Service
@RequiredArgsConstructor
public class DropshippingSettlementService {

    private static final String ICON = "cash-outline";

    private final DropshippingPayoutRepository payoutRepository;
    private final StockActivityRepository stockActivityRepository;
    private final StoreRepository storeRepository;
    private final NotificationService notificationService;
    private final NotificationRecipients notificationRecipients;

    /** What one sale earned the reseller: the margin snapshotted on their own linked stock, times quantity. */
    public static BigDecimal marginOf(StockActivity sale) {
        BigDecimal margin = sale.getStock().getResellerMargin();
        int quantity = sale.getQuantitySold() != null ? sale.getQuantitySold() : 0;
        return (margin != null ? margin : BigDecimal.ZERO).multiply(BigDecimal.valueOf(quantity));
    }

    /** What the source still owes this one reseller. */
    @Transactional(readOnly = true)
    public BigDecimal balance(Long sourceStoreId, Long resellerStoreId) {
        BigDecimal earned = stockActivityRepository.findDropshippingSalesForSource(sourceStoreId, resellerStoreId)
                .stream().map(DropshippingSettlementService::marginOf).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal paid = payoutRepository.findForSource(sourceStoreId, resellerStoreId).stream()
                .map(DropshippingPayout::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return earned.subtract(paid).max(BigDecimal.ZERO);
    }

    public record PayoutLine(Long id, BigDecimal amount, String note, LocalDateTime paidAt) {}

    private static PayoutLine toPayoutLine(DropshippingPayout p) {
        return new PayoutLine(p.getId(), p.getAmount(), p.getNote(), p.getPaidAt());
    }

    /** One sale's history line: what was sold and the margin it earned the reseller. */
    public record SaleLine(Long id, String productName, Integer quantitySold, BigDecimal unitPrice,
                           BigDecimal margin, LocalDateTime soldAt) {}

    private static SaleLine toSaleLine(StockActivity a) {
        return new SaleLine(a.getId(), a.getStock().getProduct().getProductName(), a.getQuantitySold(),
                a.getUnitPrice(), marginOf(a), a.getSoldAt());
    }

    private static List<SaleLine> toSaleLines(List<StockActivity> sales) {
        return sales.stream()
                .sorted(Comparator.comparing(StockActivity::getSoldAt).reversed())
                .map(DropshippingSettlementService::toSaleLine)
                .toList();
    }

    public record ResellerBalance(Long resellerStoreId, String resellerStoreName, int totalSold,
                                  BigDecimal totalEarned, BigDecimal totalPaid, BigDecimal balance,
                                  List<PayoutLine> payouts, List<SaleLine> sales) {}

    /** Source side: one entry per reseller carrying one of its dropshipping products, biggest balance first. */
    @Transactional(readOnly = true)
    public List<ResellerBalance> resellerBalances(Long sourceStoreId) {
        List<StockActivity> sales = stockActivityRepository.findDropshippingSalesForSource(sourceStoreId, null);
        List<DropshippingPayout> payouts = payoutRepository.findForSource(sourceStoreId, null);

        Map<Long, List<StockActivity>> salesByReseller = sales.stream().collect(Collectors.groupingBy(
                a -> a.getStock().getStore().getId(), LinkedHashMap::new, Collectors.toList()));
        Map<Long, List<DropshippingPayout>> payoutsByReseller = payouts.stream().collect(Collectors.groupingBy(
                p -> p.getResellerStore().getId(), LinkedHashMap::new, Collectors.toList()));

        Set<Long> resellerIds = new LinkedHashSet<>();
        resellerIds.addAll(salesByReseller.keySet());
        resellerIds.addAll(payoutsByReseller.keySet());

        List<ResellerBalance> result = new ArrayList<>();
        for (Long resellerId : resellerIds) {
            List<StockActivity> resellerSales = salesByReseller.getOrDefault(resellerId, List.of());
            List<DropshippingPayout> resellerPayouts = payoutsByReseller.getOrDefault(resellerId, List.of());
            BigDecimal earned = resellerSales.stream().map(DropshippingSettlementService::marginOf)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal paid = resellerPayouts.stream().map(DropshippingPayout::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            String name = !resellerSales.isEmpty() ? resellerSales.get(0).getStock().getStore().getStoreName()
                    : resellerPayouts.get(0).getResellerStore().getStoreName();
            result.add(new ResellerBalance(resellerId, name, resellerSales.size(), earned, paid,
                    earned.subtract(paid).max(BigDecimal.ZERO),
                    resellerPayouts.stream().map(DropshippingSettlementService::toPayoutLine).toList(),
                    toSaleLines(resellerSales)));
        }
        result.sort(Comparator.comparing(ResellerBalance::balance).reversed());
        return result;
    }

    public record SourceBalance(Long sourceStoreId, String sourceStoreName, int totalSold,
                                BigDecimal totalEarned, BigDecimal totalPaid, BigDecimal balance,
                                List<PayoutLine> payouts, List<SaleLine> sales) {}

    /** Reseller side: one entry per source whose dropshipping products it sells, biggest balance first. */
    @Transactional(readOnly = true)
    public List<SourceBalance> sourceBalances(Long resellerStoreId) {
        List<StockActivity> sales = stockActivityRepository.findDropshippingSalesForReseller(resellerStoreId);
        List<DropshippingPayout> payouts = payoutRepository.findForReseller(resellerStoreId);

        Map<Long, List<StockActivity>> salesBySource = sales.stream().collect(Collectors.groupingBy(
                a -> a.getStock().getDropshippingSource().getStore().getId(), LinkedHashMap::new, Collectors.toList()));
        Map<Long, List<DropshippingPayout>> payoutsBySource = payouts.stream().collect(Collectors.groupingBy(
                p -> p.getSourceStore().getId(), LinkedHashMap::new, Collectors.toList()));

        Set<Long> sourceIds = new LinkedHashSet<>();
        sourceIds.addAll(salesBySource.keySet());
        sourceIds.addAll(payoutsBySource.keySet());

        List<SourceBalance> result = new ArrayList<>();
        for (Long sourceId : sourceIds) {
            List<StockActivity> sourceSales = salesBySource.getOrDefault(sourceId, List.of());
            List<DropshippingPayout> sourcePayouts = payoutsBySource.getOrDefault(sourceId, List.of());
            BigDecimal earned = sourceSales.stream().map(DropshippingSettlementService::marginOf)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal paid = sourcePayouts.stream().map(DropshippingPayout::getAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            String name = !sourceSales.isEmpty()
                    ? sourceSales.get(0).getStock().getDropshippingSource().getStore().getStoreName()
                    : sourcePayouts.get(0).getSourceStore().getStoreName();
            result.add(new SourceBalance(sourceId, name, sourceSales.size(), earned, paid,
                    earned.subtract(paid).max(BigDecimal.ZERO),
                    sourcePayouts.stream().map(DropshippingSettlementService::toPayoutLine).toList(),
                    toSaleLines(sourceSales)));
        }
        result.sort(Comparator.comparing(SourceBalance::balance).reversed());
        return result;
    }

    /** The source pays a reseller some or all of what it owes them in dropshipping margin. */
    @Transactional
    public DropshippingPayout recordPayout(Long sourceStoreId, Long resellerStoreId, BigDecimal amount,
                                           String note, Long userId) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("The amount must be greater than 0");
        }
        BigDecimal balance = balance(sourceStoreId, resellerStoreId);
        if (amount.compareTo(balance) > 0) {
            throw new IllegalArgumentException(
                    "The amount is more than the balance due (" + balance.stripTrailingZeros().toPlainString() + ")");
        }
        Store source = storeRepository.findById(sourceStoreId)
                .orElseThrow(() -> new EntityNotFoundException("Store not found: " + sourceStoreId));
        Store reseller = storeRepository.findById(resellerStoreId)
                .orElseThrow(() -> new EntityNotFoundException("Store not found: " + resellerStoreId));
        String trimmedNote = note == null || note.isBlank() ? null : note.trim();
        if (trimmedNote != null && trimmedNote.length() > 500) trimmedNote = trimmedNote.substring(0, 500);

        DropshippingPayout payout = payoutRepository.save(DropshippingPayout.builder()
                .sourceStore(source)
                .resellerStore(reseller)
                .amount(amount)
                .note(trimmedNote)
                .recordedBy(userId)
                .build());

        BigDecimal remaining = balance.subtract(amount);
        notificationService.notify(
                notificationRecipients.supervisorsOf(resellerStoreId),
                userId,
                NotificationType.PAYMENT,
                "Versement de marge dropshipping",
                "%s vous a versé %s. Reste dû : %s".formatted(source.getStoreName(),
                        amount.stripTrailingZeros().toPlainString(), remaining.stripTrailingZeros().toPlainString()),
                ICON,
                Map.of("sourceStoreId", String.valueOf(sourceStoreId), "resellerStoreId", String.valueOf(resellerStoreId),
                        "flow", "dropshipping"));
        return payout;
    }
}
