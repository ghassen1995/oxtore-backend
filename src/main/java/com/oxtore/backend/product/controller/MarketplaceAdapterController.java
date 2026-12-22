package com.oxtore.backend.product.controller;

import com.oxtore.backend.common.config.CurrencyCatalog;
import com.oxtore.backend.common.error.ApiException;
import com.oxtore.backend.common.security.StoreAccess;
import com.oxtore.backend.product.DTOs.CategoryResponse;
import com.oxtore.backend.product.entity.Product;
import com.oxtore.backend.product.enums.SaleType;
import com.oxtore.backend.product.enums.TransactionMode;
import com.oxtore.backend.product.repository.CategoryRepository;
import com.oxtore.backend.stock.entity.Stock;
import com.oxtore.backend.stock.repository.StockRepository;
import com.oxtore.backend.store.entity.Store;
import com.oxtore.backend.product.enums.ProductStatus;
import com.oxtore.backend.store.service.StoreRelations;
import com.oxtore.backend.upload.ImageUrlResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/marketplace")
@RequiredArgsConstructor
public class MarketplaceAdapterController {

    private final CategoryRepository categoryRepository;
    private final StockRepository stockRepository;
    private final ImageUrlResolver imageUrlResolver;
    private final StoreRelations storeRelations;

    @GetMapping("/categories")
    public ResponseEntity<List<CategoryResponse>> getCategories() {
        // slug is never empty: the app keys filters and translations on it.
        List<CategoryResponse> categories = categoryRepository.findAll().stream()
                .map(c -> {
                    String slug = slugOf(c.getSlug(), c.getName());
                    return new CategoryResponse(slug, c.getName(), c.getIcon(), slug);
                })
                .filter(c -> !c.slug().isEmpty())
                .toList();
        return ResponseEntity.ok(categories);
    }

    /**
     * Public offers (retail or "both"), plus dropshipping offers of the caller's accepted sources (dropshipping
     * is wholesale-only, so it would otherwise never reach this retail/both listing). Each item carries
     * {@code relation} (its boutique's relation to the caller's active boutique) and {@code canOrder} (false for
     * consignment offers when the caller isn't an approved reseller, always false for dropshipping).
     */
    @Transactional(readOnly = true)
    @GetMapping("/products")
    public ResponseEntity<Map<String, Object>> getMarketplaceProducts(HttpServletRequest http) {
        StoreRelations.View view = storeRelations.forUser(StoreAccess.currentUserId(http));
        Map<Long, Stock> byId = new LinkedHashMap<>();
        stockRepository.findBySaleTypeIn(SaleType.SOLD_RETAIL).forEach(s -> byId.put(s.getId(), s));
        stockRepository.findByStore_IdInAndTransactionMode(view.sourceIds(), TransactionMode.DROPSHIPPING)
                .forEach(s -> byId.putIfAbsent(s.getId(), s));
        List<Map<String, Object>> data = byId.values().stream()
                .filter(s -> s.getProduct().getStatus() != ProductStatus.ARCHIVED)
                .filter(view::isVisible)
                .map(s -> toMarketplaceProductShape(s, view))
                .toList();
        return ResponseEntity.ok(Map.of("data", data, "meta", Map.of("total", data.size())));
    }

    /**
     * One offer, same shape as a list item. {@code boutiqueId} picks the seller when several boutiques offer the
     * product; otherwise the product's own boutique, else the first offer the caller may see. Besides public offers,
     * trade offers of the caller's own boutique and of its sources are visible here (as in the feed).
     */
    @Transactional(readOnly = true)
    @GetMapping("/products/{id}")
    public ResponseEntity<Map<String, Object>> getMarketplaceProduct(@PathVariable("id") Long productId,
                                                                     @RequestParam(required = false) Long boutiqueId,
                                                                     HttpServletRequest http) {
        StoreRelations.View view = storeRelations.forUser(StoreAccess.currentUserId(http));
        Stock stock = stockRepository.findByProduct_Id(productId).stream()
                .filter(s -> s.getProduct().getStatus() != ProductStatus.ARCHIVED)
                .filter(s -> boutiqueId == null || s.getStore().getId().equals(boutiqueId))
                .filter(view::isVisible)
                .min(Comparator.comparing((Stock s) -> !s.getStore().getId().equals(s.getProduct().getStoreId()))
                        .thenComparing(Stock::getId))
                .orElseThrow(() -> ApiException.notFound("PRODUCT_NOT_FOUND", "Product not found"));
        return ResponseEntity.ok(toMarketplaceProductShape(stock, view));
    }

    /** The stored slug, else one derived from the name ("Maison & Jardin" -> "maison-jardin"). */
    static String slugOf(String slug, String name) {
        if (slug != null && !slug.isBlank()) return slug.trim();
        if (name == null) return "";
        String ascii = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return ascii.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }

    private Map<String, Object> toMarketplaceProductShape(Stock stock, StoreRelations.View view) {
        Product p = stock.getProduct();
        Store store = stock.getStore();

        List<String> images = imageUrlResolver.urls(p);

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", p.getId());
        map.put("stockId", stock.getId());
        map.put("name", p.getProductName());
        map.put("category", p.getCategory() != null ? p.getCategory() : "all");
        map.put("condition", p.getCondition().name());
        // The marketplace sells at the retail price; BOTH offers are shown as retail here.
        map.put("saleType", stock.getSaleType() == SaleType.WHOLESALE ? "WHOLESALE" : "RETAIL");
        map.put("saleMode", stock.getSaleType() == null ? "retail" : stock.getSaleType().apiValue());
        map.put("description", p.getDescription() != null ? p.getDescription() : "");
        map.put("image", images.isEmpty() ? "" : images.get(0));
        map.put("images", images);
        map.put("price", stock.getRetailPrice());
        map.put("currency", CurrencyCatalog.orDefault(store.getCurrency()));
        map.put("stock", stock.getAvailableQuantity());
        map.put("boutique", store.getStoreName());
        map.put("boutiqueId", store.getId());
        map.put("boutiqueAddress", store.getLocation());
        map.put("transactionMode", TransactionMode.apiValueOf(stock.getTransactionMode()));
        map.put("relation", view.relationTo(store.getId()));
        map.put("canOrder", view.canOrder(stock));
        if (stock.getTransactionMode() == TransactionMode.DROPSHIPPING) {
            Long myStockId = view.activeStoreId() == null ? null
                    : stockRepository.findByProduct_IdAndStore_Id(p.getId(), view.activeStoreId())
                            .filter(s -> s.getDropshippingSource() != null
                                    && s.getDropshippingSource().getId().equals(stock.getId()))
                            .map(Stock::getId).orElse(null);
            map.put("myDropshippingStockId", myStockId);
            map.put("resellerMargin", stock.getResellerMargin());
        }
        return map;
    }
}
