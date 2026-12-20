package com.instancesync.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Manages the staged-download folder {@code <instance>/.instance-sync} and one log file per launch
 * in {@code <instance>/.instance-sync/logs}, named {@code yyyy-MM-dd-N.log}.
 */
public final class LogManager {
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern LOG_NAME = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})-(\\d+)\\.log");

    public static final int MIN_LOG_FILES = 0;
    public static final int MAX_LOG_FILES = 50;

    private LogManager() {
    }

    public static Path getStagingDir(Path instanceDir) {
        return instanceDir.resolve(PathFilter.STAGING_DIR_NAME);
    }

    public static Path getLogsDir(Path instanceDir) {
        return getStagingDir(instanceDir).resolve("logs");
    }

    public static int clampLogFileLimit(int value) {
        return Math.max(MIN_LOG_FILES, Math.min(MAX_LOG_FILES, value));
    }

    /**
     * Creates the log file for this launch and deletes the oldest logs above the limit.
     *
     * @return the new log file, or {@code null} when logging is disabled ({@code maxLogFiles == 0}).
     */
    public static synchronized Path startLaunchLog(Path instanceDir, int maxLogFiles) {
        int limit = clampLogFileLimit(maxLogFiles);
        if (limit == 0) {
            return null;
        }
        Path logsDir = getLogsDir(instanceDir);
        try {
            Files.createDirectories(logsDir);
            String datePart = LocalDate.now().format(DATE_FMT);
            int nextIndex = 1;
            List<LogFile> existing = listLogFiles(logsDir);
            for (LogFile log : existing) {
                if (log.date().equals(datePart) && log.index() >= nextIndex) {
                    nextIndex = log.index() + 1;
                }
            }
            Path file = logsDir.resolve(datePart + "-" + nextIndex + ".log");
            String header = "Instance File Sync log - " + LocalDateTime.now().format(STAMP_FMT) + System.lineSeparator();
            Files.writeString(file, header, StandardCharsets.UTF_8);
            pruneOldLogs(logsDir, limit);
            return file;
        } catch (IOException e) {
            return null;
        }
    }

    public static synchronized void append(Path logFile, String line) {
        if (logFile == null || line == null) {
            return;
        }
        try {
            String entry = "[" + LocalTime.now().format(TIME_FMT) + "] " + line + System.lineSeparator();
            Files.writeString(logFile, entry, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // Logging must never break sync.
        }
    }

    private record LogFile(Path path, String date, int index) {
    }

    private static List<LogFile> listLogFiles(Path logsDir) throws IOException {
        List<LogFile> result = new ArrayList<>();
        if (!Files.isDirectory(logsDir)) {
            return result;
        }
        try (Stream<Path> stream = Files.list(logsDir)) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                Matcher m = LOG_NAME.matcher(p.getFileName().toString());
                if (m.matches()) {
                    try {
                        result.add(new LogFile(p, m.group(1), Integer.parseInt(m.group(2))));
                    } catch (NumberFormatException ignored) {
                        // Ignore malformed names.
                    }
                }
            }
        }
        result.sort(Comparator.comparing(LogFile::date).thenComparingInt(LogFile::index));
        return result;
    }

    private static void pruneOldLogs(Path logsDir, int limit) throws IOException {
        List<LogFile> logs = listLogFiles(logsDir);
        int excess = logs.size() - limit;
        for (int i = 0; i < excess; i++) {
            Files.deleteIfExists(logs.get(i).path());
        }
    }
}
