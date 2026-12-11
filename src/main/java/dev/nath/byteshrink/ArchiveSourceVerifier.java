package dev.nath.byteshrink;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipFile;

/** Verifies ZIP integrity, then compares its entries with a fresh source plan without writing files. */
public final class ArchiveSourceVerifier {
    private static final int BUFFER_SIZE = 64 * 1024;

    public enum Status { MATCH, MISSING_FROM_ZIP, EXTRA_IN_ZIP, TYPE_MISMATCH, CONTENT_MISMATCH }

    /** A null source or archived entry means that side is absent. Sizes describe content bytes. */
    public record Entry(String name, Status status, ArchiveService.PlannedEntry source, ArchiveInspector.Entry archived) {
        public String displayName() { return ArchiveText.escape(name); }
        public Long sourceBytes() { return source == null ? null : source.size(); }
        public Long zipBytes() { return archived == null ? null : archived.size(); }
        public String sourceType() { return source == null ? "-" : source.directory() ? "DIR" : "FILE"; }
        public String zipType() { return archived == null ? "-" : archived.directory() ? "DIR" : "FILE"; }
    }

    public record Result(Path archive, long archiveBytes, List<Entry> entries) {
        public Result { entries = List.copyOf(entries); }
        public long matchedEntries() { return entries.stream().filter(entry -> entry.status() == Status.MATCH).count(); }
        public long differences() { return entries.size() - matchedEntries(); }
        public boolean matches() { return differences() == 0; }
    }

    @FunctionalInterface
    public interface ProgressListener {
        /** A display-safe status message; no fixed percentage is promised across the two read passes. */
        void onProgress(String detail);
    }

    /**
     * Uses compression's naming, overlap, link, and destination-exclusion rules.
     * Null progress and cancellation callbacks are supported; interruption always cancels.
     * A result is returned only after full CRC verification and final source/archive metadata checks.
     */
    public Result verify(List<Path> inputs, Path archive, ProgressListener progress, BooleanSupplier cancelled) throws IOException {
        if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("Add at least one original file or folder.");
        if (archive == null) throw new IllegalArgumentException("Choose a ZIP archive to verify.");
        checkCancelled(cancelled);
        Path destination = archive.toAbsolutePath().normalize();
        BasicFileAttributes archiveBefore = Files.readAttributes(destination, BasicFileAttributes.class);
        if (!archiveBefore.isRegularFile()) throw new IOException("Choose a regular ZIP archive.");
        ArchiveInspector.Result inspected = new ArchiveInspector().inspect(destination,
                (done, total, detail) -> notifyProgress(progress, "Verifying ZIP: " + detail), cancelled);
        checkCancelled(cancelled);
        notifyProgress(progress, "Planning original files…");
        ArchiveService.Preview plan = new ArchiveService().preview(inputs, destination, 9, null, cancelled);

        Map<ArchiveService.PlannedEntry, BasicFileAttributes> snapshots = new LinkedHashMap<>();
        for (ArchiveService.PlannedEntry entry : plan.entries()) {
            checkCancelled(cancelled);
            BasicFileAttributes attributes = Files.readAttributes(entry.source(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (entry.directory() ? !attributes.isDirectory() : !attributes.isRegularFile() || attributes.size() != entry.size()) {
                throw sourceChanged(entry);
            }
            snapshots.put(entry, attributes);
        }
        Map<String, ArchiveInspector.Entry> remaining = new LinkedHashMap<>();
        for (ArchiveInspector.Entry entry : inspected.entries()) {
            checkCancelled(cancelled);
            if (remaining.put(pathKey(entry.name(), entry.directory()), entry) != null) {
                throw new IOException("ZIP has conflicting file/folder paths: " + entry.displayName());
            }
        }
        List<Entry> results = new ArrayList<>();
        try (ZipFile zip = new ZipFile(destination.toFile())) {
            for (ArchiveService.PlannedEntry source : plan.entries()) {
                checkCancelled(cancelled);
                notifyProgress(progress, "Comparing " + source.displayName());
                checkCancelled(cancelled);
                checkSource(source, snapshots.get(source));
                ArchiveInspector.Entry stored = remaining.remove(pathKey(source.entryName(), source.directory()));
                Status status;
                if (stored == null) status = Status.MISSING_FROM_ZIP;
                else if (source.directory() != stored.directory()) status = Status.TYPE_MISMATCH;
                else if (source.directory()) status = stored.size() == 0 ? Status.MATCH : Status.CONTENT_MISMATCH;
                else {
                    var zipEntry = zip.getEntry(stored.name());
                    if (zipEntry == null) throw new IOException("The ZIP archive changed during source verification. Please retry.");
                    status = source.size() == stored.size() && sameContents(source.source(), zip, zipEntry, cancelled)
                            ? Status.MATCH : Status.CONTENT_MISMATCH;
                }
                checkSource(source, snapshots.get(source));
                results.add(new Entry(source.entryName(), status, source, stored));
            }
        }
        for (ArchiveInspector.Entry extra : remaining.values()) {
            checkCancelled(cancelled);
            results.add(new Entry(extra.name(), Status.EXTRA_IN_ZIP, null, extra));
        }
        notifyProgress(progress, "Source comparison complete.");
        for (var snapshot : snapshots.entrySet()) {
            checkCancelled(cancelled);
            checkSource(snapshot.getKey(), snapshot.getValue());
        }
        checkCancelled(cancelled);
        BasicFileAttributes archiveAfter = Files.readAttributes(destination, BasicFileAttributes.class);
        if (!archiveAfter.isRegularFile() || archiveBefore.size() != archiveAfter.size()
                || !archiveBefore.lastModifiedTime().equals(archiveAfter.lastModifiedTime())
                || !Objects.equals(archiveBefore.fileKey(), archiveAfter.fileKey())) {
            throw new IOException("The ZIP archive changed during source verification. Please retry.");
        }
        checkCancelled(cancelled);
        return new Result(destination, archiveBefore.size(), results);
    }

    private static boolean sameContents(Path source, ZipFile zip, java.util.zip.ZipEntry entry,
                                        BooleanSupplier cancelled) throws IOException {
        byte[] original = new byte[BUFFER_SIZE];
        byte[] archived = new byte[BUFFER_SIZE];
        try (var left = new BufferedInputStream(Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS));
             var right = new BufferedInputStream(zip.getInputStream(entry))) {
            while (true) {
                checkCancelled(cancelled);
                int leftCount = left.readNBytes(original, 0, original.length);
                int rightCount = right.readNBytes(archived, 0, archived.length);
                checkCancelled(cancelled);
                if (leftCount != rightCount || Arrays.mismatch(original, 0, leftCount, archived, 0, rightCount) >= 0) return false;
                if (leftCount == 0) return true;
            }
        }
    }

    private static String pathKey(String name, boolean directory) {
        return directory ? name.substring(0, name.length() - 1) : name;
    }

    private static void checkSource(ArchiveService.PlannedEntry source, BasicFileAttributes before) throws IOException {
        BasicFileAttributes after;
        try {
            after = Files.readAttributes(source.source(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException error) {
            throw new IOException("Original became unavailable during source verification: "
                    + ArchiveText.escape(source.source().toString()) + ". Please retry.", error);
        }
        if (before.isDirectory() != after.isDirectory() || before.isRegularFile() != after.isRegularFile()
                || !Objects.equals(before.fileKey(), after.fileKey())
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || (!source.directory() && before.size() != after.size())) {
            throw sourceChanged(source);
        }
    }

    private static IOException sourceChanged(ArchiveService.PlannedEntry entry) {
        return new IOException("Original changed during source verification: "
                + ArchiveText.escape(entry.source().toString()) + ". Please retry.");
    }

    private static void notifyProgress(ProgressListener progress, String detail) {
        if (progress != null) progress.onProgress(detail);
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new CancellationException("Source verification cancelled.");
        }
    }
}
