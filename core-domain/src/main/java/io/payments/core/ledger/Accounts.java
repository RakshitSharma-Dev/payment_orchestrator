package io.payments.core.ledger;

public final class Accounts {

    /** Money owed to us by the PSP. */
    public static final String PSP_SETTLEMENT = "psp_settlement";

    /** Money owed by us to the merchant. */
    public static final String MERCHANT_PAYABLE = "merchant_payable";

    private Accounts() {
    }
}
