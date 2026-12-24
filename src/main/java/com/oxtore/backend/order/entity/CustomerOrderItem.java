package com.oxtore.backend.order.entity;

import com.oxtore.backend.product.entity.Product;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/** One product line of a {@link CustomerOrder}. Name and price are snapshots, so later product edits don't change it. */
@Entity
@Table(name = "customer_order_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CustomerOrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private CustomerOrder order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    @Column(name = "product_name", nullable = false)
    private String productName;

    @Column(name = "unit_price", nullable = false, precision = 15, scale = 3)
    private BigDecimal unitPrice;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @Column(name = "line_total", nullable = false, precision = 15, scale = 3)
    private BigDecimal lineTotal;

    /**
     * The exact stock row resolved at order placement (the reseller's dropshipping-linked copy, when this was
     * bought from a reseller's storefront, not the source's own row) — needed at confirmation so the sale is
     * recorded against the same row, not re-derived by product+store (which would land on the source's own
     * stock for a dropshipped item and silently skip the dropshipping settlement). Null for orders placed
     * before this column existed; confirmation falls back to the old lookup for those.
     */
    @Column(name = "stock_id")
    private Long stockId;
}
