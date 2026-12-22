package com.oxtore.backend.stock.entity;

import com.oxtore.backend.product.entity.CommissionRule;
import com.oxtore.backend.product.entity.Product;
import com.oxtore.backend.product.entity.WholesalePriceTier;
import com.oxtore.backend.product.enums.SaleType;
import com.oxtore.backend.product.enums.TransactionMode;
import com.oxtore.backend.store.entity.Store;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "stock")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Stock {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne @JoinColumn(name = "product_id")
    Product product;

    @ManyToOne @JoinColumn(name = "store_id")
    Store store;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @OneToMany(mappedBy = "stock", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @OrderBy("minQuantity ASC")
    @Builder.Default
    private List<WholesalePriceTier> wholesalePriceTiers = new ArrayList<>();

    @Column(name = "source_supply_request_id")
    private Long sourceSupplyRequestId;

    @OneToOne(mappedBy = "stock", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    private CommissionRule commissionRule;

    @Column(name = "market_price", precision = 15, scale = 3)
    private BigDecimal marketPrice;

    /**
     * Dropshipping only: the reseller's profit margin the product owner sets, in place of a wholesale
     * price. A single value, not yet tied to quantity tiers — exact rules (percentage vs. flat amount,
     * whether it needs tiers) are still being confirmed with the client.
     */
    @Column(name = "reseller_margin", precision = 15, scale = 3)
    private BigDecimal resellerMargin;

    @Column(name = "retail_price", precision = 15, scale = 3)
    private BigDecimal retailPrice;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Enumerated(EnumType.STRING)
    SaleType saleType;

    @Enumerated(EnumType.STRING)
    TransactionMode transactionMode;

    /**
     * Visibility of this listing, by the sale-type/selling-method matrix (addendum 2026-12-19): direct-sale
     * private is staff only, consignment private is staff + approved resellers, dropshipping is always
     * private regardless of this flag. Defaults true so stock created before this column existed stays
     * visible exactly as it always was. Named {@code publicListing} (not {@code isPublic}) so Lombok's
     * getter is unambiguous: {@code isPublicListing()}.
     */
    @Column(name = "is_public", nullable = false, columnDefinition = "boolean not null default true")
    @Builder.Default
    private boolean publicListing = true;

    /**
     * Set only on a reseller's own copy of a dropshipping product ("add to my boutique" — not built through
     * {@code SupplyRequest}/{@code confirmArrival}, which physically moves quantity). No stock is transferred:
     * this stock's own {@code quantity} column is unused (left 0) and {@link #getAvailableQuantity()} reads
     * the source's instead, so every reseller carrying the same source product shares one live number.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dropshipping_source_stock_id")
    private Stock dropshippingSource;

    /** This stock's own quantity, except a dropshipping-linked copy, which always reflects its source's. */
    @Transient
    public Integer getAvailableQuantity() {
        return dropshippingSource != null ? dropshippingSource.getQuantity() : quantity;
    }

    @PrePersist
    private void prePersist() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    private void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
