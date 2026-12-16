package org.xd.activity;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Small, credential-free ledger. Reserve before replying with a key or making an upstream request. */
final class CheckinMapBudget {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final long MINUTE = 60_000;
    private static final int MAX_BYTES = 16 * 1024;
    private static final String VERSION = "activity-map-usage-v1";
    // Prevent overlapping FileLock acquisitions in one JVM; the file lock coordinates processes.
    private static final Object JVM_LOCK = new Object();

    enum Kind {
        CONFIG(4, 30), SEARCH(6, 60), CONVERT(120, 240);
        final int perMinute, perDay;
        Kind(int perMinute, int perDay) { this.perMinute = perMinute; this.perDay = perDay; }
    }
    record Decision(int status, long retryAfter) {}
    private record Entry(long time, Kind kind) {}

    private final Path directory;
    private final Path lock;
    private final Path ledger;
    private final Clock clock;

    CheckinMapBudget(Path directory, Clock clock) {
        this.directory = directory;
        this.lock = directory.resolve("budget.lock");
        this.ledger = directory.resolve("budget.log");
        this.clock = clock;
    }

    boolean available() {
        try {
            return Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) && Files.isWritable(directory)
                    && usableFile(lock) && usableFile(ledger);
        } catch (SecurityException denied) {
            return false;
        }
    }

    private static boolean usableFile(Path file) {
        return Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                || (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.isReadable(file) && Files.isWritable(file));
    }

    Decision take(Kind kind) {
        synchronized (JVM_LOCK) {
            if (!available()) return new Decision(503, 0);
            try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS); var ignored = channel.lock()) {
                var instant = clock.instant();
                long now = instant.toEpochMilli();
                var date = instant.atZone(BEIJING).toLocalDate();
                long start = date.atStartOfDay(BEIJING).toInstant().toEpochMilli();
                long tomorrow = date.plusDays(1).atStartOfDay(BEIJING).toInstant().toEpochMilli();
                var entries = read();
                // A backwards clock cannot reset the day or refresh a full minute window.
                if (!entries.isEmpty() && entries.get(entries.size() - 1).time() > now)
                    return limited(entries.get(entries.size() - 1).time() - now);
                int today = 0;
                var recent = new ArrayList<Long>();
                var keep = new ArrayList<Entry>();
                for (var entry : entries) {
                    if (entry.time() >= Math.min(start, now - MINUTE)) keep.add(entry);
                    if (entry.kind() != kind) continue;
                    if (entry.time() >= start) today++;
                    if (entry.time() > now - MINUTE) recent.add(entry.time());
                }
                long wait = today >= kind.perDay ? tomorrow - now : 0;
                if (recent.size() >= kind.perMinute)
                    wait = Math.max(wait, recent.get(recent.size() - kind.perMinute) + MINUTE - now);
                if (wait > 0) return limited(wait);
                keep.add(new Entry(now, kind));
                persist(keep);
                return new Decision(200, 0);
            } catch (IOException | RuntimeException ignored) {
                // Do not announce local paths, raw exceptions, or reset potentially exhausted usage.
                return new Decision(503, 0);
            }
        }
    }

    private static Decision limited(long millis) {
        return new Decision(429, Math.max(1, 1 + (millis - 1) / 1000));
    }

    private List<Entry> read() throws IOException {
        if (Files.notExists(ledger, LinkOption.NOFOLLOW_LINKS)) return List.of();
        if (Files.size(ledger) > MAX_BYTES) throw new IOException("Usage ledger too large");
        var lines = Files.readAllLines(ledger, StandardCharsets.US_ASCII);
        if (lines.isEmpty() || !VERSION.equals(lines.get(0))) throw new IOException("Invalid usage ledger");
        var entries = new ArrayList<Entry>();
        long previous = Long.MIN_VALUE;
        for (int i = 1; i < lines.size(); i++) {
            String[] fields = lines.get(i).split(" ", -1);
            if (fields.length != 2) throw new IOException("Invalid usage entry");
            long time = Long.parseLong(fields[0]);
            if (time < previous) throw new IOException("Unordered usage entry");
            entries.add(new Entry(time, Kind.valueOf(fields[1])));
            previous = time;
        }
        return entries;
    }

    private void persist(List<Entry> entries) throws IOException {
        var output = new StringBuilder(VERSION).append('\n');
        for (var entry : entries) output.append(entry.time()).append(' ').append(entry.kind()).append('\n');
        if (output.length() > MAX_BYTES) throw new IOException("Usage ledger too large");
        Path next = Files.createTempFile(directory, "budget-", ".new");
        try {
            var data = ByteBuffer.wrap(output.toString().getBytes(StandardCharsets.US_ASCII));
            try (var channel = FileChannel.open(next, StandardOpenOption.WRITE)) {
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(next, ledger, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
                // Keep reservations across a container restart and a host crash.
                try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
            }
        } finally {
            Files.deleteIfExists(next);
        }
    }
}
