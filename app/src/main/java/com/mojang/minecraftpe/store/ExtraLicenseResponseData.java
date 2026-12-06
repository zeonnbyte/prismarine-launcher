package com.mojang.minecraftpe.store;

public class ExtraLicenseResponseData {
    private final long retryAttempts;
    private final long retryUntilTime;
    private final long validationTime;

    public ExtraLicenseResponseData() { this(0L, 0L, 0L); }

    public ExtraLicenseResponseData(long validationTime, long retryUntilTime, long retryAttempts) {
        this.validationTime = validationTime;
        this.retryUntilTime = retryUntilTime;
        this.retryAttempts = retryAttempts;
    }

    public long getRetryAttempts() { return retryAttempts; }
    public long getRetryUntilTime() { return retryUntilTime; }
    public long getValidationTime() { return validationTime; }
}
