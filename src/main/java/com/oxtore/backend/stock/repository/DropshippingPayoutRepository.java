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
}
