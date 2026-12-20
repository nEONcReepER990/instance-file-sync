package com.instancesync.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Ephemeral HTTP server on {@code 127.0.0.1} to receive the Google OAuth 2.0 loopback redirect.
 */
public final class LoopbackServer implements AutoCloseable {
    private final HttpServer server;
    private final int port;
    private final String expectedState;
    private final CompletableFuture<String> authCodeFuture = new CompletableFuture<>();

    public LoopbackServer(String expectedState) throws IOException {
        this.expectedState = expectedState;
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1);
        this.port = server.getAddress().getPort();
        this.server.createContext("/callback", this::handleCallback);
        this.server.start();
    }

    public String getRedirectUri() {
        return "http://127.0.0.1:" + port + "/callback";
    }

    public CompletableFuture<String> getAuthCodeFuture() {
        return authCodeFuture;
    }

    private void handleCallback(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        Map<String, String> params = parseQuery(query);
        String error = params.get("error");
        String state = params.get("state");
        String code = params.get("code");

        if (error != null) {
            respond(exchange, 400, "Authentication failed: " + escapeHtml(error) + ". You may close this tab.");
            authCodeFuture.completeExceptionally(new AuthException("Google OAuth error: " + error));
            return;
        }
        if (state == null || !state.equals(expectedState)) {
            respond(exchange, 400, "Invalid OAuth state parameter. You may close this tab.");
            authCodeFuture.completeExceptionally(new AuthException("OAuth state mismatch."));
            return;
        }
        if (code == null || code.isBlank()) {
            respond(exchange, 400, "Missing authorization code. You may close this tab.");
            authCodeFuture.completeExceptionally(new AuthException("Missing authorization code."));
            return;
        }

        respond(exchange, 200,
                "<html><body style='font-family:sans-serif;text-align:center;padding:48px;'>"
                        + "<h2>Instance File Sync Connected!</h2>"
                        + "<p>Google Drive authentication succeeded. You can close this browser tab and return to Minecraft.</p>"
                        + "</body></html>");
        authCodeFuture.complete(code);
    }

    private static void respond(HttpExchange exchange, int status, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return map;
        }
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
