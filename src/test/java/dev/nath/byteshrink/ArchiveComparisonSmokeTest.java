package dev.nath.byteshrink;

import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;

/** Comparison service, report UI, and packaged CLI integration checks. */
public final class ArchiveComparisonSmokeTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "comparison-test-").toAbsolutePath();
        try {
            Path source = Files.createDirectories(root.resolve("source"));
            Path text = Files.writeString(source.resolve("text.txt"), "Compare verified lossless ZIP candidates.\n".repeat(2_000));
            byte[] binary = new byte[16_384];
            new Random(91).nextBytes(binary);
            Path random = Files.write(source.resolve("random.bin"), binary);
            Path empty = Files.createDirectories(source.resolve("empty-folder"));
            for (Path path : List.of(text, random, empty)) Files.setLastModifiedTime(path, FileTime.fromMillis(1_700_000_000_000L));
            List<Path> inputs = List.of(text, random, empty);
            byte[] originalText = Files.readAllBytes(text);
            FileTime textTime = Files.getLastModifiedTime(text);
            ArchiveService service = new ArchiveService();
            Path output = root.resolve("compared.zip");
            double[] lastProgress = { -1 };
            ArchiveService.Result compared = service.compress(inputs, output, 4, null, true,
                    (step, steps, done, total, detail) -> {
                        check(steps == 10 && done >= 0 && done <= total, "comparison progress has wrong bounds or attempt count");
                        double position = step + (double) done / Math.max(1, total);
                        check(position >= lastProgress[0] && position <= 10, "comparison progress is not monotonic");
                        lastProgress[0] = position;
                    }, null);
            check(lastProgress[0] == 10 && compared.targetBytes() == null && compared.targetMet(), "untargeted comparison reported the wrong outcome");
            checkTrials(compared);
            checkZip(compared.archive(), originalText, binary);
            ArchiveService.Result single = null;
            for (ArchiveService.Trial trial : compared.trials()) {
                Path manual = root.resolve("level-" + trial.level() + ".zip");
                ArchiveService.Result result = service.compress(inputs, manual, trial.level(), null,
                        (step, steps, done, total, detail) -> {}, null);
                check(result.trials().equals(List.of(new ArchiveService.Trial(trial.level(), Files.size(manual)))),
                        "single-level mode did not report exactly its own verified candidate");
                check(trial.archiveBytes() == Files.size(manual), "reported candidate size differs from an independent single-level ZIP");
                if (trial.level() == compared.level()) {
                    check(Arrays.equals(Files.readAllBytes(manual), Files.readAllBytes(output)), "saved ZIP differs from the selected candidate");
                }
                if (trial.level() == 6) single = result;
            }
            expectFailure(UnsupportedOperationException.class, () -> compared.trials().clear());
            checkPanel(compared);
            checkPanel(single);

            ArchiveService.Result target = service.compress(inputs, root.resolve("roomy.zip"), 6, 10_000_000L,
                    (step, steps, done, total, detail) -> {}, null);
            check(target.targetMet(), "roomy target was not met");
            checkTrials(target);
            checkPanel(target);
            ArchiveService.Result impossible = service.compress(inputs, root.resolve("tiny.zip"), 6, 1L, true,
                    (step, steps, done, total, detail) -> {}, null);
            check(!impossible.targetMet(), "impossible target was reported as met");
            checkTrials(impossible);
            checkPanel(impossible);
            long largest = compared.trials().stream().mapToLong(ArchiveService.Trial::archiveBytes).max().orElseThrow();
            check(largest > compared.archiveBytes(), "comparison fixture did not exercise different candidate sizes");
            long mixedTarget = compared.archiveBytes() + (largest - compared.archiveBytes()) / 2;
            ArchiveService.Result mixed = service.compress(inputs, root.resolve("mixed-target.zip"), 6, mixedTarget,
                    (step, steps, done, total, detail) -> {}, null);
            check(mixed.targetMet() && mixed.trials().stream().anyMatch(trial -> trial.archiveBytes() > mixedTarget)
                    && mixed.trials().stream().anyMatch(trial -> trial.archiveBytes() <= mixedTarget), "target report did not exercise mixed candidate outcomes");
            checkTrials(mixed);
            checkPanel(mixed);
            ArchiveService.Result ties = service.compress(List.of(empty), root.resolve("ties.zip"), 9, null, true,
                    (step, steps, done, total, detail) -> {}, null);
            checkTrials(ties);
            check(ties.trials().stream().filter(trial -> trial.archiveBytes() == ties.archiveBytes()).count() > 1,
                    "empty-folder comparison did not exercise equal-size candidates");
            check(ties.bytesSaved() < 0, "empty-folder report concealed ZIP overhead");
            checkPanel(ties);

            Path previewOutput = root.resolve("preview-only/nested/archive.zip");
            ArchiveService.Preview preview = service.preview(inputs, previewOutput, 4, null, true, null);
            check(preview.compareLevels() && preview.targetBytes() == null && !Files.exists(previewOutput.getParent()),
                    "comparison preview lost its mode or created output folders");
            check(!service.preview(inputs, previewOutput, 4, null, null).compareLevels(), "normal preview unexpectedly selected comparison mode");
            check(service.preview(inputs, previewOutput, 4, 1L, null).compareLevels(), "target preview did not imply comparison mode");
            SwingUtilities.invokeAndWait(() -> check(hasLabel(new ArchivePreviewPanel(preview), "Compression: levels 0–9"),
                    "desktop comparison preview showed a single-level run"));
            checkCli(root, inputs, originalText, binary, compared.inputBytes(), mixedTarget);
            checkAbortSafety(root);
            check(Arrays.equals(Files.readAllBytes(text), originalText) && Arrays.equals(Files.readAllBytes(random), binary)
                    && Files.getLastModifiedTime(text).equals(textTime), "comparison changed original input data or timestamps");
            checkNoTemporaryFiles(root);
            System.out.println("PASS: level comparison (independent size checks for all ten levels, smallest/tie selection, target reports, immutable trials, no-write preview, read-only UI, CLI, cancellation, and source-change safety)");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkTrials(ArchiveService.Result result) throws Exception {
        check(result.trials().size() == 10, "comparison did not report exactly ten verified trials");
        for (int i = 0; i < 10; i++) {
            check(result.trials().get(i).level() == i && result.trials().get(i).archiveBytes() > 0, "trial levels or sizes are wrong");
        }
        ArchiveService.Trial best = result.trials().stream().min(Comparator.comparingLong(ArchiveService.Trial::archiveBytes)
                .thenComparingInt(ArchiveService.Trial::level)).orElseThrow();
        check(best.level() == result.level() && best.archiveBytes() == result.archiveBytes()
                && Files.size(result.archive()) == result.archiveBytes(), "comparison did not save the smallest ZIP or broke tie ordering");
    }

    private static void checkPanel(ArchiveService.Result result) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JTable table = findTable(new ArchiveResultPanel(result));
            check(table != null && table.getRowCount() == result.trials().size() && table.getColumnCount() == 5, "report table omitted candidate data");
            check(table.getColumnClass(0) == Integer.class && table.getColumnClass(1) == Long.class
                    && table.getColumnClass(4) == Boolean.class, "report column types are wrong");
            int selected = 0;
            for (int row = 0; row < table.getRowCount(); row++) {
                ArchiveService.Trial trial = result.trials().get(row);
                check(table.getValueAt(row, 0).equals(trial.level()) && table.getValueAt(row, 1).equals(trial.archiveBytes())
                        && table.getValueAt(row, 2).equals(result.inputBytes() - trial.archiveBytes()), "report table misstated candidate sizes or savings");
                String target = result.targetBytes() == null ? "Not set" : trial.archiveBytes() <= result.targetBytes() ? "Met" : "Over";
                check(table.getValueAt(row, 3).equals(target), "report target status is wrong");
                if ((Boolean) table.getValueAt(row, 4)) {
                    selected++;
                    check(trial.level() == result.level(), "report marked the wrong candidate as saved");
                }
                for (int column = 0; column < 5; column++) check(!table.isCellEditable(row, column), "report allows editing verified results");
            }
            check(selected == 1, "report must identify exactly one saved ZIP");
            table.getRowSorter().toggleSortOrder(1);
            long previous = -1;
            for (int row = 0; row < table.getRowCount(); row++) {
                long size = (Long) table.getValueAt(row, 1);
                check(size >= previous, "report ZIP sizes do not sort numerically");
                previous = size;
            }
        });
    }

    private static JTable findTable(Container parent) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JTable table) return table;
            if (child instanceof Container nested) {
                JTable found = findTable(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasLabel(Container parent, String prefix) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JLabel label && label.getText() != null && label.getText().startsWith(prefix)) return true;
            if (child instanceof Container nested && hasLabel(nested, prefix)) return true;
        }
        return false;
    }

    private static void checkCli(Path root, List<Path> inputs, byte[] text, byte[] binary, long inputBytes, long mixedTarget) throws Exception {
        Path output = root.resolve("cli-compared.zip");
        List<String> arguments = new ArrayList<>(List.of("--compare", "--output", output.toString(), "--level", "4"));
        for (Path input : inputs) arguments.add(input.toString());
        CliResult comparison = runCli(root, arguments);
        check(comparison.code() == 0, "comparison CLI failed: " + comparison.output());
        checkCliReport(comparison.output(), output, inputBytes, null);
        checkZip(output, text, binary);
        Path targetOutput = root.resolve("cli-target.zip");
        arguments = new ArrayList<>(List.of("--output", targetOutput.toString(), "--target-mb", "0.000001"));
        for (Path input : inputs) arguments.add(input.toString());
        CliResult target = runCli(root, arguments);
        check(target.code() == 0 && target.output().contains("Requested maximum was not achievable losslessly."), "CLI target outcome is wrong");
        checkCliReport(target.output(), targetOutput, inputBytes, 1L);
        checkZip(targetOutput, text, binary);
        Path mixedOutput = root.resolve("cli-mixed.zip");
        arguments = new ArrayList<>(List.of("--output", mixedOutput.toString(), "--target-mb",
                java.math.BigDecimal.valueOf(mixedTarget, 6).toPlainString()));
        for (Path input : inputs) arguments.add(input.toString());
        CliResult mixed = runCli(root, arguments);
        check(mixed.code() == 0, "mixed-target CLI failed: " + mixed.output());
        checkCliReport(mixed.output(), mixedOutput, inputBytes, mixedTarget);
        checkZip(mixedOutput, text, binary);

        Path existing = Files.writeString(root.resolve("preview-existing.zip"), "Preserve this destination.");
        FileTime originalTime = Files.getLastModifiedTime(existing);
        Path missing = root.resolve("cli-preview/nested/archive.zip");
        for (Path destination : List.of(existing, missing)) {
            arguments = new ArrayList<>(List.of("--compare", "--dry-run", "--output", destination.toString()));
            for (Path input : inputs) arguments.add(input.toString());
            CliResult preview = runCli(root, arguments);
            check(preview.code() == 0 && preview.output().contains("ZIP levels: 0–9 | Keep smallest verified ZIP")
                    && !preview.output().contains("LEVEL\tZIP_BYTES") && !preview.output().contains("Created and verified"),
                    "comparison dry run compressed data or lost its mode");
        }
        check(!Files.exists(root.resolve("cli-preview")) && Files.readString(existing).equals("Preserve this destination.")
                && Files.getLastModifiedTime(existing).equals(originalTime), "comparison preview changed output files or folders");
        CliResult help = runCli(root, List.of("--compare", "--help"));
        check(help.code() == 0 && help.output().contains("--compare"), "comparison help is missing");
        for (List<String> invalid : List.of(
                List.of("--compare", "--output", missing.toString(), "--level", "10", inputs.get(0).toString()),
                List.of("--compare", "--output", inputs.get(0).toString(), inputs.get(0).toString()),
                List.of("--compare", "--output", missing.toString(), "--target-mb", "0", inputs.get(0).toString()),
                List.of("--compare", "--output", missing.toString()), List.of("--compare", "--output"))) {
            check(runCli(root, invalid).code() == 1, "comparison accepted invalid options or an input overwrite");
        }
        check(!Files.exists(root.resolve("cli-preview")), "invalid comparison arguments created output folders");
        Path literal = Files.createDirectories(root.resolve("literal-compare"));
        Files.writeString(literal.resolve("--compare"), "Literal comparison flag filename.");
        CliResult normal = runCli(literal, List.of("--output", "archive.zip", "--", "--compare"));
        check(normal.code() == 0 && !normal.output().contains("LEVEL\tZIP_BYTES"), "--compare after -- activated comparison mode");
        try (ZipFile zip = new ZipFile(literal.resolve("archive.zip").toFile()); var input = zip.getInputStream(zip.getEntry("--compare"))) {
            check(new String(input.readAllBytes(), StandardCharsets.UTF_8).equals("Literal comparison flag filename."), "literal flag contents did not round-trip");
        }
    }

    private static void checkCliReport(String output, Path archive, long inputBytes, Long targetBytes) throws Exception {
        List<String> lines = output.lines().toList();
        int header = lines.indexOf("LEVEL\tZIP_BYTES\tSAVED_BYTES\tTARGET\tSELECTED");
        check(header >= 0 && lines.size() - header - 1 == 10, "CLI did not report exactly ten candidate rows");
        long smallest = Long.MAX_VALUE;
        long selectedBytes = -1;
        int firstBest = -1;
        int selectedLevel = -1;
        int selectedCount = 0;
        for (int i = 0; i < 10; i++) {
            String[] fields = lines.get(header + 1 + i).split("\t", -1);
            check(fields.length == 5 && Integer.parseInt(fields[0]) == i, "CLI candidate columns or order are wrong");
            long bytes = Long.parseLong(fields[1]);
            String target = targetBytes == null ? "n/a" : bytes <= targetBytes ? "met" : "over";
            check(bytes > 0 && Long.parseLong(fields[2]) == inputBytes - bytes && fields[3].equals(target), "CLI candidate sizes, savings, or target status are wrong");
            if (bytes < smallest) { smallest = bytes; firstBest = i; }
            if (fields[4].equals("yes")) { selectedCount++; selectedBytes = bytes; selectedLevel = i; }
            else check(fields[4].equals("no"), "CLI selected marker is invalid");
        }
        check(selectedCount == 1 && selectedLevel == firstBest && selectedBytes == smallest && Files.size(archive) == smallest
                && output.contains("Compression level: " + selectedLevel), "CLI report does not identify the ZIP actually saved");
    }

    private static void checkAbortSafety(Path root) throws Exception {
        for (boolean changeSource : List.of(false, true)) {
            Path directory = Files.createDirectories(root.resolve("abort-" + changeSource));
            Path input = Files.writeString(directory.resolve("input.txt"), "Original source data.\n".repeat(1_000));
            Path output = Files.writeString(directory.resolve("protected.zip"), "Previous destination.");
            byte[] original = Files.readAllBytes(input);
            FileTime outputTime = Files.getLastModifiedTime(output);
            AtomicBoolean stop = new AtomicBoolean();
            expectFailure(changeSource ? IOException.class : CancellationException.class,
                    () -> new ArchiveService().compress(List.of(input), output, 6, null, true,
                            (step, steps, done, total, detail) -> {
                                if (step == 1 && detail.startsWith("Verified compression level ") && stop.compareAndSet(false, true) && changeSource) {
                                    try { Files.write(input, new byte[] { 1 }, StandardOpenOption.APPEND); }
                                    catch (IOException error) { throw new java.io.UncheckedIOException(error); }
                                }
                            }, () -> !changeSource && stop.get()));
            check(stop.get() && Files.readString(output).equals("Previous destination.") && Files.getLastModifiedTime(output).equals(outputTime),
                    "aborted comparison replaced an existing destination");
            byte[] expected = changeSource ? Arrays.copyOf(original, original.length + 1) : original;
            if (changeSource) expected[expected.length - 1] = 1;
            check(Arrays.equals(Files.readAllBytes(input), expected), "aborted comparison changed source data");
            checkNoTemporaryFiles(directory);
        }
        Path missing = root.resolve("pre-cancel/nested/archive.zip");
        expectFailure(CancellationException.class, () -> new ArchiveService().compress(List.of(root.resolve("source/text.txt")), missing,
                6, null, true, (step, steps, done, total, detail) -> {}, () -> true));
        check(!Files.exists(root.resolve("pre-cancel")), "pre-cancelled comparison created output folders");
    }

    private static void checkZip(Path archive, byte[] text, byte[] binary) throws Exception {
        ArchiveInspector.Result inspected = new ArchiveInspector().inspect(archive, null, null);
        check(inspected.fileCount() == 2 && inspected.directoryCount() == 1, "comparison ZIP lost files or folders");
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            for (String name : List.of("text.txt", "random.bin")) {
                try (var input = zip.getInputStream(zip.getEntry(name))) {
                    check(Arrays.equals(input.readAllBytes(), name.equals("text.txt") ? text : binary), "comparison ZIP changed source bytes");
                }
            }
            check(zip.getEntry("empty-folder/") != null, "comparison ZIP omitted an empty folder");
        }
    }

    private static void checkNoTemporaryFiles(Path directory) throws Exception {
        try (var paths = Files.walk(directory)) {
            check(paths.noneMatch(path -> path.getFileName().toString().startsWith(".byteshrink-")), "comparison left temporary candidates");
        }
    }

    private record CliResult(int code, String output) {}

    private static CliResult runCli(Path directory, List<String> arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(), "--cli"));
        command.addAll(arguments);
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Comparison CLI did not finish");
        }
        try (var input = process.getInputStream()) {
            return new CliResult(process.exitValue(), new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @FunctionalInterface private interface CheckedAction { void run() throws Exception; }

    private static void expectFailure(Class<? extends Exception> type, CheckedAction action) throws Exception {
        try { action.run(); }
        catch (Exception error) {
            check(type.isInstance(error), "unexpected failure type: " + error);
            return;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
