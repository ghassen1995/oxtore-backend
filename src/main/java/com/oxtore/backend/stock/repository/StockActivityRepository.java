package com.oxtore.backend.stock.repository;

import com.oxtore.backend.stock.entity.StockActivity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface StockActivityRepository extends JpaRepository<StockActivity, Long> {
    List<StockActivity>  findByStock_Store_Id(Long boutiqueId);

    List<StockActivity> findByStock_Store_IdOrderBySoldAtDesc(Long boutiqueId);

    /** Turnover of a store from sales it's immediately paid in full for (quantity × unit price), 0 when none.
     *  Excludes dropshipping sales: that cash isn't the reseller's until the source pays out the margin
     *  (see BoutiqueAdapterController's wallet computation, which adds payouts/payments back in). */
    @Query("""
            select coalesce(sum(a.quantitySold * a.unitPrice), 0) from StockActivity a
            where a.stock.store.id = :storeId and a.quantitySold is not null and a.unitPrice is not null
              and a.stock.dropshippingSource is null
            """)
    java.math.BigDecimal sumSalesByStoreId(@Param("storeId") Long storeId);

    /** Sales made by other stores of products created by the source store, newest first. */
    @Query("""
            select a from StockActivity a join fetch a.stock s join fetch s.product p join fetch s.store st
            where p.storeId = :sourceStoreId and st.id <> :sourceStoreId
              and (:resellerStoreId is null or st.id = :resellerStoreId)
              and a.soldAt >= :from and a.soldAt < :to
            order by a.soldAt desc
            """)
    List<StockActivity> findResellerSales(@Param("sourceStoreId") Long sourceStoreId,
                                          @Param("resellerStoreId") Long resellerStoreId,
                                          @Param("from") LocalDateTime from,
                                          @Param("to") LocalDateTime to);

    /** Sales made by the reseller store of products created by other stores, oldest first. */
    @Query("""
            select a from StockActivity a join fetch a.stock s join fetch s.product p join fetch s.store st
            where st.id = :resellerStoreId and p.storeId is not null and p.storeId <> :resellerStoreId
            order by a.soldAt asc, a.id asc
            """)
    List<StockActivity> findSalesOfSourcedProducts(@Param("resellerStoreId") Long resellerStoreId);

    /** Dropshipping sales of the source store's products, through any (or one) reseller's own listing, oldest
     *  first — the source owes the reseller the margin on each of these (see DropshippingSettlementService). */
    @Query("""
            select a from StockActivity a join fetch a.stock s join fetch s.product p
              join fetch s.store st join s.dropshippingSource src
            where src.store.id = :sourceStoreId
              and (:resellerStoreId is null or st.id = :resellerStoreId)
            order by a.soldAt asc, a.id asc
            """)
    List<StockActivity> findDropshippingSalesForSource(@Param("sourceStoreId") Long sourceStoreId,
                                                        @Param("resellerStoreId") Long resellerStoreId);

    /** Dropshipping sales the reseller store made of any source's products, oldest first. */
    @Query("""
            select a from StockActivity a join fetch a.stock s join fetch s.product p
              join fetch s.store st join s.dropshippingSource src
            where st.id = :resellerStoreId
            order by a.soldAt asc, a.id asc
            """)
    List<StockActivity> findDropshippingSalesForReseller(@Param("resellerStoreId") Long resellerStoreId);
}
