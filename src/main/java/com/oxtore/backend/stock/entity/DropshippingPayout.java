package com.oxtore.backend.stock.entity;

import com.oxtore.backend.store.entity.Store;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Cash a source store handed over to a reseller for the margin earned on the source's dropshipping sales made
 * through the reseller's own boutique — the mirror image of {@link ResellerPayment} (which goes the other way,
 * reseller to source, for consignment/wholesale). Deliberately a separate entity: the two ledgers track
 * opposite debtors and different amounts (full sale price vs. margin only), so retrofitting one into the other
 * would complicate both for no benefit.
 */
@Entity
@Table(name = "dropshipping_payouts", indexes = {
        @Index(name = "idx_dropshipping_payouts_source_reseller", columnList = "source_store_id, reseller_store_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DropshippingPayout {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    @JoinColumn(name = "source_store_id", nullable = false)
    private Store sourceStore;

    @ManyToOne(optional = false)
    @JoinColumn(name = "reseller_store_id", nullable = false)
    private Store resellerStore;

    @Column(name = "amount", nullable = false, precision = 15, scale = 3)
    private BigDecimal amount;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "recorded_by")
    private Long recordedBy;

    @Column(name = "paid_at", nullable = false, updatable = false)
    private LocalDateTime paidAt;

    @PrePersist
    private void prePersist() {
        this.paidAt = LocalDateTime.now();
    }
}
