package com.teamsneakymouse.sneakydiagnostics.watch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/** One CSV file per UTC day with one line a minute, and the switch file; runs on the report writer thread. */
public final class WatchLog {
    static final int KEEP_DAYS = 60;
    private static final Pattern NAME = Pattern.compile("minutes-(\\d{4}-\\d{2}-\\d{2})\\.csv");

    private final Path directory;
    private LocalDate pruned;

    public WatchLog(Path directory) { this.directory = directory; }

    public void append(Minute minute) throws IOException {
        LocalDate day = minute.at().atOffset(ZoneOffset.UTC).toLocalDate();
        Files.createDirectories(directory);
        Path file = directory.resolve("minutes-" + day + ".csv");
        String text = (Files.exists(file) ? "" : Minute.HEADER + "\n") + minute.csv() + "\n";
        Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (!day.equals(pruned)) { prune(day); pruned = day; }
    }

    private void prune(LocalDate today) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                var name = NAME.matcher(file.getFileName().toString());
                if (!name.matches()) continue;
                try { if (LocalDate.parse(name.group(1)).isBefore(today.minusDays(KEEP_DAYS))) Files.deleteIfExists(file); }
                catch (DateTimeParseException ignored) { }
            }
        }
    }

    /** The switch must survive the daily restart, so "off" is a file. */
    public boolean capturesOff() { return Files.exists(directory.resolve("captures-off")); }
    public void capturesOff(boolean off) throws IOException {
        Path file = directory.resolve("captures-off");
        if (!off) { Files.deleteIfExists(file); return; }
        Files.createDirectories(directory);
        if (!Files.exists(file)) Files.createFile(file);
    }
    public long freeBytes() throws IOException { return Files.getFileStore(directory).getUsableSpace(); }
}
