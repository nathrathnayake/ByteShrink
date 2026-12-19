package dev.nath.byteshrink;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Creates and verifies lossless ZIP archives. */
public final class ArchiveService {
    private static final int BUFFER_SIZE = 64 * 1024;
    // A normal DOS date avoids the 1980 sentinel and timezone-dependent extended timestamps.
    private static final LocalDateTime REPRODUCIBLE_TIME = LocalDateTime.of(2000, 1, 1, 0, 0);

    /** Size of a candidate that passed full entry, size, and CRC verification. */
    public record Trial(int level, long archiveBytes) {}

    public record Result(Path archive, long inputBytes, long archiveBytes, int fileCount,
                         int directoryCount, int level, Long targetBytes, boolean targetMet, List<Trial> trials,
                         boolean reproducible) {
        public Result { trials = List.copyOf(trials); }
        public Result(Path archive, long inputBytes, long archiveBytes, int fileCount,
                      int directoryCount, int level, Long targetBytes, boolean targetMet, List<Trial> trials) {
            this(archive, inputBytes, archiveBytes, fileCount, directoryCount, level, targetBytes, targetMet, trials, false);
        }
        public Result(Path archive, long inputBytes, long archiveBytes, int fileCount,
                      int directoryCount, int level, Long targetBytes, boolean targetMet) {
            this(archive, inputBytes, archiveBytes, fileCount, directoryCount, level, targetBytes, targetMet,
                    List.of(new Trial(level, archiveBytes)));
        }
        public long bytesSaved() { return inputBytes - archiveBytes; }
        public double percentSaved() { return inputBytes == 0 ? 0 : (inputBytes - archiveBytes) * 100.0 / inputBytes; }
    }

    /** One planned ZIP entry; directory sizes are zero and entryName is the actual ZIP name. */
    public record PlannedEntry(Path source, String entryName, boolean directory, long size) {
        public String displayName() { return ArchiveText.escape(entryName); }
    }

    /** A metadata-only preview, never reused as an instruction to write an archive. */
    public record Preview(Path archive, long inputBytes, int fileCount, int directoryCount,
                          int level, Long targetBytes, List<PlannedEntry> entries, boolean compareLevels, boolean reproducible) {
        public Preview {
            entries = List.copyOf(entries);
            compareLevels = compareLevels || targetBytes != null;
        }
        public Preview(Path archive, long inputBytes, int fileCount, int directoryCount,
                       int level, Long targetBytes, List<PlannedEntry> entries, boolean compareLevels) {
            this(archive, inputBytes, fileCount, directoryCount, level, targetBytes, entries, compareLevels, false);
        }
        public Preview(Path archive, long inputBytes, int fileCount, int directoryCount,
                       int level, Long targetBytes, List<PlannedEntry> entries) {
            this(archive, inputBytes, fileCount, directoryCount, level, targetBytes, entries, false);
        }
    }

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(int step, int steps, long completedBytes, long totalBytes, String detail);
    }

    private record Item(Path source, String entryName, boolean directory, BasicFileAttributes attributes) {}
    private record Plan(List<Item> items, long bytes, int files, int directories) {}
    private record PreparedPlan(Path destination, Plan plan) {}
    private record Candidate(Path path, long bytes, int level) {}

    /**
     * Plans using the same validation as compression, without reading file contents or writing files.
     * This does not test destination writability; compress always builds a fresh plan.
     */
    public Preview preview(List<Path> inputs, Path output, int level, Long targetBytes,
                           BooleanSupplier cancelled) throws IOException {
        return preview(inputs, output, level, targetBytes, false, cancelled);
    }

    /** Includes the requested all-level comparison mode in the metadata-only preview. */
    public Preview preview(List<Path> inputs, Path output, int level, Long targetBytes,
                           boolean compareLevels, BooleanSupplier cancelled) throws IOException {
        return preview(inputs, output, level, targetBytes, compareLevels, false, cancelled);
    }

    /** Reproducible mode sorts ZIP names and uses fixed stored timestamps, without changing sources. */
    public Preview preview(List<Path> inputs, Path output, int level, Long targetBytes,
                           boolean compareLevels, boolean reproducible, BooleanSupplier cancelled) throws IOException {
        PreparedPlan prepared = prepare(inputs, output, level, targetBytes, reproducible, cancelled);
        Plan plan = prepared.plan();
        List<PlannedEntry> entries = new ArrayList<>();
        for (Item item : plan.items()) {
            checkCancelled(cancelled);
            entries.add(new PlannedEntry(item.source(), item.entryName(), item.directory(),
                    item.directory() ? 0 : item.attributes().size()));
        }
        checkCancelled(cancelled);
        return new Preview(prepared.destination(), plan.bytes(), plan.files(), plan.directories(),
                level, targetBytes, entries, compareLevels, reproducible);
    }

    private PreparedPlan prepare(List<Path> inputs, Path output, int level, Long targetBytes,
                                 boolean reproducible, BooleanSupplier cancelled) throws IOException {
        if (level < 0 || level > 9) throw new IllegalArgumentException("Compression level must be between 0 and 9.");
        if (targetBytes != null && targetBytes < 1) throw new IllegalArgumentException("The target size must be greater than zero.");
        if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("Add at least one file or folder.");
        if (output == null) throw new IllegalArgumentException("Choose a valid output location.");
        checkCancelled(cancelled);

        Path destination = output.toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (parent == null) throw new IllegalArgumentException("Choose a valid output location.");
        if (Files.isDirectory(destination)) throw new IllegalArgumentException("The output path points to a folder.");

        Plan plan = makePlan(inputs, destination, cancelled);
        if (plan.items().isEmpty()) throw new IllegalArgumentException("The selected folders contain no regular files or folders to archive.");
        boolean destinationExists = Files.exists(destination);
        Set<String> entryNames = new HashSet<>();
        for (Item item : plan.items()) {
            checkCancelled(cancelled);
            String entryPath = item.directory() ? item.entryName().substring(0, item.entryName().length() - 1) : item.entryName();
            if (!entryNames.add(entryPath)) {
                throw new IOException("Archive plan contains duplicate entry: " + item.entryName());
            }
            if (!item.directory() && (item.source().equals(destination)
                    || (destinationExists && Files.isSameFile(item.source(), destination)))) {
                throw new IllegalArgumentException("The archive cannot overwrite one of its input files.");
            }
        }

        if (reproducible) {
            checkCancelled(cancelled);
            List<Item> ordered = new ArrayList<>(plan.items());
            ordered.sort(Comparator.comparing(Item::entryName));
            plan = new Plan(List.copyOf(ordered), plan.bytes(), plan.files(), plan.directories());
        }
        checkCancelled(cancelled);
        return new PreparedPlan(destination, plan);
    }

    public Result compress(List<Path> inputs, Path output, int level, Long targetBytes,
                           ProgressListener progress, BooleanSupplier cancelled) throws IOException {
        return compress(inputs, output, level, targetBytes, false, progress, cancelled);
    }

    /**
     * Compares levels 0–9 when requested or when a target is set; keeps the smallest verified ZIP.
     * A null progress listener disables notifications.
     */
    public Result compress(List<Path> inputs, Path output, int level, Long targetBytes,
                           boolean compareLevels, ProgressListener progress, BooleanSupplier cancelled) throws IOException {
        return compress(inputs, output, level, targetBytes, compareLevels, false, progress, cancelled);
    }

    /**
     * Opt-in reproducible layout: ZIP names sorted by Java String order and stored local timestamps
     * fixed to 2000-01-01 00:00. Identical bytes require the same naming, level, and ZIP implementation.
     */
    public Result compress(List<Path> inputs, Path output, int level, Long targetBytes,
                           boolean compareLevels, boolean reproducible, ProgressListener progress,
                           BooleanSupplier cancelled) throws IOException {
        ProgressListener listener = progress == null ? (step, steps, done, total, detail) -> {} : progress;
        PreparedPlan prepared = prepare(inputs, output, level, targetBytes, reproducible, cancelled);
        Path destination = prepared.destination();
        Path parent = destination.getParent();
        Plan plan = prepared.plan();
        checkCancelled(cancelled);
        Files.createDirectories(parent);
        List<Path> temporaryFiles = new ArrayList<>();
        try {
            Candidate best = null;
            List<Trial> trials = new ArrayList<>();
            int[] levels = compareLevels || targetBytes != null
                    ? new int[] { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9 } : new int[] { level };
            long totalBytes = Math.max(1, plan.bytes());
            for (int attempt = 0; attempt < levels.length; attempt++) {
                checkCancelled(cancelled);
                int candidateLevel = levels[attempt];
                Path temporary = Files.createTempFile(parent, ".byteshrink-", ".zip.tmp");
                temporaryFiles.add(temporary);
                int progressStep = attempt;
                writeZip(plan, temporary, candidateLevel, reproducible, totalBytes,
                        (done, detail) -> listener.onProgress(progressStep, levels.length, done, totalBytes, detail), cancelled);
                verifyZip(temporary, plan, cancelled);
                long candidateBytes = Files.size(temporary);
                trials.add(new Trial(candidateLevel, candidateBytes));
                if (best == null || candidateBytes < best.bytes()) {
                    if (best != null) {
                        Files.deleteIfExists(best.path());
                        temporaryFiles.remove(best.path());
                    }
                    best = new Candidate(temporary, candidateBytes, candidateLevel);
                } else {
                    Files.deleteIfExists(temporary);
                    temporaryFiles.remove(temporary);
                }
                listener.onProgress(attempt + 1, levels.length, 0, 1,
                        "Verified compression level " + candidateLevel);
            }

            checkCancelled(cancelled);
            listener.onProgress(levels.length, levels.length, 0, 1, "Rechecking selected ZIP before saving…");
            checkCancelled(cancelled);
            verifyZip(best.path(), plan, cancelled);
            if (Files.size(best.path()) != best.bytes()) {
                throw new IOException("Selected ZIP size changed after verification. Please retry.");
            }
            for (Item item : plan.items()) {
                checkCancelled(cancelled);
                if (!item.directory()) checkSourceUnchanged(item);
            }
            checkCancelled(cancelled);
            boolean targetMet = targetBytes == null || best.bytes() <= targetBytes;
            try {
                Files.move(best.path(), destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicMoveNotSupported) {
                Files.move(best.path(), destination, StandardCopyOption.REPLACE_EXISTING);
            }
            temporaryFiles.remove(best.path());
            return new Result(destination, plan.bytes(), Files.size(destination), plan.files(),
                    plan.directories(), best.level(), targetBytes, targetMet, trials, reproducible);
        } finally {
            for (Path temporary : temporaryFiles) Files.deleteIfExists(temporary);
        }
    }

    private Plan makePlan(List<Path> inputs, Path destination, BooleanSupplier cancelled) throws IOException {
        List<Path> roots = new ArrayList<>();
        for (Path input : inputs) {
            checkCancelled(cancelled);
            if (input == null) continue;
            Path path = input.toAbsolutePath().normalize();
            if (!Files.exists(path)) throw new IOException("Input no longer exists: " + path);
            if (Files.isSymbolicLink(path)) throw new IOException("Symbolic links are not supported: " + path);
            if (!roots.contains(path)) roots.add(path);
        }
        roots.removeIf(path -> roots.stream().anyMatch(other -> !other.equals(path)
                && Files.isDirectory(other) && path.startsWith(other)));

        List<Item> items = new ArrayList<>();
        Set<String> usedRootNames = new HashSet<>();
        long[] bytes = { 0 };
        int[] fileCount = { 0 };
        int[] directoryCount = { 0 };
        for (Path root : roots) {
            checkCancelled(cancelled);
            String baseName = cleanSegment(root.getFileName() == null ? "archive-root" : root.getFileName().toString());
            String uniqueName = uniqueName(baseName, usedRootNames);
            if (Files.isDirectory(root)) {
                Files.walkFileTree(root, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
                        checkCancelled(cancelled);
                        String relative = cleanRelative(root.relativize(directory));
                        String entry = relative.isEmpty() ? uniqueName + "/" : uniqueName + "/" + relative + "/";
                        items.add(new Item(directory, entry, true, null));
                        directoryCount[0]++;
                        return FileVisitResult.CONTINUE;
                    }
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        checkCancelled(cancelled);
                        if (file.toAbsolutePath().normalize().equals(destination)) return FileVisitResult.CONTINUE;
                        if (attrs.isSymbolicLink()) throw new IOException("Symbolic links are not supported: " + file);
                        if (!attrs.isRegularFile()) throw new IOException("Unsupported input type: " + file);
                        String relative = cleanRelative(root.relativize(file));
                        items.add(new Item(file, uniqueName + "/" + relative, false, attrs));
                        bytes[0] += attrs.size();
                        fileCount[0]++;
                        return FileVisitResult.CONTINUE;
                    }
                });
            } else {
                BasicFileAttributes attrs = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isRegularFile()) throw new IOException("Unsupported input type: " + root);
                items.add(new Item(root, uniqueName, false, attrs));
                bytes[0] += attrs.size();
                fileCount[0]++;
            }
        }
        return new Plan(List.copyOf(items), bytes[0], fileCount[0], directoryCount[0]);
    }

    private String uniqueName(String baseName, Set<String> usedNames) {
        String candidate = baseName;
        int suffix = 2;
        while (!usedNames.add(candidate)) {
            int dot = baseName.lastIndexOf('.');
            if (dot > 0 && dot < baseName.length() - 1) {
                candidate = baseName.substring(0, dot) + " (" + suffix++ + ")" + baseName.substring(dot);
            } else {
                candidate = baseName + " (" + suffix++ + ")";
            }
        }
        return candidate;
    }

    private static String cleanSegment(String name) { return name.replace('/', '_').replace('\\', '_'); }

    private static String cleanRelative(Path path) {
        StringBuilder cleaned = new StringBuilder();
        for (Path part : path) {
            String segment = part.toString();
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) throw new IllegalArgumentException("Input path contains an unsafe parent segment.");
            if (cleaned.length() > 0) cleaned.append('/');
            cleaned.append(cleanSegment(segment));
        }
        return cleaned.toString();
    }

    private void writeZip(Plan plan, Path temporary, int level, boolean reproducible, long totalBytes,
                          EntryProgress progress, BooleanSupplier cancelled) throws IOException {
        long completed = 0;
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
            zip.setLevel(level);
            byte[] buffer = new byte[BUFFER_SIZE];
            for (Item item : plan.items()) {
                checkCancelled(cancelled);
                ZipEntry entry = new ZipEntry(item.entryName());
                if (reproducible) entry.setTimeLocal(REPRODUCIBLE_TIME);
                else {
                    try { entry.setTime(Files.getLastModifiedTime(item.source()).toMillis()); }
                    catch (IOException ignored) { /* Timestamps are optional metadata. */ }
                }
                zip.putNextEntry(entry);
                if (!item.directory()) {
                    checkSourceUnchanged(item);
                    long sourceBytes = 0;
                    try (InputStream input = new BufferedInputStream(Files.newInputStream(item.source(), LinkOption.NOFOLLOW_LINKS))) {
                        int read;
                        while ((read = input.read(buffer)) != -1) {
                            checkCancelled(cancelled);
                            sourceBytes += read;
                            if (sourceBytes > item.attributes().size()) {
                                throw new IOException("Input changed during compression: " + item.source());
                            }
                            zip.write(buffer, 0, read);
                            completed += read;
                            progress.update(Math.min(completed, totalBytes), item.source().getFileName().toString());
                        }
                    }
                    if (sourceBytes != item.attributes().size()) {
                        throw new IOException("Input changed during compression: " + item.source());
                    }
                    checkSourceUnchanged(item);
                }
                zip.closeEntry();
            }
            zip.finish();
        }
    }

    private static void checkSourceUnchanged(Item item) throws IOException {
        BasicFileAttributes current;
        try {
            current = Files.readAttributes(item.source(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException error) {
            throw new IOException("Input became unavailable during compression: " + item.source(), error);
        }
        BasicFileAttributes planned = item.attributes();
        if (!current.isRegularFile() || current.size() != planned.size()
                || !current.lastModifiedTime().equals(planned.lastModifiedTime())
                || !Objects.equals(current.fileKey(), planned.fileKey())) {
            throw new IOException("Input changed during compression: " + item.source() + ". Please retry.");
        }
    }

    private void verifyZip(Path archive, Plan plan, BooleanSupplier cancelled) throws IOException {
        Map<String, Item> expectedEntries = new HashMap<>();
        for (Item item : plan.items()) {
            if (expectedEntries.put(item.entryName(), item) != null) {
                throw new IOException("Archive plan contains duplicate entry: " + item.entryName());
            }
        }
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            byte[] buffer = new byte[BUFFER_SIZE];
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                checkCancelled(cancelled);
                ZipEntry entry = entries.nextElement();
                Item expected = expectedEntries.remove(entry.getName());
                if (expected == null) {
                    throw new IOException("Archive verification found an unexpected or duplicate entry: " + entry.getName());
                }
                if (expected.directory() != entry.isDirectory()) {
                    throw new IOException("Archive verification found an entry with the wrong type: " + entry.getName());
                }
                long expectedSize = expected.directory() ? 0 : expected.attributes().size();
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream input = new BufferedInputStream(zip.getInputStream(entry))) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        checkCancelled(cancelled);
                        crc.update(buffer, 0, read);
                        size += read;
                        if (size > expectedSize) throw new IOException("Archive verification failed for " + entry.getName());
                    }
                }
                if (size != expectedSize || size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                    throw new IOException("Archive verification failed for " + entry.getName());
                }
            }
        }
        if (!expectedEntries.isEmpty()) {
            throw new IOException("Archive verification found a missing entry: " + expectedEntries.keySet().iterator().next());
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new java.util.concurrent.CancellationException("Compression cancelled.");
        }
    }

    @FunctionalInterface
    private interface EntryProgress { void update(long completedBytes, String detail); }
}
