package com.instancesync.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.instancesync.config.SyncSettings;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * Manages Google OAuth 2.0 PKCE authentication and token persistence inside the Minecraft instance.
 */
public class OAuthManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CREDENTIALS_FILE = "credentials.json";
    private static final String AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String USERINFO_URL = "https://www.googleapis.com/oauth2/v2/userinfo";
    private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";
    private static final String SCOPES = "https://www.googleapis.com/auth/drive.file https://www.googleapis.com/auth/userinfo.email";

    /**
     * Built-in Desktop OAuth 2.0 Client ID used when the user does not specify a custom override.
     */
    public static final String DEFAULT_CLIENT_ID = "217279957575-9un335ntras1dt4g5oh48hlufts8jg4e.apps.googleusercontent.com";
    public static final String DEFAULT_CLIENT_SECRET = "";

    private final Path instanceDir;
    private final HttpClient httpClient;
    private OAuthCredentials credentials;

    public OAuthManager(Path instanceDir) {
        this(instanceDir, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build());
    }

    public OAuthManager(Path instanceDir, HttpClient httpClient) {
        this.instanceDir = instanceDir;
        this.httpClient = httpClient;
        this.credentials = loadCredentials();
    }

    public synchronized boolean isConnected() {
        return credentials.hasRefreshToken() || credentials.isAccessTokenValid(Instant.now().getEpochSecond());
    }

    public synchronized String getConnectedEmail() {
        return credentials.accountEmail != null ? credentials.accountEmail : "";
    }

    public synchronized OAuthCredentials getCredentials() {
        return credentials;
    }

    public boolean hasClientIdConfigured(SyncSettings settings) {
        return !resolveClientId(settings).isEmpty();
    }

    public static String resolveClientId(SyncSettings settings) {
        if (settings != null && settings.customOAuthClientId != null && !settings.customOAuthClientId.isBlank()) {
            return settings.customOAuthClientId.trim();
        }
        return DEFAULT_CLIENT_ID;
    }

    public static String resolveClientSecret(SyncSettings settings) {
        if (settings != null && settings.customOAuthClientSecret != null && !settings.customOAuthClientSecret.isBlank()) {
            return settings.customOAuthClientSecret.trim();
        }
        return DEFAULT_CLIENT_SECRET;
    }

    /**
     * Launches the interactive OAuth 2.0 PKCE flow in the user's browser and saves tokens locally.
     */
    public OAuthCredentials authenticateInteractive(SyncSettings settings) throws AuthException {
        String clientId = resolveClientId(settings);
        String clientSecret = resolveClientSecret(settings);
        if (clientId.isEmpty()) {
            throw new AuthException("Google OAuth Client ID is not configured. Please enter a Desktop App OAuth Client ID in Settings.");
        }

        String state = generateRandomUrlSafe(24);
        String codeVerifier = generateRandomUrlSafe(64);
        String codeChallenge = sha256Base64Url(codeVerifier);

        try (LoopbackServer server = new LoopbackServer(state)) {
            String redirectUri = server.getRedirectUri();
            String authUri = AUTH_URL
                    + "?client_id=" + urlEncode(clientId)
                    + "&redirect_uri=" + urlEncode(redirectUri)
                    + "&response_type=code"
                    + "&scope=" + urlEncode(SCOPES)
                    + "&state=" + urlEncode(state)
                    + "&code_challenge=" + urlEncode(codeChallenge)
                    + "&code_challenge_method=S256"
                    + "&access_type=offline"
                    + "&prompt=consent";

            openBrowser(authUri);
            String code = server.getAuthCodeFuture().get(180, TimeUnit.SECONDS);

            OAuthCredentials newCreds = exchangeCode(clientId, clientSecret, code, codeVerifier, redirectUri);
            newCreds.accountEmail = fetchUserEmail(newCreds.accessToken);
            synchronized (this) {
                this.credentials = newCreds;
                saveCredentials(newCreds);
            }
            return newCreds;
        } catch (AuthException e) {
            throw e;
        } catch (Exception e) {
            throw new AuthException("Google Drive authentication failed: " + e.getMessage(), e);
        }
    }

    /**
     * Returns a valid access token, refreshing it if expired.
     */
    public synchronized String getValidAccessToken(SyncSettings settings) throws AuthException {
        long now = Instant.now().getEpochSecond();
        if (credentials.isAccessTokenValid(now)) {
            return credentials.accessToken;
        }
        if (!credentials.hasRefreshToken()) {
            throw new AuthException("Not connected to Google Drive. Please connect your account in Settings.");
        }

        // The Client ID/Secret typed in Settings win over the ones saved at connect time.
        String settingsClientId = settings != null && settings.customOAuthClientId != null
                ? settings.customOAuthClientId.trim() : "";
        String settingsClientSecret = settings != null && settings.customOAuthClientSecret != null
                ? settings.customOAuthClientSecret.trim() : "";
        String savedClientId = credentials.clientId != null ? credentials.clientId.trim() : "";
        String savedClientSecret = credentials.clientSecret != null ? credentials.clientSecret.trim() : "";
        String clientId = !settingsClientId.isEmpty() ? settingsClientId
                : (!savedClientId.isEmpty() ? savedClientId : resolveClientId(settings));
        String clientSecret = !settingsClientSecret.isEmpty() ? settingsClientSecret
                : (!savedClientSecret.isEmpty() ? savedClientSecret : resolveClientSecret(settings));

        if (clientId == null || clientId.isBlank()) {
            throw new AuthException("Missing OAuth Client ID for token refresh.");
        }
        boolean clientChanged = !savedClientId.isEmpty() && !clientId.equals(savedClientId);

        OAuthCredentials refreshed = refreshAccessToken(clientId, clientSecret, credentials.refreshToken, clientChanged);
        if (refreshed.accountEmail == null || refreshed.accountEmail.isBlank()) {
            refreshed.accountEmail = credentials.accountEmail;
        }
        this.credentials = refreshed;
        saveCredentials(refreshed);
        return refreshed.accessToken;
    }

    public synchronized void disconnect() {
        String tokenToRevoke = credentials.refreshToken != null && !credentials.refreshToken.isBlank()
                ? credentials.refreshToken
                : credentials.accessToken;

        if (tokenToRevoke != null && !tokenToRevoke.isBlank()) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(REVOKE_URL + "?token=" + urlEncode(tokenToRevoke)))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .timeout(Duration.ofSeconds(5))
                        .build();
                httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            } catch (Exception ignored) {
                // Local cleanup still proceeds even if offline
            }
        }
        clearStoredCredentials();
    }

    private OAuthCredentials exchangeCode(String clientId, String clientSecret, String code, String codeVerifier, String redirectUri)
            throws IOException, InterruptedException, AuthException {
        StringBuilder form = new StringBuilder()
                .append("client_id=").append(urlEncode(clientId))
                .append("&code=").append(urlEncode(code))
                .append("&code_verifier=").append(urlEncode(codeVerifier))
                .append("&grant_type=authorization_code")
                .append("&redirect_uri=").append(urlEncode(redirectUri));
        if (!clientSecret.isEmpty()) {
            form.append("&client_secret=").append(urlEncode(clientSecret));
        }

        JsonObject json = postTokenRequest(form.toString());
        String grantedScope = json.has("scope") ? json.get("scope").getAsString() : "";
        boolean hasDriveScope = grantedScope.contains("https://www.googleapis.com/auth/drive.file")
                || grantedScope.contains("https://www.googleapis.com/auth/drive");
        if (!hasDriveScope) {
            throw new AuthException("Google Drive permission was not granted. Please reconnect and check the Google Drive access box on the consent screen.");
        }
        OAuthCredentials creds = new OAuthCredentials();
        creds.clientId = clientId;
        creds.clientSecret = clientSecret;
        creds.accessToken = json.get("access_token").getAsString();
        creds.refreshToken = json.has("refresh_token") ? json.get("refresh_token").getAsString() : "";
        long expiresIn = json.has("expires_in") ? json.get("expires_in").getAsLong() : 3600L;
        creds.expiresAtEpochSeconds = Instant.now().getEpochSecond() + expiresIn;
        return creds;
    }

    private OAuthCredentials refreshAccessToken(String clientId, String clientSecret, String refreshToken, boolean clientChanged) throws AuthException {
        try {
            StringBuilder form = new StringBuilder()
                    .append("client_id=").append(urlEncode(clientId))
                    .append("&refresh_token=").append(urlEncode(refreshToken))
                    .append("&grant_type=refresh_token");
            if (!clientSecret.isEmpty()) {
                form.append("&client_secret=").append(urlEncode(clientSecret));
            }

            JsonObject json = postTokenRequest(form.toString());
            OAuthCredentials creds = new OAuthCredentials();
            creds.clientId = clientId;
            creds.clientSecret = clientSecret;
            creds.accessToken = json.get("access_token").getAsString();
            creds.refreshToken = json.has("refresh_token") ? json.get("refresh_token").getAsString() : refreshToken;
            long expiresIn = json.has("expires_in") ? json.get("expires_in").getAsLong() : 3600L;
            creds.expiresAtEpochSeconds = Instant.now().getEpochSecond() + expiresIn;
            return creds;
        } catch (AuthException e) {
            String msg = e.getMessage() != null ? e.getMessage().toLowerCase() : "";
            boolean tokenDead = msg.contains("invalid_grant") || msg.contains("unauthorized_client")
                    || msg.contains("deleted") || msg.contains("invalid_client");
            if (tokenDead && clientChanged) {
                // The saved token belongs to the old OAuth client. Drop it so the user can sign in again.
                clearStoredCredentials();
                throw new AuthException("Google rejected the saved login for the new OAuth Client. Open the Sync Manager and click Connect to sign in again.");
            }
            throw e;
        } catch (Exception e) {
            throw new AuthException("Failed to refresh Google access token: " + e.getMessage(), e);
        }
    }

    private synchronized void clearStoredCredentials() {
        this.credentials = new OAuthCredentials();
        try {
            Files.deleteIfExists(getCredentialsPath());
        } catch (IOException ignored) {
        }
    }

    private JsonObject postTokenRequest(String formBody) throws IOException, InterruptedException, AuthException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(TOKEN_URL))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(formBody))
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String err = json.has("error_description") ? json.get("error_description").getAsString()
                    : (json.has("error") ? json.get("error").getAsString() : "HTTP " + resp.statusCode());
            throw new AuthException("Token endpoint error: " + err);
        }
        return json;
    }

    private String fetchUserEmail(String accessToken) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(USERINFO_URL))
                    .header("Authorization", "Bearer " + accessToken)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (json.has("email")) {
                    return json.get("email").getAsString();
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private Path getCredentialsPath() {
        return SyncSettings.getModDataDir(instanceDir).resolve(CREDENTIALS_FILE);
    }

    private OAuthCredentials loadCredentials() {
        Path path = getCredentialsPath();
        if (!Files.exists(path)) {
            return new OAuthCredentials();
        }
        try {
            String json = Files.readString(path, StandardCharsets.UTF_8);
            OAuthCredentials loaded = GSON.fromJson(json, OAuthCredentials.class);
            return loaded != null ? loaded : new OAuthCredentials();
        } catch (Exception e) {
            return new OAuthCredentials();
        }
    }

    private void saveCredentials(OAuthCredentials creds) {
        try {
            SyncSettings.atomicWriteString(getCredentialsPath(), GSON.toJson(creds));
        } catch (IOException ignored) {
        }
    }

    private static void openBrowser(String url) throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
            return;
        }
        if (os.contains("mac")) {
            new ProcessBuilder("open", url).start();
            return;
        }
        if (os.contains("nix") || os.contains("nux")) {
            new ProcessBuilder("xdg-open", url).start();
            return;
        }
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI.create(url));
        }
    }

    private static String generateRandomUrlSafe(int byteLength) {
        byte[] bytes = new byte[byteLength];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Base64Url(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
