package com.oxtore.backend.feed;

import com.oxtore.backend.common.config.CurrencyCatalog;
import com.oxtore.backend.common.security.StoreAccess;
import com.oxtore.backend.product.entity.Product;
import com.oxtore.backend.product.enums.ProductStatus;
import com.oxtore.backend.product.enums.SaleType;
import com.oxtore.backend.product.enums.TransactionMode;
import com.oxtore.backend.product.repository.ProductRepository;
import com.oxtore.backend.stock.entity.Stock;
import com.oxtore.backend.stock.repository.StockRepository;
import com.oxtore.backend.store.entity.Store;
import com.oxtore.backend.store.service.StoreRelations;
import com.oxtore.backend.upload.ImageUrlResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The feed ("threads") seen by the current user, from the point of view of their active boutique:
 * <ul>
 *   <li>every public (retail) offer, from any boutique;</li>
 *   <li>every offer of the boutiques that supply the active boutique (its "sources": accepted relation where the
 *       active boutique is the reseller), including their wholesale / consignment offers, which are flagged
 *       {@code special} so the app can frame them.</li>
 * </ul>
 * Non-partner boutiques therefore only show their public offers; each item says how its boutique relates to the
 * active boutique, whether the user may order it ({@code canOrder}: consignment is for approved resellers) and
 * whether they may send it a partnership request (managers only).
 * One item per offer (stock row): the same product sold by two boutiques is two threads; likes are per product.
 */
@Service
@RequiredArgsConstructor
public class FeedService {

    private final StoreRelations storeRelations;
    private final StockRepository stockRepository;
    private final ProductRepository productRepository;
    private final ProductLikeRepository likeRepository;
    private final ImageUrlResolver imageUrlResolver;

    /** Newest first. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> feed(Long userId) {
        return feed(userId, false);
    }

    /**
     * {@code publicOnly}: the "Tout" tab, i.e. the marketplace's public offers only (no source trade offers), with the
     * same per-user likes and relations as the feed.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> feed(Long userId, boolean publicOnly) {
        StoreRelations.View view = storeRelations.forUser(userId);
        boolean mayRequest = view.activeRole() != null && StoreAccess.MANAGERS.contains(view.activeRole());

        // Public offers + everything the sources offer; a source's retail stock appears in both lists, hence the map.
        Map<Long, Stock> offers = new LinkedHashMap<>();
        stockRepository.findBySaleTypeIn(SaleType.SOLD_RETAIL).forEach(s -> offers.put(s.getId(), s));
        if (!publicOnly) view.sourceIds().forEach(id -> stockRepository.findByStore_Id(id).forEach(s -> offers.putIfAbsent(s.getId(), s)));

        List<Stock> visible = offers.values().stream()
                .filter(s -> s.getProduct().getStatus() != ProductStatus.ARCHIVED)
                .filter(view::isVisible)
                .sorted(Comparator.comparing(Stock::getCreatedAt, Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder())))
                .toList();

        Set<Long> productIds = visible.stream().map(s -> s.getProduct().getId()).collect(Collectors.toSet());
        Map<Long, Long> likeCounts = new HashMap<>();
        Set<Long> liked = new HashSet<>();
        if (!productIds.isEmpty()) {
            likeRepository.countByProductIds(productIds).forEach(row -> likeCounts.put((Long) row[0], (Long) row[1]));
            liked.addAll(likeRepository.likedAmong(userId, productIds));
        }

        return visible.stream().map(stock -> {
            String relation = view.relationTo(stock.getStore().getId());
            boolean special = StoreRelations.SOURCE.equals(relation) && isTradeOffer(stock);
            return toItem(stock, relation, special, mayRequest && StoreRelations.NONE.equals(relation),
                    view.canOrder(stock), view.activeStoreId(),
                    likeCounts.getOrDefault(stock.getProduct().getId(), 0L), liked.contains(stock.getProduct().getId()));
        }).toList();
    }

    /** The user's favourites, same item shape as the feed, one item per liked product. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> liked(Long userId) {
        Set<Object> seen = new HashSet<>();
        return feed(userId).stream()
                .filter(item -> Boolean.TRUE.equals(item.get("liked")))
                .filter(item -> seen.add(item.get("id")))
                .toList();
    }

    /** Likes or unlikes a product; empty when the product doesn't exist or is archived. */
    @Transactional
    public Optional<Map<String, Object>> toggleLike(Long productId, Long userId) {
        Optional<Product> product = productRepository.findById(productId)
                .filter(p -> p.getStatus() != ProductStatus.ARCHIVED);
        if (product.isEmpty()) return Optional.empty();

        boolean liked;
        if (likeRepository.existsByProductIdAndUserId(productId, userId)) {
            likeRepository.deleteLike(productId, userId);
            liked = false;
        } else {
            likeRepository.save(new ProductLike(productId, userId));
            liked = true;
        }
        // int: JacksonConfig serializes every long as a JSON string, the app expects a number.
        return Optional.of(Map.of("liked", liked, "likes", (int) likeRepository.countByProductId(productId)));
    }

    /** Wholesale or consignment: an offer for resellers rather than for the public. */
    private static boolean isTradeOffer(Stock stock) {
        return stock.getSaleType() != SaleType.RETAIL
                || (stock.getTransactionMode() != null && stock.getTransactionMode().allowsConsignment());
    }

    private Map<String, Object> toItem(Stock stock, String relation, boolean special, boolean canRequestPartnership,
                                       boolean canOrder, Long viewerStoreId, long likes, boolean liked) {
        Product p = stock.getProduct();
        Store store = stock.getStore();

        Map<String, Object> owner = new LinkedHashMap<>();
        owner.put("id", store.getId());
        owner.put("name", store.getStoreName());
        owner.put("logo", imageUrlResolver.toPublicUrl(store.getLogo()));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", p.getId());
        item.put("stockId", stock.getId());
        item.put("name", p.getProductName());
        item.put("price", stock.getRetailPrice());
        item.put("currency", CurrencyCatalog.orDefault(store.getCurrency()));
        item.put("wholesalePrice", special ? stock.getMarketPrice() : null);
        item.put("images", imageUrlResolver.urls(p));
        item.put("category", p.getCategory() != null ? p.getCategory() : "all");
        item.put("condition", p.getCondition().name());
        item.put("saleType", stock.getSaleType() == null ? "retail" : stock.getSaleType().apiValue());
        item.put("transactionMode", TransactionMode.apiValueOf(stock.getTransactionMode()));
        item.put("special", special);
        item.put("relation", relation);
        item.put("canRequestPartnership", canRequestPartnership);
        item.put("canOrder", canOrder);
        item.put("stock", stock.getAvailableQuantity());
        item.put("ownerBoutiqueId", store.getId());
        item.put("boutiqueAddress", store.getLocation());
        item.put("ownerBoutique", owner);
        item.put("likes", (int) likes); // int, not long: longs are serialized as strings
        item.put("liked", liked);
        if (stock.getTransactionMode() == TransactionMode.DROPSHIPPING) {
            Long myStockId = viewerStoreId == null ? null
                    : stockRepository.findByProduct_IdAndStore_Id(p.getId(), viewerStoreId)
                            .filter(s -> s.getDropshippingSource() != null
                                    && s.getDropshippingSource().getId().equals(stock.getId()))
                            .map(Stock::getId).orElse(null);
            item.put("myDropshippingStockId", myStockId);
        }
        return item;
    }
}
