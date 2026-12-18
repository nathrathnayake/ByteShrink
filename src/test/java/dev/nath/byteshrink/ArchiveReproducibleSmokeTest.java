package dev.nath.byteshrink;

import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** Reproducibility, compatibility, packaged CLI, and original-file safety checks. */
public final class ArchiveReproducibleSmokeTest {
    private static final LocalDateTime FIXED_TIME = LocalDateTime.of(2000, 1, 1, 0, 0);
    private record State(boolean directory, long size, FileTime modified, String hash) {}
    private record Fixture(Path directory, List<Path> inputs) {}
    private record CliResult(String stdout, String stderr) {}
    @FunctionalInterface private interface Operation { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "reproducible-").toAbsolutePath();
        try {
            Fixture first = fixture(root.resolve("first"), false);
            Fixture second = fixture(root.resolve("second"), true);
            ArchiveService service = new ArchiveService();
            Map<String, State> firstBefore = snapshot(first.directory());
            Map<String, State> secondBefore = snapshot(second.directory());
            ArchiveService.Result a = service.compress(first.inputs(), root.resolve("first.zip"), 6, null, false, true, null, null);
            ArchiveService.Result b = service.compress(second.inputs(), root.resolve("second.zip"), 6, null, false, true, null, null);
            check(a.reproducible() && b.reproducible(), "Results lost reproducible mode");
            check(Arrays.equals(Files.readAllBytes(a.archive()), Files.readAllBytes(b.archive())),
                    "Equivalent sources with different traversal order and modification times produced different ZIP bytes");
            checkArchive(a.archive());
            check(new ArchiveSourceVerifier().verify(first.inputs(), a.archive(), null, null).matches(),
                    "Reproducible ZIP did not match its original bytes, types, and names");
            check(snapshot(first.directory()).equals(firstBefore) && snapshot(second.directory()).equals(secondBefore),
                    "Reproducible compression or verification changed originals");
            checkModesAndPreview(root, first);
            checkDefaults(root, first);
            checkCli(root, first);
            checkFailureSafety(root);
            System.out.println("PASS: reproducible ZIPs (identical bytes across timestamps, source order and JVM timezones, sorted entries, all modes, no-write preview, defaults, UI reports, CLI, and failure safety)");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static Fixture fixture(Path directory, boolean reverse) throws Exception {
        Files.createDirectory(directory);
        Path project = Files.createDirectory(directory.resolve("project"));
        for (String folder : reverse ? List.of("empty", "nested") : List.of("nested", "empty")) {
            Files.createDirectory(project.resolve(folder));
        }
        byte[] binary = new byte[2 * 64 * 1024 + 17];
        new Random(278).nextBytes(binary);
        Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("zeta.txt", bytes("Repeated input text.\n".repeat(1_000)));
        contents.put("alpha.txt", bytes("Alpha"));
        contents.put("résumé-雪.txt", bytes("Unicode contents: résumé 雪\n"));
        contents.put("nested/data.bin", binary);
        contents.put("nested/empty.bin", new byte[0]);
        List<String> names = new ArrayList<>(contents.keySet());
        if (reverse) Collections.reverse(names);
        for (String name : names) Files.write(project.resolve(name), contents.get(name));
        Path note = Files.writeString(directory.resolve("note.txt"), "Standalone note.");
        Path left = Files.createDirectory(directory.resolve("left"));
        Path right = Files.createDirectory(directory.resolve("right"));
        Path leftFile = Files.writeString(left.resolve("shared.txt"), "Left shared file.");
        Path rightFile = Files.writeString(right.resolve("shared.txt"), "Right shared file.");
        setTimes(directory, reverse ? "2030-07-08T09:10:12Z" : "2021-01-02T03:04:06Z");
        // Unique roots change selection order; duplicate roots keep their source-to-suffix mapping.
        List<Path> inputs = reverse
                ? List.of(note, project, project.resolve("nested/data.bin"), leftFile, rightFile)
                : List.of(project, project.resolve("nested/data.bin"), note, leftFile, rightFile);
        return new Fixture(directory, inputs);
    }

    private static void checkModesAndPreview(Path root, Fixture fixture) throws Exception {
        ArchiveService service = new ArchiveService();
        for (String mode : List.of("single", "compare", "target")) {
            boolean compare = mode.equals("compare");
            Long target = mode.equals("target") ? 1_000_000L : null;
            Path output = root.resolve(mode + ".zip");
            ArchiveService.Preview preview = service.preview(fixture.inputs(), output, 6, target, compare, true, null);
            check(preview.reproducible() && preview.compareLevels() == !mode.equals("single"), "Preview lost mode settings");
            List<String> names = preview.entries().stream().map(ArchiveService.PlannedEntry::entryName).toList();
            check(names.equals(names.stream().sorted().toList()), "Preview is not sorted by ZIP name");
            Map<String, State> before = snapshot(fixture.directory());
            ArchiveService.Result a = service.compress(fixture.inputs(), output, 6, target, compare, true, null, null);
            byte[] archive = Files.readAllBytes(output);
            check(snapshot(fixture.directory()).equals(before), "Compression changed original metadata");
            setTimes(fixture.directory(), "2040-11-12T13:14:16Z");
            before = snapshot(fixture.directory());
            ArchiveService.Result b = service.compress(fixture.inputs(), output, 6, target, compare, true, null, null);
            check(Arrays.equals(archive, Files.readAllBytes(output)) && a.trials().equals(b.trials()) && a.level() == b.level(),
                    "Rebuilding after source timestamp changes altered ZIP bytes or level selection");
            check(b.reproducible() && b.trials().size() == (mode.equals("single") ? 1 : 10) && b.targetMet(),
                    "Reproducible mode changed comparison or target behavior");
            check(snapshot(fixture.directory()).equals(before), "Rebuild changed source contents or metadata");
            checkArchive(output);
            check(new ArchiveSourceVerifier().verify(fixture.inputs(), output, null, null).matches(), "Rebuild failed byte comparison");
            Map<String, State> beforeUi = snapshot(root);
            SwingUtilities.invokeAndWait(() -> {
                ArchivePreviewPanel planned = new ArchivePreviewPanel(preview);
                ArchiveResultPanel result = new ArchiveResultPanel(b);
                check(hasLabel(planned, "Reproducible ZIP:") && hasLabel(result, "Reproducible ZIP:"), "UI reports omit reproducible mode");
                check(hasLabel(planned, "2000-01-01 00:00") && hasLabel(result, "2000-01-01 00:00"), "UI reports omit fixed timestamps");
                checkReadonly(component(planned, JTable.class));
                checkReadonly(component(result, JTable.class));
            });
            check(snapshot(root).equals(beforeUi), "Read-only mode reports changed files");
        }
        ArchiveService.Result impossible = service.compress(fixture.inputs(), root.resolve("impossible.zip"), 6, 1L, false, true, null, null);
        check(impossible.reproducible() && !impossible.targetMet() && impossible.trials().size() == 10, "Impossible target was misreported");
        Path previewOutput = root.resolve("new-output/nested/preview.zip");
        Map<String, State> beforePreview = snapshot(root);
        service.preview(fixture.inputs(), previewOutput, 6, null, false, true, null);
        check(snapshot(root).equals(beforePreview) && !Files.exists(previewOutput.getParent()), "Reproducible preview created or changed files");
    }

    private static void checkDefaults(Path root, Fixture fixture) throws Exception {
        Path note = fixture.directory().resolve("note.txt");
        Files.setLastModifiedTime(note, FileTime.from(Instant.parse("2021-06-07T08:09:10Z")));
        ArchiveService service = new ArchiveService();
        Path output = root.resolve("default.zip");
        var a = service.compress(List.of(note), output, 6, null, null, null);
        var b = service.compress(List.of(note), output, 6, null, false, null, null);
        check(!a.reproducible() && !b.reproducible(), "Legacy compression overload enabled fixed timestamps");
        check(!service.preview(List.of(note), output, 6, null, null).reproducible()
                && !service.preview(List.of(note), output, 6, null, false, null).reproducible(), "Legacy preview overload enabled the mode");
        try (ZipFile zip = new ZipFile(output.toFile())) {
            check(zip.getEntry("note.txt").getTimeLocal().getYear() == 2021, "Default compression no longer retains source timestamps");
        }
        var legacyResult = new ArchiveService.Result(output, 1, 2, 1, 0, 6, null, true);
        var legacyTrials = new ArchiveService.Result(output, 1, 2, 1, 0, 6, null, true, List.of(new ArchiveService.Trial(6, 2)));
        var legacyPreview = new ArchiveService.Preview(output, 1, 1, 0, 6, null, List.of());
        var legacyCompared = new ArchiveService.Preview(output, 1, 1, 0, 6, null, List.of(), true);
        check(!legacyResult.reproducible() && !legacyTrials.reproducible()
                && !legacyPreview.reproducible() && !legacyCompared.reproducible(), "Legacy result constructors changed defaults");
    }

    private static void checkCli(Path root, Fixture fixture) throws Exception {
        Path directory = Files.createDirectory(root.resolve("cli"));
        Map<String, State> before = snapshot(fixture.directory());
        byte[] baseline = null;
        int index = 0;
        for (String timezone : List.of("UTC", "Pacific/Auckland", "America/Los_Angeles")) {
            String destination = "timezone-" + index++ + ".zip";
            List<String> args = new ArrayList<>(List.of("--cli", "--reproducible", "--output", destination, "--level", "6"));
            args.addAll(fixture.inputs().stream().map(Path::toString).toList());
            CliResult result = runCli(directory, timezone, 0, args);
            check(result.stdout().contains("Reproducible ZIP:") && result.stdout().contains("2000-01-01 00:00"), "CLI omitted mode metadata");
            byte[] archive = Files.readAllBytes(directory.resolve(destination));
            if (baseline == null) baseline = archive;
            else check(Arrays.equals(baseline, archive), "ZIP bytes depend on the JVM timezone");
            checkArchive(directory.resolve(destination));
        }
        List<String> previewArgs = new ArrayList<>(List.of("--cli", "--dry-run", "--reproducible",
                "--output", "new/nested/preview.zip", "--compare"));
        previewArgs.addAll(fixture.inputs().stream().map(Path::toString).toList());
        CliResult planned = runCli(directory, "UTC", 0, previewArgs);
        check(planned.stdout().contains("Reproducible ZIP:") && !Files.exists(directory.resolve("new")), "CLI preview created folders or omitted mode");
        List<String> lines = planned.stdout().lines().toList();
        int header = lines.indexOf("TYPE\tSIZE_BYTES\tENTRY\tSOURCE");
        check(header >= 0, "CLI preview has no entry table");
        List<String> names = lines.subList(header + 1, lines.size()).stream().map(line -> line.split("\t", -1)[2]).toList();
        check(names.equals(names.stream().sorted().toList()), "CLI preview order does not match reproducible layout");
        List<String> compareArgs = new ArrayList<>(List.of("--cli", "--reproducible", "--compare", "--target-mb", "1", "--output", "compared.zip"));
        compareArgs.addAll(fixture.inputs().stream().map(Path::toString).toList());
        CliResult compared = runCli(directory, "UTC", 0, compareArgs);
        List<String> report = compared.stdout().lines().toList();
        int trials = report.indexOf("LEVEL\tZIP_BYTES\tSAVED_BYTES\tTARGET\tSELECTED");
        check(trials >= 0 && report.size() - trials - 1 == 10, "CLI did not report all ten reproducible candidates");
        checkArchive(directory.resolve("compared.zip"));
        check(snapshot(fixture.directory()).equals(before), "CLI mode or preview changed originals");

        Path literal = Files.writeString(directory.resolve("--reproducible"), "Literal flag filename.");
        Files.setLastModifiedTime(literal, FileTime.from(Instant.parse("2022-03-04T05:06:08Z")));
        CliResult ordinary = runCli(directory, "UTC", 0, List.of("--cli", "--output", "literal.zip", "--", "--reproducible"));
        check(!ordinary.stdout().contains("Reproducible ZIP:"), "Literal flag filename enabled the mode");
        try (ZipFile zip = new ZipFile(directory.resolve("literal.zip").toFile())) {
            check(zip.getEntry("--reproducible").getTimeLocal().getYear() == 2022, "Literal flag changed default timestamps");
        }
        runCli(directory, "UTC", 0, List.of("--cli", "--reproducible", "--output", "literal-fixed.zip", "--", "--reproducible"));
        checkArchive(directory.resolve("literal-fixed.zip"));
        byte[] previous = Files.readAllBytes(directory.resolve("literal.zip"));
        CliResult invalid = runCli(directory, "UTC", 1, List.of("--cli", "--reproducible=true", "--output", "literal.zip", "--", "--reproducible"));
        check(invalid.stderr().contains("Unknown option") && Arrays.equals(Files.readAllBytes(directory.resolve("literal.zip")), previous),
                "Invalid mode syntax replaced a destination");
        check(runCli(directory, "UTC", 0, List.of("--cli", "--reproducible", "--help")).stdout().contains("--reproducible"), "Help omits the mode");
    }

    private static void checkFailureSafety(Path root) throws Exception {
        byte[] original = new byte[3 * 64 * 1024];
        new Random(1234).nextBytes(original);
        byte[] previous = bytes("Keep the previous destination.");
        for (boolean existing : List.of(false, true)) {
            Path directory = Files.createDirectory(root.resolve("safety-" + existing));
            Path source = Files.write(directory.resolve("data.bin"), original);
            Path output = directory.resolve("archive.zip");
            if (existing) Files.write(output, previous);
            FileTime sourceTime = Files.getLastModifiedTime(source);
            FileTime outputTime = existing ? Files.getLastModifiedTime(output) : null;
            expect(CancellationException.class, () -> new ArchiveService().compress(List.of(source),
                    directory.resolve("new/nested/archive.zip"), 6, null, false, true, null, () -> true));
            check(!Files.exists(directory.resolve("new")), "Initial cancellation created output folders");
            boolean[] stop = { false };
            expect(CancellationException.class, () -> new ArchiveService().compress(List.of(source), output, 6, null, true, true,
                    (step, steps, done, total, detail) -> { if (done > 0) stop[0] = true; }, () -> stop[0]));
            check(stop[0], "Streaming cancellation did not run");
            check(Arrays.equals(Files.readAllBytes(source), original) && Files.getLastModifiedTime(source).equals(sourceTime),
                    "Cancellation changed an original");
            expect(IllegalArgumentException.class, () -> new ArchiveService().compress(List.of(source), source, 6, null, false, true, null, null));
            boolean[] edited = { false };
            expect(IOException.class, () -> new ArchiveService().compress(List.of(source), output, 6, null, false, true,
                    (step, steps, done, total, detail) -> {
                        if (detail.startsWith("Verified compression level ") && !edited[0]) {
                            edited[0] = true;
                            try { Files.write(source, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND); }
                            catch (IOException error) { throw new java.io.UncheckedIOException(error); }
                        }
                    }, null));
            check(edited[0] && Files.size(source) == original.length + 1, "Changed source was not detected or was overwritten");
            if (existing) check(Arrays.equals(Files.readAllBytes(output), previous) && Files.getLastModifiedTime(output).equals(outputTime),
                    "Failure replaced or touched an existing destination");
            else check(!Files.exists(output), "Failure published an incomplete archive");
            try (var paths = Files.list(directory)) {
                check(paths.noneMatch(path -> path.getFileName().toString().startsWith(".byteshrink-")), "Failure left temporary ZIPs");
            }
        }
    }

    private static void checkArchive(Path archive) throws Exception {
        new ArchiveInspector().inspect(archive, null, null);
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.stream().toList();
            List<String> names = entries.stream().map(java.util.zip.ZipEntry::getName).toList();
            check(names.equals(names.stream().sorted().toList()), "Stored entries are not in deterministic name order");
            for (var entry : entries) {
                check(entry.getTimeLocal().equals(FIXED_TIME), "Stored timestamp is not the fixed local ZIP time");
                check(entry.getExtra() == null || entry.getExtra().length == 0, "Reproducible ZIP contains unexpected timestamp extras");
            }
        }
    }

    private static CliResult runCli(Path directory, String timezone, int expected, List<String> args) throws Exception {
        Path out = Files.createTempFile(directory, "stdout-", ".log");
        Path err = Files.createTempFile(directory, "stderr-", ".log");
        try {
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Djava.awt.headless=true",
                    "-Duser.timezone=" + timezone, "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString()));
            command.addAll(args);
            Process process = new ProcessBuilder(command).directory(directory.toFile())
                    .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
                throw new AssertionError("Reproducible CLI did not finish");
            }
            CliResult result = new CliResult(Files.readString(out), Files.readString(err));
            check(process.exitValue() == expected, "Unexpected CLI status: " + result);
            return result;
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    private static void setTimes(Path directory, String instant) throws Exception {
        FileTime time = FileTime.from(Instant.parse(instant));
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.setLastModifiedTime(path, time);
        }
    }
    private static Map<String, State> snapshot(Path directory) throws Exception {
        Map<String, State> result = new LinkedHashMap<>();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted().toList()) {
                var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                String hash = attrs.isDirectory() ? "" : HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
                result.put(directory.relativize(path).toString(), new State(attrs.isDirectory(), attrs.size(), attrs.lastModifiedTime(), hash));
            }
        }
        return result;
    }
    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static void expect(Class<? extends Exception> type, Operation operation) throws Exception {
        try { operation.run(); throw new AssertionError("Expected " + type.getSimpleName()); }
        catch (Exception error) { if (!type.isInstance(error)) throw error; }
    }
    private static void checkReadonly(JTable table) {
        for (int row = 0; row < table.getRowCount(); row++) {
            for (int column = 0; column < table.getColumnCount(); column++) check(!table.isCellEditable(row, column), "Mode report is editable");
        }
    }
    private static boolean hasLabel(Component root, String text) {
        if (root instanceof JLabel label && label.getText() != null && label.getText().contains(text)) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (hasLabel(child, text)) return true;
        }
        return false;
    }
    private static <T extends Component> T component(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T found = component(child, type);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
