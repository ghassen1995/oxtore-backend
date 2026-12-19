package com.oxtore.backend.product.DTOs;


import com.oxtore.backend.common.security.HasStoreId;
import com.oxtore.backend.product.enums.*;

import java.math.BigDecimal;
import java.util.List;

public record CreateProductRequest(
        ProductCondition condition,
        String productName,
        String description,
        String category,
        String sku,
        UnitOfSale unitOfSale,
        ProductStatus status,
        Long storeId,
        List<ProductImageRequest> images,
        SaleType saleType,
        TransactionMode transactionMode,
        boolean isPublic,
        BigDecimal sellingPrice,
        BigDecimal marketPrice,
        /** Dropshipping only; null otherwise — see Stock.resellerMargin. */
        BigDecimal resellerMargin,
        Integer initialStock,
        CommissionRuleRequest commissionRule,
        List<WholesalePriceTierRequest> wholesalePriceTiers
) implements HasStoreId {
    @Override
    public Long resolveStoreId() {
        return storeId;
    }
}
