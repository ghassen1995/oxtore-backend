package com.oxtore.backend.stock.repository;

import com.oxtore.backend.stock.entity.DropshippingPayout;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface DropshippingPayoutRepository extends JpaRepository<DropshippingPayout, Long> {

    /** Payouts made by the source store, newest first; resellerStoreId null = all resellers. */
    @Query("""
            select p from DropshippingPayout p join fetch p.sourceStore join fetch p.resellerStore
            where p.sourceStore.id = :sourceStoreId
              and (:resellerStoreId is null or p.resellerStore.id = :resellerStoreId)
            order by p.paidAt desc
            """)
    List<DropshippingPayout> findForSource(@Param("sourceStoreId") Long sourceStoreId,
                                           @Param("resellerStoreId") Long resellerStoreId);

    /** Payouts received by the reseller store, from any source, newest first. */
    @Query("""
            select p from DropshippingPayout p join fetch p.sourceStore join fetch p.resellerStore
            where p.resellerStore.id = :resellerStoreId
            order by p.paidAt desc
            """)
    List<DropshippingPayout> findForReseller(@Param("resellerStoreId") Long resellerStoreId);

    Optional<DropshippingPayout> findByIdAndSourceStore_Id(Long id, Long sourceStoreId);

    /** Margin actually paid out to this reseller, 0 when none — it's their wallet going up. */
    @Query("select coalesce(sum(p.amount), 0) from DropshippingPayout p where p.resellerStore.id = :resellerStoreId")
    java.math.BigDecimal sumAmountByResellerStoreId(@Param("resellerStoreId") Long resellerStoreId);

    /** Margin this source has paid out, 0 when none — it's their wallet going down. */
    @Query("select coalesce(sum(p.amount), 0) from DropshippingPayout p where p.sourceStore.id = :sourceStoreId")
    java.math.BigDecimal sumAmountBySourceStoreId(@Param("sourceStoreId") Long sourceStoreId);
}
