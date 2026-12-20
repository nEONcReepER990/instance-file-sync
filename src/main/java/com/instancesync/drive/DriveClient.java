package com.instancesync.drive;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.instancesync.drive.DriveModels.DriveFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Lightweight Google Drive REST API v3 client using {@link HttpClient} and {@link Gson}.
 */
public class DriveClient {
    private static final String DRIVE_API = "https://www.googleapis.com/drive/v3";
    private static final String UPLOAD_API = "https://www.googleapis.com/upload/drive/v3";
    private static final String FILE_FIELDS = "id,name,mimeType,parents,modifiedTime,size,md5Checksum,trashed";
    private static final long MULTIPART_THRESHOLD_BYTES = 5L * 1024L * 1024L;
    private static final Gson GSON = new Gson();

    private final HttpClient httpClient;
    private final Duration requestTimeout;

    public DriveClient() {
        this(Duration.ofSeconds(15));
    }

    public DriveClient(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public List<DriveFile> listFolders(String accessToken, String parentId) throws DriveException {
        String parent = (parentId == null || parentId.isBlank()) ? "root" : parentId;
        String query = String.format("'%s' in parents and mimeType = '%s' and trashed = false",
                escapeQuery(parent), DriveModels.FOLDER_MIME_TYPE);
        return queryFiles(accessToken, query, "name");
    }

    public List<DriveFile> listChildren(String accessToken, String parentId) throws DriveException {
        String query = String.format("'%s' in parents and trashed = false", escapeQuery(parentId));
        return queryFiles(accessToken, query, "name");
    }

    public DriveFile getFileMetadata(String accessToken, String fileId) throws DriveException {
        String url = DRIVE_API + "/files/" + urlEncode(fileId) + "?fields=" + urlEncode(FILE_FIELDS);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(requestTimeout)
                .GET()
                .build();
        String body = sendStringWithRetry(req);
        return parseDriveFile(JsonParser.parseString(body).getAsJsonObject());
    }

    public DriveFile findFileByName(String accessToken, String name, String parentId) throws DriveException {
        String query = String.format("name = '%s' and '%s' in parents and trashed = false",
                escapeQuery(name), escapeQuery(parentId));
        List<DriveFile> results = queryFiles(accessToken, query, null);
        return results.isEmpty() ? null : results.get(0);
    }

    public DriveFile findOrCreateFolder(String accessToken, String name, String parentId) throws DriveException {
        String parent = (parentId == null || parentId.isBlank()) ? "root" : parentId;
        String query = String.format("name = '%s' and '%s' in parents and mimeType = '%s' and trashed = false",
                escapeQuery(name), escapeQuery(parent), DriveModels.FOLDER_MIME_TYPE);
        List<DriveFile> existing = queryFiles(accessToken, query, null);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        return createFolder(accessToken, name, parent);
    }

    public DriveFile createFolder(String accessToken, String name, String parentId) throws DriveException {
        String parent = (parentId == null || parentId.isBlank()) ? "root" : parentId;
        JsonObject meta = new JsonObject();
        meta.addProperty("name", name);
        meta.addProperty("mimeType", DriveModels.FOLDER_MIME_TYPE);
        JsonArray parents = new JsonArray();
        parents.add(parent);
        meta.add("parents", parents);

        HttpRequest req = HttpRequest.newBuilder(URI.create(DRIVE_API + "/files?fields=" + urlEncode(FILE_FIELDS)))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(meta), StandardCharsets.UTF_8))
                .build();
        String body = sendStringWithRetry(req);
        return parseDriveFile(JsonParser.parseString(body).getAsJsonObject());
    }

    public DriveFile resolveFolderPath(String accessToken, String slashSeparatedPath) throws DriveException {
        String currentParent = "root";
        DriveFile current = null;
        for (String segment : slashSeparatedPath.split("/")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            current = findOrCreateFolder(accessToken, trimmed, currentParent);
            currentParent = current.id();
        }
        if (current == null) {
            return getFileMetadata(accessToken, "root");
        }
        return current;
    }

    public String downloadText(String accessToken, String fileId) throws DriveException {
        String url = DRIVE_API + "/files/" + urlEncode(fileId) + "?alt=media";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(requestTimeout)
                .GET()
                .build();
        return sendStringWithRetry(req);
    }

    public void downloadFile(String accessToken, String fileId, Path destinationTmp) throws DriveException {
        try {
            Files.createDirectories(destinationTmp.getParent());
        } catch (IOException e) {
            throw new DriveException("Failed to create parent directories for " + destinationTmp, e);
        }
        String url = DRIVE_API + "/files/" + urlEncode(fileId) + "?alt=media";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + accessToken)
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        try {
            HttpResponse<Path> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofFile(destinationTmp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new DriveException("Failed to download file " + fileId + " (HTTP " + resp.statusCode() + ")", resp.statusCode());
            }
        } catch (DriveException e) {
            throw e;
        } catch (Exception e) {
            throw new DriveException("Download failed for file " + fileId + ": " + e.getMessage(), e);
        }
    }

    public DriveFile uploadText(String accessToken, String name, String parentId, String existingFileId, String text)
            throws DriveException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return uploadMultipartBytes(accessToken, name, parentId, existingFileId, "application/json", bytes, Instant.now());
    }

    public DriveFile uploadFile(String accessToken, String name, String parentId, String existingFileId,
                                Path sourceFile, Instant modifiedTime) throws DriveException {
        long size;
        try {
            size = Files.size(sourceFile);
        } catch (IOException e) {
            throw new DriveException("Cannot read file size: " + sourceFile, e);
        }
        if (size <= MULTIPART_THRESHOLD_BYTES) {
            try {
                byte[] bytes = Files.readAllBytes(sourceFile);
                return uploadMultipartBytes(accessToken, name, parentId, existingFileId,
                        "application/octet-stream", bytes, modifiedTime);
            } catch (IOException e) {
                throw new DriveException("Failed to read file for upload: " + sourceFile, e);
            }
        }
        return uploadResumable(accessToken, name, parentId, existingFileId, sourceFile, size, modifiedTime);
    }

    public DriveFile copyFile(String accessToken, String fileId, String newName, String parentId) throws DriveException {
        JsonObject meta = new JsonObject();
        meta.addProperty("name", newName);
        if (parentId != null && !parentId.isBlank()) {
            JsonArray parents = new JsonArray();
            parents.add(parentId);
            meta.add("parents", parents);
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(DRIVE_API + "/files/" + urlEncode(fileId) + "/copy?fields=" + urlEncode(FILE_FIELDS)))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(meta), StandardCharsets.UTF_8))
                .build();
        String body = sendStringWithRetry(req);
        return parseDriveFile(JsonParser.parseString(body).getAsJsonObject());
    }

    public void trashFile(String accessToken, String fileId) throws DriveException {
        JsonObject body = new JsonObject();
        body.addProperty("trashed", true);
        HttpRequest req = HttpRequest.newBuilder(URI.create(DRIVE_API + "/files/" + urlEncode(fileId)))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json; charset=UTF-8")
                .timeout(requestTimeout)
                .method("PATCH", HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8))
                .build();
        sendStringWithRetry(req);
    }

    private DriveFile uploadMultipartBytes(String accessToken, String name, String parentId, String existingFileId,
                                           String contentType, byte[] data, Instant modifiedTime) throws DriveException {
        String boundary = "instancesync_" + UUID.randomUUID();
        JsonObject meta = buildMetadata(name, parentId, existingFileId, modifiedTime);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write("Content-Type: application/json; charset=UTF-8\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.write(GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
            out.write(("\r\n--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(data);
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DriveException("Failed to build multipart payload", e);
        }

        boolean isUpdate = existingFileId != null && !existingFileId.isBlank();
        String url = isUpdate
                ? UPLOAD_API + "/files/" + urlEncode(existingFileId) + "?uploadType=multipart&fields=" + urlEncode(FILE_FIELDS)
                : UPLOAD_API + "/files?uploadType=multipart&fields=" + urlEncode(FILE_FIELDS);
        String method = isUpdate ? "PATCH" : "POST";

        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "multipart/related; boundary=" + boundary)
                .timeout(Duration.ofMinutes(2))
                .method(method, HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
        String body = sendStringWithRetry(req);
        return parseDriveFile(JsonParser.parseString(body).getAsJsonObject());
    }

    private DriveFile uploadResumable(String accessToken, String name, String parentId, String existingFileId,
                                      Path sourceFile, long size, Instant modifiedTime) throws DriveException {
        JsonObject meta = buildMetadata(name, parentId, existingFileId, modifiedTime);
        boolean isUpdate = existingFileId != null && !existingFileId.isBlank();
        String initUrl = isUpdate
                ? UPLOAD_API + "/files/" + urlEncode(existingFileId) + "?uploadType=resumable&fields=" + urlEncode(FILE_FIELDS)
                : UPLOAD_API + "/files?uploadType=resumable&fields=" + urlEncode(FILE_FIELDS);
        String initMethod = isUpdate ? "PATCH" : "POST";

        HttpRequest initReq = HttpRequest.newBuilder(URI.create(initUrl))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", String.valueOf(size))
                .timeout(requestTimeout)
                .method(initMethod, HttpRequest.BodyPublishers.ofString(GSON.toJson(meta), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> initResp = httpClient.send(initReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (initResp.statusCode() < 200 || initResp.statusCode() >= 300) {
                throw new DriveException("Failed to initiate resumable upload: HTTP " + initResp.statusCode(), initResp.statusCode());
            }
            String uploadUri = initResp.headers().firstValue("Location")
                    .orElseThrow(() -> new DriveException("Missing Location header for resumable upload"));

            HttpRequest putReq = HttpRequest.newBuilder(URI.create(uploadUri))
                    .header("Content-Type", "application/octet-stream")
                    .timeout(Duration.ofMinutes(10))
                    .PUT(HttpRequest.BodyPublishers.ofFile(sourceFile))
                    .build();
            String body = sendStringWithRetry(putReq);
            return parseDriveFile(JsonParser.parseString(body).getAsJsonObject());
        } catch (DriveException e) {
            throw e;
        } catch (Exception e) {
            throw new DriveException("Resumable upload failed for " + name + ": " + e.getMessage(), e);
        }
    }

    private static JsonObject buildMetadata(String name, String parentId, String existingFileId, Instant modifiedTime) {
        JsonObject meta = new JsonObject();
        meta.addProperty("name", name);
        if (modifiedTime != null) {
            meta.addProperty("modifiedTime", modifiedTime.toString());
        }
        if ((existingFileId == null || existingFileId.isBlank()) && parentId != null && !parentId.isBlank()) {
            JsonArray parents = new JsonArray();
            parents.add(parentId);
            meta.add("parents", parents);
        }
        return meta;
    }

    private List<DriveFile> queryFiles(String accessToken, String query, String orderBy) throws DriveException {
        List<DriveFile> all = new ArrayList<>();
        String pageToken = null;
        do {
            StringBuilder url = new StringBuilder(DRIVE_API)
                    .append("/files?q=").append(urlEncode(query))
                    .append("&fields=").append(urlEncode("nextPageToken,files(" + FILE_FIELDS + ")"))
                    .append("&pageSize=1000");
            if (orderBy != null && !orderBy.isBlank()) {
                url.append("&orderBy=").append(urlEncode(orderBy));
            }
            if (pageToken != null) {
                url.append("&pageToken=").append(urlEncode(pageToken));
            }

            HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                    .header("Authorization", "Bearer " + accessToken)
                    .timeout(requestTimeout)
                    .GET()
                    .build();
            String body = sendStringWithRetry(req);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            JsonArray files = json.getAsJsonArray("files");
            if (files != null) {
                for (JsonElement el : files) {
                    all.add(parseDriveFile(el.getAsJsonObject()));
                }
            }
            pageToken = json.has("nextPageToken") ? json.get("nextPageToken").getAsString() : null;
        } while (pageToken != null && !pageToken.isBlank());
        return all;
    }

    private String sendStringWithRetry(HttpRequest req) throws DriveException {
        int maxAttempts = 3;
        long backoffMs = 500L;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return resp.body();
                }
                if ((code == 429 || code == 500 || code == 502 || code == 503 || code == 504) && attempt < maxAttempts) {
                    Thread.sleep(backoffMs);
                    backoffMs *= 2;
                    continue;
                }
                throw new DriveException("Google Drive API error (HTTP " + code + "): " + extractErrorMessage(resp.body()), code);
            } catch (DriveException e) {
                throw e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DriveException("Drive request interrupted", e);
            } catch (IOException e) {
                if (attempt < maxAttempts) {
                    try {
                        Thread.sleep(backoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new DriveException("Drive request interrupted", ie);
                    }
                    backoffMs *= 2;
                    continue;
                }
                throw new DriveException("Network error communicating with Google Drive: " + e.getMessage(), e);
            }
        }
        throw new DriveException("Exhausted retries for Google Drive request");
    }

    private static String extractErrorMessage(String body) {
        try {
            JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
            if (obj.has("error") && obj.get("error").isJsonObject()) {
                JsonObject err = obj.getAsJsonObject("error");
                if (err.has("message")) {
                    return err.get("message").getAsString();
                }
            }
        } catch (Exception ignored) {
        }
        return body != null && body.length() > 200 ? body.substring(0, 200) : (body != null ? body : "");
    }

    private static DriveFile parseDriveFile(JsonObject obj) {
        String id = obj.has("id") ? obj.get("id").getAsString() : "";
        String name = obj.has("name") ? obj.get("name").getAsString() : "";
        String mimeType = obj.has("mimeType") ? obj.get("mimeType").getAsString() : "";
        List<String> parents = new ArrayList<>();
        if (obj.has("parents") && obj.get("parents").isJsonArray()) {
            for (JsonElement p : obj.getAsJsonArray("parents")) {
                parents.add(p.getAsString());
            }
        }
        Instant modifiedTime = obj.has("modifiedTime")
                ? Instant.parse(obj.get("modifiedTime").getAsString())
                : Instant.EPOCH;
        long size = obj.has("size") ? Long.parseLong(obj.get("size").getAsString()) : 0L;
        String md5 = obj.has("md5Checksum") ? obj.get("md5Checksum").getAsString() : "";
        boolean trashed = obj.has("trashed") && obj.get("trashed").getAsBoolean();
        return new DriveFile(id, name, mimeType, parents, modifiedTime, size, md5, trashed);
    }

    private static String escapeQuery(String input) {
        return input.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
