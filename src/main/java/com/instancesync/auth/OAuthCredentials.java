package com.instancesync.auth;

/**
 * Instance-local OAuth 2.0 credentials persisted at
 * {@code <instance>/config/instance-file-sync/credentials.json}.
 * Never synced to Google Drive.
 */
public class OAuthCredentials {
    public String accessToken = "";
    public String refreshToken = "";
    public long expiresAtEpochSeconds = 0L;
    public String accountEmail = "";
    public String clientId = "";
    public String clientSecret = "";

    public boolean hasRefreshToken() {
        return refreshToken != null && !refreshToken.isBlank();
    }

    public boolean isAccessTokenValid(long nowEpochSeconds) {
        return accessToken != null && !accessToken.isBlank() && expiresAtEpochSeconds > nowEpochSeconds + 60;
    }
}
