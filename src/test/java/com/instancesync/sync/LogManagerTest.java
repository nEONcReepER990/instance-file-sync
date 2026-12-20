package com.instancesync.sync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LogManagerTest {

    @Test
    void createsOneNamedLogPerLaunchAndKeepsOnlyTheLimit(@TempDir Path instanceDir) throws Exception {
        String today = LocalDate.now().toString();

        Path first = LogManager.startLaunchLog(instanceDir, 2);
        assertNotNull(first);
        assertEquals(today + "-1.log", first.getFileName().toString());
        LogManager.append(first, "Uploaded: config/a.json");

        Path second = LogManager.startLaunchLog(instanceDir, 2);
        assertNotNull(second);
        assertEquals(today + "-2.log", second.getFileName().toString());

        Path third = LogManager.startLaunchLog(instanceDir, 2);
        assertNotNull(third);
        assertEquals(today + "-3.log", third.getFileName().toString());

        Path logsDir = LogManager.getLogsDir(instanceDir);
        List<String> names;
        try (var stream = Files.list(logsDir)) {
            names = stream.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertEquals(List.of(today + "-2.log", today + "-3.log"), names);
        assertFalse(Files.exists(first));
    }

    @Test
    void zeroLimitDisablesLogs(@TempDir Path instanceDir) {
        assertNull(LogManager.startLaunchLog(instanceDir, 0));
        assertFalse(Files.exists(LogManager.getLogsDir(instanceDir)));
    }

    @Test
    void clampsLimitToRange() {
        assertEquals(0, LogManager.clampLogFileLimit(-5));
        assertEquals(50, LogManager.clampLogFileLimit(999));
        assertEquals(7, LogManager.clampLogFileLimit(7));
    }
}
