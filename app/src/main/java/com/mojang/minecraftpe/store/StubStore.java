package com.mojang.minecraftpe.store;

import android.util.Log;

public class StubStore implements Store {
    private static final String TAG = "StubStore";
    private final StoreListener listener;

    StubStore(StoreListener listener) {
        this.listener = listener;
        listener.onStoreInitialized(true);
    }

    @Override public void destructor() {}

    @Override public String getStoreId() { return "android.googleplay"; }

    @Override public void purchase(String product, boolean paramBool, String paramString2) {
        Log.i(TAG, "purchase: " + product);
        listener.onPurchaseFailed(product);
    }

    @Override public void queryProducts(String[] products) {
        Log.i(TAG, "queryProducts: " + products.length);
        Product[] ret = new Product[products.length];
        for (int i = 0; i < products.length; i++) {
            ret[i] = new Product();
            ret[i].mId = products[i];
            ret[i].mPrice = "PRICELESS";
            ret[i].mUnformattedPrice = "PRICELESS";
            ret[i].mCurrencyCode = "YEN";
        }
        listener.onQueryProductsSuccess(ret);
    }

    @Override public void queryPurchases() {
        Log.i(TAG, "queryPurchases");
        listener.onQueryPurchasesSuccess(new Purchase[]{});
    }

    @Override public void acknowledgePurchase(String paramString, String paramString2) {
        Log.i(TAG, "acknowledgePurchase: " + paramString);
    }

    @Override public String getProductSkuPrefix() { return ""; }
    @Override public String getRealmsSkuPrefix() { return ""; }
    @Override public boolean hasVerifiedLicense() { return true; }
    @Override public ExtraLicenseResponseData getExtraLicenseData() { return new ExtraLicenseResponseData(); }
    @Override public boolean receivedLicenseResponse() { return true; }
}
