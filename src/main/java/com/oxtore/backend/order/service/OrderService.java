package com.oxtore.backend.order.service;

import com.oxtore.backend.common.config.CurrencyCatalog;
import com.oxtore.backend.common.error.ApiException;
import com.oxtore.backend.common.security.StoreAccess;
import com.oxtore.backend.common.validation.InputRules;
import com.oxtore.backend.store.entity.Store;
import com.oxtore.backend.store.service.StoreRelations;
import org.springframework.http.HttpStatus;
import com.oxtore.backend.notification.enums.NotificationType;
import com.oxtore.backend.notification.service.NotificationRecipients;
import com.oxtore.backend.notification.service.NotificationService;
import com.oxtore.backend.order.DTO.OrderResponse;
import com.oxtore.backend.order.DTO.PlaceOrderRequest;
import com.oxtore.backend.order.entity.CustomerOrder;
import com.oxtore.backend.order.entity.CustomerOrderItem;
import com.oxtore.backend.order.enums.OrderStatus;
import com.oxtore.backend.order.enums.PaymentMethod;
import com.oxtore.backend.order.repository.CustomerOrderRepository;
import com.oxtore.backend.product.entity.Product;
import com.oxtore.backend.product.enums.ProductStatus;
import com.oxtore.backend.stock.entity.Stock;
import com.oxtore.backend.stock.repository.StockRepository;
import com.oxtore.backend.stock.service.StockService;
import com.oxtore.backend.upload.ImageUrlResolver;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Marketplace orders paid cash on delivery. Placing an order only checks stock; stock is taken (as a sale, so it
 * shows in the store's sales history) when the store confirms. Then the store ships and marks it delivered.
 */
@Service
@RequiredArgsConstructor
public class OrderService {

    private static final String REFERENCE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ICON = "receipt-outline";

    private final CustomerOrderRepository orderRepository;
    private final StockRepository stockRepository;
    private final StockService stockService;
    private final StoreAccess storeAccess;
    private final NotificationService notificationService;
    private final NotificationRecipients notificationRecipients;
    private final ImageUrlResolver imageUrlResolver;
    private final StoreRelations storeRelations;
    private final CurrencyCatalog currencyCatalog;

    // ─── Buyer ────────────────────────────────────────────────────────

    /**
     * One order per boutique in the cart, all or nothing: if any line fails (unavailable, out of stock, consignment
     * not allowed) nothing is created and the error names the line ({@code field: "items[i]"}). Prices and the
     * delivery fee are computed here; the client's {@code deliveryFee} is only an estimate and is ignored for
     * boutiques whose currency is known.
     */
    @Transactional
    public List<OrderResponse> place(Long buyerId, PlaceOrderRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw ApiException.validation("items", "Your cart is empty");
        }
        String name = InputRules.personName(request.customerName(), "customerName", "Full name", true);
        String phone = InputRules.phone(request.customerPhone(), "customerPhone", true);
        String city = InputRules.text(request.city(), "city", "City", 100, true);
        String address = InputRules.text(request.address(), "address", "Address", 255, true);
        String note = InputRules.text(request.note(), "note", "Note", 500, false);
        PaymentMethod paymentMethod;
        try {
            paymentMethod = PaymentMethod.fromApi(request.paymentMethod());
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("paymentMethod", String.valueOf(e.getMessage()));
        }
        BigDecimal clientFee = request.deliveryFee() == null ? BigDecimal.ZERO : request.deliveryFee();
        if (clientFee.signum() < 0) throw ApiException.validation("deliveryFee", "Delivery fee can't be negative");

        // boutiqueId (the storefront the buyer saw) -> (productId -> quantity), in cart order, the same
        // product added twice merged; lineIndex keeps the first request index of each line for error reporting.
        Map<Long, Map<Long, Integer>> byStorefront = new LinkedHashMap<>();
        Map<String, Integer> lineIndex = new HashMap<>();
        for (int i = 0; i < request.items().size(); i++) {
            PlaceOrderRequest.Item item = request.items().get(i);
            if (item == null || item.productId() == null || item.boutiqueId() == null) {
                throw ApiException.validation("items[" + i + "]", "Each item needs a product and a boutique");
            }
            if (item.quantity() == null || item.quantity() <= 0) {
                throw ApiException.validation("items[" + i + "]", "Quantity must be at least 1");
            }
            byStorefront.computeIfAbsent(item.boutiqueId(), k -> new LinkedHashMap<>())
                    .merge(item.productId(), item.quantity(), Integer::sum);
            lineIndex.putIfAbsent(item.boutiqueId() + ":" + item.productId(), i);
        }

        StoreRelations.View buyer = storeRelations.forUser(buyerId);

        // Resolve every line's stock and the store that actually fulfils it — a dropshipping item bought from
        // a reseller's storefront is fulfilled (and confirmed) by its source, not the reseller, so it ends up
        // in a different order even when bought alongside the reseller's own items from the same storefront.
        record ResolvedLine(Stock stock, int quantity) {
            Store fulfillingStore() {
                Stock source = stock.getDropshippingSource();
                return source != null ? source.getStore() : stock.getStore();
            }
        }
        Map<Long, List<ResolvedLine>> byFulfillingStore = new LinkedHashMap<>();
        for (Map.Entry<Long, Map<Long, Integer>> storefrontEntry : byStorefront.entrySet()) {
            for (Map.Entry<Long, Integer> line : storefrontEntry.getValue().entrySet()) {
                String field = "items[" + lineIndex.get(storefrontEntry.getKey() + ":" + line.getKey()) + "]";
                Stock stock = orderableStock(line.getKey(), storefrontEntry.getKey(), line.getValue(), field);
                if (!buyer.canOrder(stock)) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "CONSIGNMENT_NOT_ALLOWED",
                            "%s is reserved for partner resellers of %s".formatted(
                                    stock.getProduct().getProductName(), stock.getStore().getStoreName()), field);
                }
                ResolvedLine resolved = new ResolvedLine(stock, line.getValue());
                byFulfillingStore.computeIfAbsent(resolved.fulfillingStore().getId(), k -> new ArrayList<>())
                        .add(resolved);
            }
        }

        List<CustomerOrder> orders = new ArrayList<>();
        for (List<ResolvedLine> lines : byFulfillingStore.values()) {
            CustomerOrder order = CustomerOrder.builder()
                    .reference(newReference())
                    .buyerId(buyerId)
                    .status(OrderStatus.PENDING)
                    .paymentMethod(paymentMethod)
                    .customerName(name)
                    .customerPhone(phone)
                    .deliveryCity(city)
                    .deliveryAddress(address)
                    .note(note)
                    .store(lines.get(0).fulfillingStore())
                    .build();

            BigDecimal subtotal = BigDecimal.ZERO;
            for (ResolvedLine line : lines) {
                Stock stock = line.stock();
                // The price stays the storefront's own (source price + margin for a dropshipping listing);
                // only fulfilment (order.store, above) moves to the source.
                BigDecimal lineTotal = stock.getRetailPrice().multiply(BigDecimal.valueOf(line.quantity()));
                order.addItem(CustomerOrderItem.builder()
                        .product(stock.getProduct())
                        .productName(stock.getProduct().getProductName())
                        .unitPrice(stock.getRetailPrice())
                        .quantity(line.quantity())
                        .lineTotal(lineTotal)
                        .stockId(stock.getId())
                        .build());
                subtotal = subtotal.add(lineTotal);
            }
            BigDecimal deliveryFee = deliveryFee(order.getStore(), clientFee);
            order.setDeliveryFee(deliveryFee);
            order.setSubtotal(subtotal);
            order.setTotal(subtotal.add(deliveryFee));
            orders.add(orderRepository.save(order));
        }

        for (CustomerOrder order : orders) {
            notificationService.notify(
                    notificationRecipients.managersOf(order.getStore().getId()),
                    buyerId,
                    NotificationType.ORDER,
                    "Nouvelle commande",
                    "%s · %d article(s) · %s, %s".formatted(
                            order.getReference(), itemCount(order), order.getCustomerName(), order.getDeliveryCity()),
                    ICON,
                    meta(order, "store"));
        }
        return orders.stream().map(this::toResponse).toList();
    }

    /** The flat fee of the boutique's currency; the client's estimate only for boutiques with no stored currency. */
    private BigDecimal deliveryFee(Store store, BigDecimal clientEstimate) {
        return currencyCatalog.find(store.getCurrency())
                .map(CurrencyCatalog.Currency::deliveryFee)
                .orElse(clientEstimate);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> listForBuyer(Long buyerId) {
        return orderRepository.findByBuyerIdOrderByCreatedAtDesc(buyerId).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public OrderResponse getForBuyer(Long buyerId, Long orderId) {
        return toResponse(buyersOrder(buyerId, orderId));
    }

    /** Only while the store hasn't confirmed it yet; nothing to give back since stock is taken on confirmation. */
    @Transactional
    public OrderResponse cancelByBuyer(Long buyerId, Long orderId) {
        CustomerOrder order = buyersOrder(buyerId, orderId);
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new IllegalStateException("This order can no longer be cancelled");
        }
        order.setStatus(OrderStatus.CANCELLED);
        notificationService.notify(
                notificationRecipients.managersOf(order.getStore().getId()),
                buyerId,
                NotificationType.ORDER,
                "Commande annulée",
                "%s a été annulée par le client".formatted(order.getReference()),
                ICON,
                meta(order, "store"));
        return toResponse(order);
    }

    // ─── Store (supervisors and managers) ─────────────────────────────

    @Transactional(readOnly = true)
    public List<OrderResponse> listForStore(Long userId, Long storeId, String status) {
        storeAccess.require(userId, storeId, StoreAccess.OPERATIONS);
        List<CustomerOrder> orders = status == null || status.isBlank() || status.equalsIgnoreCase("all")
                ? orderRepository.findByStore_IdOrderByCreatedAtDesc(storeId)
                : orderRepository.findByStore_IdAndStatusOrderByCreatedAtDesc(storeId, OrderStatus.fromApi(status));
        return orders.stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public OrderResponse getForStore(Long userId, Long storeId, Long orderId) {
        storeAccess.require(userId, storeId, StoreAccess.OPERATIONS);
        return toResponse(storesOrder(storeId, orderId));
    }

    /**
     * confirmed (takes the stock, recorded as sales), shipped, delivered (cash collected) or rejected, following
     * {@link OrderStatus#storeTransitions()}.
     */
    @Transactional
    public OrderResponse updateStatusByStore(Long userId, Long storeId, Long orderId, String status, String reason) {
        storeAccess.require(userId, storeId, StoreAccess.OPERATIONS);
        CustomerOrder order = storesOrder(storeId, orderId);
        OrderStatus target = OrderStatus.fromApi(status);
        if (!order.getStatus().storeTransitions().contains(target)) {
            throw new IllegalStateException("An order that is %s can't be marked %s"
                    .formatted(order.getStatus().apiValue(), target.apiValue()));
        }

        if (target == OrderStatus.CONFIRMED) {
            for (CustomerOrderItem item : order.getItems()) {
                // Use the exact row resolved when the order was placed (the reseller's dropshipping-linked
                // copy, for a dropshipped item) — re-deriving by product+store would land on the source's own
                // stock instead and silently skip the dropshipping settlement. Older orders have no stockId.
                Stock stock = item.getStockId() != null
                        ? stockRepository.findById(item.getStockId())
                                .orElseThrow(() -> new IllegalStateException(
                                        "%s is no longer in this boutique's stock".formatted(item.getProductName())))
                        : stockRepository.findByProduct_IdAndStore_Id(item.getProduct().getId(), storeId)
                                .orElseThrow(() -> new IllegalStateException(
                                        "%s is no longer in this boutique's stock".formatted(item.getProductName())));
                int available = stock.getAvailableQuantity();
                if (available < item.getQuantity()) {
                    throw new IllegalStateException("Not enough stock for %s: %d left, the order needs %d"
                            .formatted(item.getProductName(), available, item.getQuantity()));
                }
                stockService.recordSale(stock.getId(), item.getQuantity(), userId);
            }
        }
        if (target == OrderStatus.REJECTED) {
            order.setRejectionReason(optional(reason, "Reason", 255));
        }
        order.setStatus(target);

        notificationService.notify(
                List.of(order.getBuyerId()),
                userId,
                NotificationType.ORDER,
                buyerTitle(target),
                "%s · %s".formatted(order.getReference(), order.getStore().getStoreName()),
                ICON,
                meta(order, "buyer"));
        return toResponse(order);
    }

    // ─── Helpers ──────────────────────────────────────────────────────

    private Stock orderableStock(Long productId, Long storeId, int quantity, String field) {
        Stock stock = stockRepository.findByProduct_IdAndStore_Id(productId, storeId)
                .filter(s -> s.getSaleType() != null && s.getSaleType().isRetail())
                .filter(s -> s.getProduct().getStatus() != ProductStatus.ARCHIVED)
                .filter(s -> s.getRetailPrice() != null)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "PRODUCT_UNAVAILABLE",
                        "A product in your cart is no longer available", field));
        int available = stock.getAvailableQuantity();
        if (available < quantity) {
            Product p = stock.getProduct();
            throw new ApiException(HttpStatus.CONFLICT, "OUT_OF_STOCK", available == 0
                    ? "%s is out of stock".formatted(p.getProductName())
                    : "Only %d left of %s".formatted(available, p.getProductName()), field);
        }
        return stock;
    }

    private CustomerOrder buyersOrder(Long buyerId, Long orderId) {
        return orderRepository.findById(orderId)
                .filter(o -> o.getBuyerId().equals(buyerId))
                .orElseThrow(() -> new EntityNotFoundException("Order not found"));
    }

    private CustomerOrder storesOrder(Long storeId, Long orderId) {
        return orderRepository.findById(orderId)
                .filter(o -> o.getStore().getId().equals(storeId))
                .orElseThrow(() -> new EntityNotFoundException("Order not found"));
    }

    private String newReference() {
        String reference;
        do {
            StringBuilder sb = new StringBuilder("OXT-");
            for (int i = 0; i < 8; i++) sb.append(REFERENCE_ALPHABET.charAt(RANDOM.nextInt(REFERENCE_ALPHABET.length())));
            reference = sb.toString();
        } while (orderRepository.existsByReference(reference));
        return reference;
    }

    private static String buyerTitle(OrderStatus status) {
        return switch (status) {
            case CONFIRMED -> "Commande confirmée";
            case SHIPPED -> "Commande expédiée";
            case DELIVERED -> "Commande livrée";
            case REJECTED -> "Commande refusée";
            default -> "Commande mise à jour";
        };
    }

    /** audience: "store" (opens the boutique's order) or "buyer" (opens My orders). */
    private static Map<String, String> meta(CustomerOrder order, String audience) {
        return Map.of("orderId", String.valueOf(order.getId()),
                "boutiqueId", String.valueOf(order.getStore().getId()),
                "reference", order.getReference(),
                "audience", audience);
    }

    private static int itemCount(CustomerOrder order) {
        return order.getItems().stream().mapToInt(CustomerOrderItem::getQuantity).sum();
    }

    private static String required(String value, String field, int max) {
        String v = optional(value, field, max);
        if (v == null) throw new IllegalArgumentException(field + " is required");
        return v;
    }

    private static String optional(String value, String field, int max) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (v.length() > max) throw new IllegalArgumentException(field + " is too long (max " + max + ")");
        return v;
    }

    private OrderResponse toResponse(CustomerOrder o) {
        List<OrderResponse.Item> items = o.getItems().stream()
                .map(i -> new OrderResponse.Item(
                        String.valueOf(i.getProduct().getId()),
                        i.getProductName(),
                        imageUrlResolver.firstUrl(i.getProduct()),
                        i.getUnitPrice(),
                        i.getQuantity(),
                        i.getLineTotal()))
                .toList();
        return new OrderResponse(
                String.valueOf(o.getId()),
                o.getReference(),
                o.getStatus().apiValue(),
                o.getPaymentMethod().apiValue(),
                String.valueOf(o.getStore().getId()),
                o.getStore().getStoreName(),
                imageUrlResolver.toPublicUrl(o.getStore().getLogo()),
                o.getCustomerName(),
                o.getCustomerPhone(),
                o.getDeliveryCity(),
                o.getDeliveryAddress(),
                o.getNote(),
                o.getSubtotal(),
                o.getDeliveryFee(),
                o.getTotal(),
                CurrencyCatalog.orDefault(o.getStore().getCurrency()),
                itemCount(o),
                o.getRejectionReason(),
                o.getCreatedAt(),
                o.getUpdatedAt(),
                items);
    }
}
