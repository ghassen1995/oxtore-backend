package com.oxtore.backend.product.enums;

/** "Consignation" (CONSIGNMENT), "Dropshipping" (DIRECT_SALE) or "Tout" (BOTH: offered either way). */
public enum TransactionMode {
    CONSIGNMENT, DIRECT_SALE, BOTH;

    /** Can be ordered by anyone, like a direct sale (BOTH can always be dropshipped). */
    public boolean allowsDirect() { return this == DIRECT_SALE || this == BOTH; }

    /** Can be taken on consignment by the shop's approved resellers. */
    public boolean allowsConsignment() { return this == CONSIGNMENT || this == BOTH; }

    /** "direct" / "consignment" / "both", as the app sends and reads it. */
    public String apiValue() {
        return switch (this) {
            case DIRECT_SALE -> "direct";
            case CONSIGNMENT -> "consignment";
            case BOTH -> "both";
        };
    }

    /** API value of a possibly missing mode; a missing one reads as direct, as before. */
    public static String apiValueOf(TransactionMode mode) {
        return mode == null ? DIRECT_SALE.apiValue() : mode.apiValue();
    }
}
