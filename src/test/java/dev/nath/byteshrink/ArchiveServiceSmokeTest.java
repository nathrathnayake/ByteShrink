package dev.nath.byteshrink;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Dependency-free integration checks for archive creation, verification, and size targets. */
public final class ArchiveServiceSmokeTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("byteshrink-test-");
        try {
            Path folder = Files.createDirectories(root.resolve("sample-folder/nested"));
            Files.createDirectories(root.resolve("empty-folder"));
            byte[] repeated = "ByteShrink keeps the original data intact.\n".repeat(30_000).getBytes(StandardCharsets.UTF_8);
            Files.write(folder.resolve("notes.txt"), repeated);
            byte[] randomBytes = new byte[16_384];
            new Random(42).nextBytes(randomBytes);
            Files.write(root.resolve("random.bin"), randomBytes);

            Path normalArchive = root.resolve("normal.zip");
            ArchiveService.Result normal = new ArchiveService().compress(
                    List.of(root.resolve("sample-folder"), root.resolve("empty-folder"), root.resolve("random.bin")), normalArchive, 9, null,
                    (step, steps, done, total, detail) -> {}, () -> false);
            check(Files.isRegularFile(normalArchive), "normal archive was not created");
            check(normal.fileCount() == 2, "wrong file count");
            check(normal.directoryCount() == 3, "wrong directory count");
            check(normal.archiveBytes() == Files.size(normalArchive), "reported archive size is wrong");
            try (ZipFile zip = new ZipFile(normalArchive.toFile())) {
                check(zip.getEntry("sample-folder/nested/notes.txt") != null, "folder structure was not preserved");
                check(zip.getEntry("empty-folder/") != null, "empty folder was not preserved");
                check(zip.getEntry("random.bin") != null, "standalone file was not added");
                check(zip.size() == normal.fileCount() + normal.directoryCount(), "archive is missing planned entries");
                try (var input = zip.getInputStream(zip.getEntry("sample-folder/nested/notes.txt"))) {
                    check(java.util.Arrays.equals(input.readAllBytes(), repeated), "compressed text did not round-trip");
                }
                try (var input = zip.getInputStream(zip.getEntry("random.bin"))) {
                    check(java.util.Arrays.equals(input.readAllBytes(), randomBytes), "compressed binary did not round-trip");
                }
            }

            Path impossibleTargetArchive = root.resolve("tiny-target.zip");
            ArchiveService.Result tinyTarget = new ArchiveService().compress(
                    List.of(root.resolve("random.bin")), impossibleTargetArchive, 9, 1L,
                    (step, steps, done, total, detail) -> {}, () -> false);
            check(!tinyTarget.targetMet(), "a one-byte target should not be reported as met");
            check(Files.isRegularFile(impossibleTargetArchive), "best-effort archive was not kept");
            check(tinyTarget.archiveBytes() > 1, "unexpected archive size");

            Path achievableTargetArchive = root.resolve("achievable-target.zip");
            ArchiveService.Result achievableTarget = new ArchiveService().compress(
                    List.of(root.resolve("sample-folder"), root.resolve("random.bin")), achievableTargetArchive, 9, 1_000_000L,
                    (step, steps, done, total, detail) -> {}, () -> false);
            check(achievableTarget.targetMet(), "a roomy target should be reported as met");
            check(achievableTarget.archiveBytes() <= 1_000_000L, "archive exceeded an achievable target");

            Path left = Files.createDirectories(root.resolve("left"));
            Path right = Files.createDirectories(root.resolve("right"));
            Files.writeString(left.resolve("same.txt"), "left");
            Files.writeString(right.resolve("same.txt"), "right");
            Path collisionArchive = root.resolve("collisions.zip");
            new ArchiveService().compress(List.of(left.resolve("same.txt"), right.resolve("same.txt")),
                    collisionArchive, 6, null, (step, steps, done, total, detail) -> {}, () -> false);
            try (ZipFile zip = new ZipFile(collisionArchive.toFile())) {
                check(zip.getEntry("same.txt") != null && zip.getEntry("same (2).txt") != null,
                        "duplicate top-level names were not made unique");
            }

            checkInputFileProtection(root);
            checkNestedSymbolicLinks(root);
            checkOutputDirectoryPlanning(root);
            checkPlanningCancellation(root);
            checkChangingInputs(root);
            checkOptionalProgress(root);
            checkSelectedZipSafety();
            checkDirectoryZipSafety();

            Path protectedArchive = root.resolve("protected.zip");
            byte[] keepExisting = "preserve existing destination".getBytes(StandardCharsets.UTF_8);
            Files.write(protectedArchive, keepExisting);
            boolean cancelled = false;
            try {
                new ArchiveService().compress(List.of(root.resolve("random.bin")), protectedArchive, 9, null,
                        (step, steps, done, total, detail) -> {}, () -> true);
            } catch (java.util.concurrent.CancellationException expected) {
                cancelled = true;
            }
            check(cancelled, "pre-cancelled compression did not cancel");
            check(java.util.Arrays.equals(Files.readAllBytes(protectedArchive), keepExisting),
                    "cancellation modified an existing destination");

            System.out.println("PASS: round-trip integrity, entry coverage, empty folders, target sizing, duplicate names, input-file protection, output-folder planning, and cancellation safety");
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) {}
                });
            }
        }
    }

    private static void checkSelectedZipSafety() throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "selected-zip-safety-").toAbsolutePath();
        byte[] original = "Selected ZIP data must remain intact.\n".repeat(3_000).getBytes(StandardCharsets.UTF_8);
        byte[] previous = "Keep the previous destination intact.".getBytes(StandardCharsets.UTF_8);
        try {
            for (String mode : List.of("single", "compare", "target")) {
                for (String damage : List.of("crc", "size", "file-short", "file-long")) {
                    for (boolean existingDestination : List.of(false, true)) {
                        Path directory = Files.createDirectory(root.resolve(mode + "-" + damage + "-" + existingDestination));
                        Path source = Files.write(directory.resolve("notes.bin"), original);
                        Path destination = directory.resolve("archive.zip");
                        if (existingDestination) Files.write(destination, previous);
                        FileTime sourceTime = Files.getLastModifiedTime(source);
                        FileTime destinationTime = existingDestination ? Files.getLastModifiedTime(destination) : null;
                        boolean[] changed = { false };
                        boolean rejected = false;
                        try {
                            new ArchiveService().compress(List.of(source), destination, 6,
                                    mode.equals("target") ? 1_000_000L : null, mode.equals("compare"),
                                    (step, steps, done, total, detail) -> {
                                        if (step != steps || !detail.startsWith("Verified compression level ") || changed[0]) return;
                                        changed[0] = true;
                                        try { damageSelectedZip(directory, damage, original); }
                                        catch (IOException error) { throw new java.io.UncheckedIOException(error); }
                                    }, null);
                        } catch (IOException expected) {
                            rejected = true;
                            if (damage.equals("size")) {
                                check(expected.getMessage().contains("Selected ZIP size changed"),
                                        "selected-ZIP failure did not identify the changed archive size: " + expected);
                            }
                        }
                        check(changed[0] && rejected, "compression published a selected ZIP changed after candidate verification");
                        checkSelectedFailureSafety(directory, source, original, sourceTime, destination, previous, destinationTime);
                    }
                }
            }
            byte[] random = new byte[3 * 64 * 1024];
            new Random(123).nextBytes(random);
            for (boolean existingDestination : List.of(false, true)) {
                Path directory = Files.createDirectory(root.resolve("cancel-" + existingDestination));
                Path source = Files.write(directory.resolve("notes.bin"), random);
                Path destination = directory.resolve("archive.zip");
                if (existingDestination) Files.write(destination, previous);
                FileTime sourceTime = Files.getLastModifiedTime(source);
                FileTime destinationTime = existingDestination ? Files.getLastModifiedTime(destination) : null;
                boolean[] rechecking = { false };
                int[] polls = { 0 };
                boolean cancelled = false;
                try {
                    new ArchiveService().compress(List.of(source), destination, 6, null,
                            (step, steps, done, total, detail) -> {
                                if (detail.startsWith("Rechecking selected ZIP")) rechecking[0] = true;
                            }, () -> rechecking[0] && ++polls[0] >= 4);
                } catch (java.util.concurrent.CancellationException expected) { cancelled = true; }
                check(rechecking[0] && polls[0] >= 4 && cancelled, "selected-ZIP streaming recheck ignored cancellation");
                checkSelectedFailureSafety(directory, source, random, sourceTime, destination, previous, destinationTime);
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS: selected ZIP is rechecked before saving (CRC, archive and planned file sizes, all compression modes, cancellation, destination safety, and cleanup)");
    }

    private static void checkDirectoryZipSafety() throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "directory-zip-safety-").toAbsolutePath();
        byte[] previous = "Keep the previous destination intact.".getBytes(StandardCharsets.UTF_8);
        try {
            for (String mode : List.of("single", "compare", "target")) {
                for (boolean reproducible : List.of(false, true)) {
                    for (String damage : List.of("crc", "payload")) {
                        for (boolean existing : List.of(false, true)) {
                            Path directory = Files.createDirectory(root.resolve(mode + "-" + reproducible + "-" + damage + "-" + existing));
                            Path source = Files.createDirectory(directory.resolve("empty"));
                            Path destination = directory.resolve("archive.zip");
                            if (existing) Files.write(destination, previous);
                            FileTime sourceTime = Files.getLastModifiedTime(source);
                            FileTime destinationTime = existing ? Files.getLastModifiedTime(destination) : null;
                            boolean[] changed = { false };
                            boolean rejected = false;
                            try {
                                new ArchiveService().compress(List.of(source), destination, 6,
                                        mode.equals("target") ? 1_000_000L : null, mode.equals("compare"), reproducible,
                                        (step, steps, done, total, detail) -> {
                                            if (step != steps || !detail.startsWith("Verified compression level ") || changed[0]) return;
                                            changed[0] = true;
                                            try {
                                                if (damage.equals("crc")) damageSelectedZip(directory, "crc", new byte[0]);
                                                else replaceDirectoryPayload(directory);
                                            } catch (IOException error) { throw new java.io.UncheckedIOException(error); }
                                        }, null);
                            } catch (IOException expected) { rejected = true; }
                            check(changed[0] && rejected, "compression published a directory entry with invalid CRC or nonempty payload");
                            check(Files.isDirectory(source) && Files.getLastModifiedTime(source).equals(sourceTime), "directory verification changed the original folder");
                            try (var contents = Files.list(source)) {
                                check(contents.findAny().isEmpty(), "directory verification created or extracted source contents");
                            }
                            if (existing) {
                                check(java.util.Arrays.equals(Files.readAllBytes(destination), previous)
                                        && Files.getLastModifiedTime(destination).equals(destinationTime), "directory failure touched an existing destination");
                            } else check(!Files.exists(destination), "directory failure published a new destination");
                            try (var contents = Files.list(directory)) {
                                check(contents.count() == (existing ? 2 : 1), "directory failure left temporary files");
                            }
                        }
                    }
                }
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS: directory entries require zero payload and valid CRC in all compression and timestamp modes, preserving folders and destinations");
    }

    private static void replaceDirectoryPayload(Path directory) throws IOException {
        List<Path> candidates;
        try (var paths = Files.list(directory)) {
            candidates = paths.filter(path -> path.getFileName().toString().startsWith(".byteshrink-")).toList();
        }
        check(candidates.size() == 1, "test expected the retained best directory candidate");
        Path selected = candidates.get(0);
        int originalSize = Math.toIntExact(Files.size(selected));
        Files.write(selected, zipWithReplacement(originalSize, "empty/", new byte[] { 7 }, true));
        ArchiveInspector.Result intact = new ArchiveInspector().inspect(selected, null, null);
        check(intact.fileCount() == 0 && intact.directoryCount() == 1 && intact.contentBytes() == 1
                && intact.archiveBytes() == originalSize, "directory fixture is invalid or changed the total archive size");
    }

    private static void damageSelectedZip(Path directory, String damage, byte[] original) throws IOException {
        List<Path> candidates;
        try (var files = Files.list(directory)) {
            candidates = files.filter(path -> path.getFileName().toString().startsWith(".byteshrink-")).toList();
        }
        check(candidates.size() == 1, "test expected only the retained best candidate");
        Path selected = candidates.get(0);
        byte[] zipBytes = Files.readAllBytes(selected);
        int originalArchiveBytes = zipBytes.length;
        ByteBuffer header = ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN);
        int end = zipBytes.length - 22;
        check(header.getInt(end) == 0x06054b50 && header.getShort(end + 20) == 0, "test ZIP has unexpected end metadata");
        if (damage.equals("crc")) {
            // Alter only the central-directory CRC, leaving the payload and archive length intact.
            int central = header.getInt(end + 16);
            check(header.getInt(central) == 0x02014b50, "test ZIP has no central directory");
            zipBytes[central + 16] ^= 1;
        } else if (damage.startsWith("file-")) {
            byte[] replacement = new byte[damage.equals("file-short") ? 0 : original.length + 1];
            zipBytes = zipWithReplacement(originalArchiveBytes, replacement);
        } else {
            byte[] comment = "changed after candidate verification".getBytes(StandardCharsets.UTF_8);
            zipBytes = java.util.Arrays.copyOf(zipBytes, zipBytes.length + comment.length);
            System.arraycopy(comment, 0, zipBytes, end + 22, comment.length);
            ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN).putShort(end + 20, (short) comment.length);
        }
        Files.write(selected, zipBytes);
        if (damage.startsWith("file-")) {
            ArchiveInspector.Result intact = new ArchiveInspector().inspect(selected, null, null);
            long replacementBytes = damage.equals("file-short") ? 0 : original.length + 1L;
            check(intact.fileCount() == 1 && intact.contentBytes() == replacementBytes
                    && intact.archiveBytes() == originalArchiveBytes, "replacement fixture is invalid or changed the total ZIP size");
        }
        if (damage.equals("size")) {
            ArchiveInspector.Result intact = new ArchiveInspector().inspect(selected, null, null);
            check(intact.fileCount() == 1 && intact.contentBytes() == original.length, "size-change fixture damaged ZIP integrity");
            try (ZipFile zip = new ZipFile(selected.toFile()); var input = zip.getInputStream(zip.getEntry("notes.bin"))) {
                check(java.util.Arrays.equals(input.readAllBytes(), original), "size-change fixture altered file bytes");
            }
        }
    }

    private static byte[] zipWithReplacement(int archiveBytes, byte[] replacement) throws IOException {
        return zipWithReplacement(archiveBytes, "notes.bin", replacement, false);
    }

    private static byte[] zipWithReplacement(int archiveBytes, String name, byte[] replacement, boolean stored) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            zip.setLevel(9);
            ZipEntry entry = new ZipEntry(name);
            if (stored) {
                CRC32 crc = new CRC32();
                crc.update(replacement);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(replacement.length);
                entry.setCompressedSize(replacement.length);
                entry.setCrc(crc.getValue());
            }
            zip.putNextEntry(entry);
            zip.write(replacement);
            zip.closeEntry();
        }
        byte[] rebuilt = buffer.toByteArray();
        int padding = archiveBytes - rebuilt.length;
        check(padding >= 0 && padding <= 0xFFFF, "replacement fixture cannot retain the original archive length");
        check(ByteBuffer.wrap(rebuilt).order(ByteOrder.LITTLE_ENDIAN).getInt(rebuilt.length - 22) == 0x06054b50,
                "replacement fixture has unexpected end metadata");
        byte[] padded = java.util.Arrays.copyOf(rebuilt, archiveBytes);
        java.util.Arrays.fill(padded, rebuilt.length, padded.length, (byte) 'x');
        ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN).putShort(rebuilt.length - 2, (short) padding);
        return padded;
    }

    private static void checkSelectedFailureSafety(Path directory, Path source, byte[] original, FileTime sourceTime,
                                                    Path destination, byte[] previous, FileTime destinationTime) throws IOException {
        check(java.util.Arrays.equals(Files.readAllBytes(source), original) && Files.getLastModifiedTime(source).equals(sourceTime),
                "selected-ZIP failure changed an original file or its modification time");
        if (destinationTime == null) check(!Files.exists(destination), "selected-ZIP failure published a new destination");
        else check(java.util.Arrays.equals(Files.readAllBytes(destination), previous)
                && Files.getLastModifiedTime(destination).equals(destinationTime), "selected-ZIP failure replaced or touched an existing destination");
        try (var files = Files.list(directory)) {
            check(files.count() == (destinationTime == null ? 1 : 2), "selected-ZIP failure left temporary files or unexpected output");
        }
    }

    private static void checkOptionalProgress(Path root) throws Exception {
        Path source = root.resolve("random.bin");
        byte[] original = Files.readAllBytes(source);
        for (int mode = 0; mode < 3; mode++) {
            Path output = root.resolve("silent-" + mode + ".zip");
            ArchiveService service = new ArchiveService();
            ArchiveService.Result result = mode == 1
                    ? service.compress(List.of(source), output, 6, null, true, null, null)
                    : service.compress(List.of(source), output, 6, mode == 2 ? 1_000_000L : null, null, null);
            check(result.trials().size() == (mode == 0 ? 1 : 10), "silent compression changed the number of tested levels");
            check(result.archiveBytes() == Files.size(output), "silent compression reported the wrong archive size");
            try (ZipFile zip = new ZipFile(output.toFile()); var input = zip.getInputStream(zip.getEntry("random.bin"))) {
                check(java.util.Arrays.equals(input.readAllBytes(), original), "silent compression did not round-trip source bytes");
            }
        }
        Path emptyOutput = root.resolve("silent-empty.zip");
        ArchiveService.Result empty = new ArchiveService().compress(List.of(root.resolve("empty-folder")), emptyOutput, 6, null, null, null);
        check(empty.fileCount() == 0 && empty.directoryCount() == 1, "silent compression lost an empty folder");
        try (ZipFile zip = new ZipFile(emptyOutput.toFile())) {
            check(zip.size() == 1 && zip.getEntry("empty-folder/") != null, "silent compression omitted the empty folder entry");
        }
        Path protectedOutput = root.resolve("silent-cancel.zip");
        Files.writeString(protectedOutput, "Keep the previous destination.");
        int[] polls = { 0 };
        boolean cancelled = false;
        try {
            new ArchiveService().compress(List.of(source), protectedOutput, 6, null, null, () -> ++polls[0] >= 10);
        } catch (java.util.concurrent.CancellationException expected) { cancelled = true; }
        check(cancelled && Files.readString(protectedOutput).equals("Keep the previous destination."),
                "silent compression ignored cancellation or replaced an existing destination");
        check(java.util.Arrays.equals(Files.readAllBytes(source), original), "silent compression changed its input");
        try (var paths = Files.list(root)) {
            check(paths.noneMatch(path -> path.getFileName().toString().startsWith(".byteshrink-")), "silent cancellation left temporary archives");
        }
        System.out.println("PASS: optional progress listener (single level, comparison, target size, empty folders, and cancellation safety)");
    }

    private static void checkChangingInputs(Path root) throws Exception {
        byte[] original = new byte[3 * 64 * 1024];
        new Random(71).nextBytes(original);
        byte[] previousArchive = "Keep the previous archive intact.".getBytes(StandardCharsets.UTF_8);
        for (String phase : List.of("growing", "edited", "removed")) {
            for (boolean existingDestination : List.of(false, true)) {
                Path directory = Files.createDirectories(root.resolve("changing-" + phase + "-" + existingDestination));
                Path inputFolder = Files.createDirectories(directory.resolve("inputs"));
                Path source = Files.write(inputFolder.resolve("notes.bin"), original);
                Path destination = directory.resolve("archive.zip");
                if (existingDestination) Files.write(destination, previousArchive);
                byte[] changedContents = java.util.Arrays.copyOf(original,
                        original.length + (phase.equals("growing") ? 1 : 0));
                changedContents[changedContents.length - 1] ^= 1;
                var changedTime = java.nio.file.attribute.FileTime.fromMillis(
                        Files.getLastModifiedTime(source).toMillis() + 10_000);
                boolean[] changed = { false };
                boolean refused = false;
                try {
                    // Use a nested input and all-level search for edits between candidates.
                    new ArchiveService().compress(List.of(phase.equals("edited") ? inputFolder : source),
                            destination, 6, phase.equals("edited") ? 1_000_000L : null,
                            (step, steps, done, total, detail) -> {
                                boolean trigger = switch (phase) {
                                    case "growing" -> done > 0;
                                    case "edited" -> step == 1 && detail.startsWith("Verified compression level ");
                                    case "removed" -> step == steps && detail.startsWith("Verified compression level ");
                                    default -> false;
                                };
                                if (!trigger || changed[0]) return;
                                changed[0] = true;
                                try {
                                    if (phase.equals("growing")) {
                                        Files.write(source, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND);
                                    } else if (phase.equals("edited")) {
                                        Files.write(source, changedContents);
                                        Files.setLastModifiedTime(source, changedTime);
                                    } else {
                                        Files.delete(source);
                                    }
                                } catch (IOException error) {
                                    throw new java.io.UncheckedIOException(error);
                                }
                            }, () -> false);
                } catch (IOException expected) {
                    refused = true;
                    check(expected.getMessage().contains(source.toString()), "changed-input error omitted the source path");
                }
                check(changed[0], "test did not change the input during " + phase);
                check(refused, "compression accepted an input " + phase + " during compression");
                if (existingDestination) {
                    check(java.util.Arrays.equals(Files.readAllBytes(destination), previousArchive),
                            "changed input replaced an existing destination");
                } else {
                    check(!Files.exists(destination), "changed input published a new destination");
                }
                if (phase.equals("removed")) {
                    check(!Files.exists(source), "compression recreated a removed input");
                } else {
                    check(java.util.Arrays.equals(Files.readAllBytes(source), changedContents),
                            "compression modified the externally changed input");
                }
                try (var children = Files.list(directory)) {
                    check(children.noneMatch(path -> path.getFileName().toString().startsWith(".byteshrink-")),
                            "changed-input failure left a temporary archive");
                }
            }
        }
        System.out.println("PASS: growing, edited, and removed inputs abort safely during writing, between levels, and before publication");
    }

    private static void checkNestedSymbolicLinks(Path root) throws Exception {
        Path source = Files.createDirectories(root.resolve("nested-link-source"));
        Files.writeString(source.resolve("notes.txt"), "Keep the original source intact.");
        Path targetFile = Files.writeString(root.resolve("nested-link-target.txt"), "Linked file contents.");
        Path targetDirectory = Files.createDirectories(root.resolve("nested-link-target-folder"));
        List<Path> targets = List.of(targetFile, targetDirectory, root.resolve("nested-link-missing-target"));
        Path destination = root.resolve("nested-link-protected.zip");
        byte[] original = "Keep the previous archive intact.".getBytes(StandardCharsets.UTF_8);
        Files.write(destination, original);
        for (int i = 0; i < targets.size(); i++) {
            Path link = source.resolve("link-" + i);
            try {
                Files.createSymbolicLink(link, targets.get(i));
            } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
                System.out.println("SKIP: nested symbolic-link checks (link creation unavailable: "
                        + unavailable.getClass().getSimpleName() + ")");
                return;
            }
            try {
                boolean rejected = false;
                try {
                    new ArchiveService().compress(List.of(source), destination, 6, null,
                            (step, steps, done, total, detail) -> {}, () -> false);
                } catch (IOException expected) {
                    rejected = true;
                    check(expected.getMessage() != null && expected.getMessage().contains(link.toString()),
                            "unsupported-input error did not identify the nested link");
                }
                check(rejected, "a nested symbolic link was silently omitted");
                check(java.util.Arrays.equals(Files.readAllBytes(destination), original),
                        "a rejected nested link modified the previous archive");
            } finally {
                Files.deleteIfExists(link);
            }
        }
        check(Files.readString(source.resolve("notes.txt")).equals("Keep the original source intact."),
                "a rejected nested link modified source contents");
        System.out.println("PASS: nested file, directory, and broken symbolic links are rejected without replacing the destination");
    }

    private static void checkPlanningCancellation(Path root) throws Exception {
        Path source = Files.createDirectories(root.resolve("cancel-scan-source"));
        for (int i = 0; i < 12; i++) {
            Files.writeString(source.resolve("file-" + i + ".txt"), "Keep this source data.");
        }
        Path outputFolder = root.resolve("cancel-scan-output/nested");
        int[] polls = { 0 };
        boolean cancelled = false;
        try {
            // Allow scanning to begin, then request cancellation on a later poll.
            new ArchiveService().compress(List.of(source), outputFolder.resolve("archive.zip"), 6, null,
                    (step, steps, done, total, detail) -> {}, () -> ++polls[0] >= 5);
        } catch (java.util.concurrent.CancellationException expected) {
            cancelled = true;
        }
        check(cancelled, "cancellation during folder scanning was not observed");
        check(!Files.exists(root.resolve("cancel-scan-output")), "planning cancellation created output folders");
        check(Files.readString(source.resolve("file-0.txt")).equals("Keep this source data."),
                "planning cancellation changed source data");
        System.out.println("PASS: cancellation during folder scanning leaves output folders uncreated");
    }

    private static void checkOutputDirectoryPlanning(Path root) throws Exception {
        Path missingSource = root.resolve("missing-source");
        Path invalidOutput = missingSource.resolve("exports/archive.zip");
        boolean refused = false;
        try {
            new ArchiveService().compress(List.of(missingSource), invalidOutput, 6, null,
                    (step, steps, done, total, detail) -> {}, () -> false);
        } catch (IOException expected) {
            refused = true;
        }
        check(refused, "a missing source was not rejected before output-folder creation");
        check(!Files.exists(missingSource), "output-folder creation manufactured a missing source");

        Path source = Files.createDirectories(root.resolve("nested-output-source"));
        Files.writeString(source.resolve("notes.txt"), "Archive only the selected source contents.");
        Path output = source.resolve("new-output/nested/archive.zip");
        ArchiveService.Result result = new ArchiveService().compress(List.of(source), output, 6, null,
                (step, steps, done, total, detail) -> {}, () -> false);
        check(Files.isRegularFile(output), "nested output archive was not created");
        check(result.fileCount() == 1 && result.directoryCount() == 1,
                "new output folders were counted as selected source contents");
        try (ZipFile zip = new ZipFile(output.toFile())) {
            check(zip.getEntry("nested-output-source/notes.txt") != null, "selected source file was not archived");
            check(zip.size() == 2, "new output folders were included in the archive");
        }
    }

    private static void checkInputFileProtection(Path root) throws Exception {
        Path sourceDirectory = Files.createDirectories(root.resolve("alias-source"));
        Path source = sourceDirectory.resolve("original.txt");
        byte[] original = "Keep this original file intact.".getBytes(StandardCharsets.UTF_8);
        Files.write(source, original);
        checkOverwriteRefused(source, source, original);

        Path aliasDirectory = root.resolve("alias-directory");
        try {
            Files.createSymbolicLink(aliasDirectory, sourceDirectory);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            System.out.println("SKIP: symbolic-link alias test (link creation unavailable: "
                    + unavailable.getClass().getSimpleName() + ")");
            return;
        }
        Path alias = aliasDirectory.resolve("original.txt");
        checkOverwriteRefused(source, alias, original);
        checkOverwriteRefused(alias, source, original);
    }

    private static void checkOverwriteRefused(Path input, Path output, byte[] original) throws Exception {
        boolean refused = false;
        try {
            new ArchiveService().compress(List.of(input), output, 6, null,
                    (step, steps, done, total, detail) -> {}, () -> false);
        } catch (IllegalArgumentException expected) {
            refused = true;
        }
        check(refused, "compression did not reject an output referring to its input");
        check(java.util.Arrays.equals(Files.readAllBytes(input), original), "input was changed by a refused overwrite");
        check(java.util.Arrays.equals(Files.readAllBytes(output), original), "output alias no longer refers to the original data");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
