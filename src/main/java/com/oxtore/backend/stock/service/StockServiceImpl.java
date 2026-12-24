package com.oxtore.backend.stock.service;

import com.oxtore.backend.product.DTOs.CommissionRuleRequest;
import com.oxtore.backend.product.DTOs.WholesalePriceTierRequest;
import com.oxtore.backend.product.entity.CommissionRule;
import com.oxtore.backend.product.entity.Product;
import com.oxtore.backend.product.entity.WholesalePriceTier;
import com.oxtore.backend.product.enums.SaleType;
import com.oxtore.backend.product.enums.TransactionMode;
import com.oxtore.backend.notification.enums.NotificationType;
import com.oxtore.backend.notification.service.NotificationRecipients;
import com.oxtore.backend.notification.service.NotificationService;
import com.oxtore.backend.product.exceptions.MarketPriceNotAllowedException;
import com.oxtore.backend.product.exceptions.WholeSaleIsEmptyException;
import com.oxtore.backend.product.exceptions.WholeSaleIsNotAllowedException;
import com.oxtore.backend.product.repository.ProductRepository;
import com.oxtore.backend.stock.entity.Stock;
import com.oxtore.backend.stock.entity.StockActivity;
import com.oxtore.backend.stock.enums.SettlementStatus;
import com.oxtore.backend.stock.exceptions.InsufficientStockException;
import com.oxtore.backend.stock.exceptions.StockAlreadyExistsException;
import com.oxtore.backend.stock.repository.StockActivityRepository;
import com.oxtore.backend.stock.repository.StockRepository;
import com.oxtore.backend.store.entity.Store;
import com.oxtore.backend.store.repository.StoreRepository;
import jakarta.persistence.EntityNotFoundException;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@AllArgsConstructor
public class StockServiceImpl implements StockService {

    private static final String ICON = "cash-outline";

    private final StockRepository stockRepository;
    private final ProductRepository productRepository;
    private final StoreRepository storeRepository;
    private final StockActivityRepository stockActivityRepository;
    private final NotificationService notificationService;
    private final NotificationRecipients notificationRecipients;

    @Override
    @Transactional
    public Stock createStock(Long storeId, Long productId, Integer quantity,
                             SaleType saleType, TransactionMode transactionMode, boolean isPublic,
                             BigDecimal retailPrice, BigDecimal marketPrice, BigDecimal resellerMargin,
                             CommissionRuleRequest commissionRuleRequest,
                             List<WholesalePriceTierRequest> wholesalePriceTierRequests,
                             Long sourceSupplyRequestId) {

        if (stockRepository.findByProduct_IdAndStore_Id(productId, storeId).isPresent()) {
            throw new StockAlreadyExistsException(productId, storeId);
        }

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new EntityNotFoundException("Product not found: " + productId));
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new EntityNotFoundException("Store not found: " + storeId));

       // validateStockRules(saleType, marketPrice, commissionRuleRequest, wholesalePriceTierRequests);

        Stock stock = Stock.builder()
                .product(product)
                .store(store)
                .quantity(quantity)
                .saleType(saleType)
                .transactionMode(transactionMode)
                .publicListing(isPublic)
                .retailPrice(retailPrice)
                .marketPrice(marketPrice)
                .resellerMargin(resellerMargin)
                .sourceSupplyRequestId(sourceSupplyRequestId)
                .build();

        CommissionRule commissionRule = mapCommissionRule(commissionRuleRequest);
        if (commissionRule != null) {
            commissionRule.setStock(stock);
            stock.setCommissionRule(commissionRule);
        }

        List<WholesalePriceTier> tiers = mapWholesaleTiers(wholesalePriceTierRequests);
        tiers.forEach(tier -> tier.setStock(stock));
        stock.setWholesalePriceTiers(tiers);

        return stockRepository.save(stock);
    }

    private void validateStockRules(SaleType saleType, BigDecimal marketPrice,
                                    CommissionRuleRequest commissionRule,
                                    List<WholesalePriceTierRequest> wholesalePriceTiers) {

        if (saleType != SaleType.WHOLESALE && marketPrice != null) {
            throw new MarketPriceNotAllowedException();
        }
        if (saleType == SaleType.WHOLESALE && (wholesalePriceTiers == null || wholesalePriceTiers.isEmpty())) {
            throw new WholeSaleIsEmptyException();
        }
        if (saleType == SaleType.RETAIL && wholesalePriceTiers != null && !wholesalePriceTiers.isEmpty()) {
            throw new WholeSaleIsNotAllowedException();
        }
    }

    /**
     * A dropshipping-linked stock (see {@link Stock#getDropshippingSource()}) holds no quantity of its own: the
     * sale is recorded against the reseller's own stock (so it shows in their sales history and prices at
     * their margin-inclusive retail price), but the quantity actually taken is the source's, row-locked the
     * same way a non-linked sale locks its own row.
     */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public StockActivity recordSale(Long stockId, Integer quantitySold, Long soldBy) {
        if (quantitySold == null || quantitySold <= 0) {
            throw new IllegalArgumentException("Sale quantity must be positive");
        }
        Stock stock = stockRepository.findByIdForUpdate(stockId)
                .orElseThrow(() -> new EntityNotFoundException("Stock not found: " + stockId));
        Stock quantityHolder = stock.getDropshippingSource() != null
                ? stockRepository.findByIdForUpdate(stock.getDropshippingSource().getId())
                        .orElseThrow(() -> new EntityNotFoundException(
                                "Source stock not found: " + stock.getDropshippingSource().getId()))
                : stock;
        if (quantityHolder.getQuantity() < quantitySold) {
            throw new InsufficientStockException(quantityHolder.getId(), quantityHolder.getQuantity(), quantitySold);
        }

        quantityHolder.setQuantity(quantityHolder.getQuantity() - quantitySold);
        stockRepository.save(quantityHolder);

        // Dropshipping sales never make the reseller owe the source (it's the other way around — the source
        // owes the reseller their margin, tracked separately, not through settlementStatus/StockActivity).
        StockActivity activity = StockActivity.builder()
                .stock(stock)
                .quantitySold(quantitySold)
                .unitPrice(stock.getRetailPrice())
                .soldBy(soldBy)
                .settlementStatus(stock.getDropshippingSource() == null && owesSource(stock)
                        ? SettlementStatus.UNSETTLED : SettlementStatus.SETTLED)
                .build();
        StockActivity saved = stockActivityRepository.save(activity);
        if (stock.getDropshippingSource() != null) {
            notifyDropshippingSale(stock, saved);
        }
        return saved;
    }

    /** The reseller earns a margin on every dropshipping sale, paid out later by the source
     *  (see DropshippingSettlementService) — let them know right away, not just once the source pays up.
     *  No actor to exclude: in a small boutique the manager who rang up the sale IS the recipient, and
     *  they should still be told they just earned a margin on it. */
    private void notifyDropshippingSale(Stock resellerStock, StockActivity sale) {
        Store sourceStore = resellerStock.getDropshippingSource().getStore();
        BigDecimal margin = DropshippingSettlementService.marginOf(sale);
        notificationService.notify(
                notificationRecipients.supervisorsOf(resellerStock.getStore().getId()),
                null,
                NotificationType.COMMISSION,
                "Vente en dropshipping",
                "%d × %s vendu(s) · vous gagnez %s".formatted(
                        sale.getQuantitySold(), resellerStock.getProduct().getProductName(),
                        margin.stripTrailingZeros().toPlainString()),
                ICON,
                Map.of("sourceStoreId", String.valueOf(sourceStore.getId()),
                        "resellerStoreId", String.valueOf(resellerStock.getStore().getId())));
    }

    @Override
    @Transactional
    public Stock reclaimStock(Long stockId, Integer reclaimQuantity) {
        Stock stock = stockRepository.findById(stockId)
                .orElseThrow(() -> new EntityNotFoundException("Stock not found: " + stockId));

        if (reclaimQuantity <= 0) {
            throw new IllegalArgumentException("Reclaim quantity must be positive");
        }
        if (stock.getQuantity() < reclaimQuantity) {
            throw new InsufficientStockException(stockId, stock.getQuantity(), reclaimQuantity);
        }

        stock.setQuantity(stock.getQuantity() - reclaimQuantity);
        return stockRepository.save(stock);
    }

    @Override
    public List<Stock> getStoreStock(Long storeId) {
        return stockRepository.findByStore_Id(storeId);
    }

    private CommissionRule mapCommissionRule(CommissionRuleRequest request) {
        if (request == null) {
            return null;
        }
        return CommissionRule.builder()
                .levelOneCommission(request.levelOneCommission())
                .levelTwoCommission(request.levelTwoCommission())
                .levelThreeCommission(request.levelThreeCommission())
                .build();
    }

    private List<WholesalePriceTier> mapWholesaleTiers(List<WholesalePriceTierRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return new ArrayList<>();
        }
        return requests.stream()
                .map(r -> WholesalePriceTier.builder()
                        .minQuantity(r.minQuantity())
                        .unitPrice(r.unitPrice())
                        .build())
                .toList();
    }
    @Override
    public Stock getStock(Long productId, Long storeId) {
        return stockRepository.findByProduct_IdAndStore_Id(productId, storeId)
                .orElseThrow(() -> new EntityNotFoundException(
                        "Stock not found for product %d at store %d".formatted(productId, storeId)));
    }

    /**
     * A product created by another store was received from it (supply request), so the sale is owed to that store
     * until it records a payment (ResellerSettlementService); the store's own consignment stock stays unsettled as before.
     */
    private static boolean owesSource(Stock stock) {
        Long ownerStoreId = stock.getProduct().getStoreId();
        boolean resold = ownerStoreId != null && !ownerStoreId.equals(stock.getStore().getId());
        return resold || stock.getTransactionMode() == TransactionMode.CONSIGNMENT;
    }
}
