package dev.nath.byteshrink;

import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Headless checks for desktop input removal and command-line behavior. */
public final class ArchiveMateAppSmokeTest {
    private static final List<Path> INPUTS = List.of(
            Path.of("one.txt"), Path.of("two.txt"), Path.of("three.txt"),
            Path.of("four.txt"), Path.of("five.txt"));

    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            checkRemoval(new int[] {}, INPUTS);
            checkRemoval(new int[] { 2 }, List.of(INPUTS.get(0), INPUTS.get(1), INPUTS.get(3), INPUTS.get(4)));
            checkRemoval(new int[] { 0, 1 }, List.of(INPUTS.get(2), INPUTS.get(3), INPUTS.get(4)));
            checkRemoval(new int[] { 4, 1 }, List.of(INPUTS.get(0), INPUTS.get(2), INPUTS.get(3)));
            checkRemoval(new int[] { 0, 1, 2, 3, 4 }, List.of());
        });
        System.out.println("PASS: desktop input removal (empty, single, adjacent, separated, and all selections)");
        checkCliHelp("--help");
        checkCliHelp("-h");
        checkCliHelp("--cli", "--help");
        checkCliHelp("--cli", "-h");
        checkCliHelp("--cli", "--level", "6", "--help");
        checkCliHelp("--cli", "--level", "6", "-h");
        System.out.println("PASS: CLI help (long and short flags, with and without --cli, and after options)");
        checkCliEndOfOptions();
        System.out.println("PASS: CLI -- separator preserves option-like input filenames and contents");
        checkCliMissingValues();
        System.out.println("PASS: CLI missing option values produce specific errors without creating files");
        checkCliUnknownOptions();
        System.out.println("PASS: CLI rejects unknown options without changing inputs, existing archives, or output folders");
        checkUnsupportedLaunchArguments();
        System.out.println("PASS: unsupported launch arguments return usage status without opening the desktop or changing files");
        checkTargetSizes();
        System.out.println("PASS: shared target-size parsing preserves byte rounding and rejects invalid ranges and extreme exponents");
        checkCliTargetSizes();
        System.out.println("PASS: target-size CLI validation runs with a bounded heap, preserves existing files, and round-trips valid input");
        checkCliFilenameDisplay();
        checkCliQuiet();
        System.out.println("PASS: CLI quiet mode preserves summaries, ZIP bytes, errors, literal filenames, and original-file safety");
        checkCliErrorDisplay();
        System.out.println("PASS: CLI errors escape controls without changing exit statuses, existing escapes, originals, or archives");
    }

    private static void checkCliErrorDisplay() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-errors-").toAbsolutePath();
        String value = "bad\\value\tline\nreturn\resc\u001B\u007F\u0085";
        String displayed = "bad\\value\\u0009line\\u000Areturn\\u000Desc\\u001B\\u007F\\u0085";
        String displayedEntry = "bad\\\\value\\u0009line\\u000Areturn\\u000Desc\\u001B\\u007F\\u0085";
        byte[] original = "Preserve this original and both ZIP fixtures.".getBytes(StandardCharsets.UTF_8);
        try {
            Path source = Files.write(directory.resolve("notes.txt"), original);
            Path archive = directory.resolve("existing.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry("notes.txt"));
                zip.write(original);
                zip.closeEntry();
            }
            Path conflicting = directory.resolve("conflicting.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(conflicting))) {
                for (String suffix : List.of("", "/")) {
                    zip.putNextEntry(new ZipEntry(value + suffix));
                    zip.closeEntry();
                }
            }
            byte[] archiveBefore = Files.readAllBytes(archive);
            byte[] conflictingBefore = Files.readAllBytes(conflicting);
            var sourceTime = Files.getLastModifiedTime(source);
            var archiveTime = Files.getLastModifiedTime(archive);
            var conflictingTime = Files.getLastModifiedTime(conflicting);
            checkCliError(runCapturedCli(directory, "--cli", "--quiet", "--output", "existing.zip", "--level", value, "notes.txt"),
                    1, "For input string: \"" + displayed + "\"");
            checkCliError(runCapturedCli(directory, "--cli", "--quiet", "--output", "existing.zip", "notes.txt", "--" + value),
                    1, "Unknown option: --" + displayed + ". Use -- before input paths that begin with '-'.");
            checkCliError(runCapturedCli(directory, "--verify", "existing.zip", "--bad\tline\nreturn\resc\u001B"),
                    2, "Unknown verification option: --bad\\u0009line\\u000Areturn\\u000Desc\\u001B. Use -- before literal paths.");
            // The verifier already escapes ZIP labels; diagnostics must not escape them a second time.
            checkCliError(runCapturedCli(directory, "--verify", "conflicting.zip", "notes.txt"),
                    1, "ZIP has conflicting file/folder paths: " + displayedEntry + "/");
            if (java.io.File.separatorChar != '\\') {
                String missing = value + ".zip";
                String displayedPath = directory + java.io.File.separator + displayed + ".zip";
                for (boolean dryRun : List.of(false, true)) {
                    for (String destination : List.of("existing.zip", "new-output/nested/archive.zip")) {
                        List<String> arguments = new ArrayList<>(List.of("--cli", "--quiet", "--output", destination));
                        if (dryRun) arguments.add("--dry-run");
                        arguments.addAll(List.of("--", missing));
                        checkCliError(runCapturedCli(directory, arguments.toArray(String[]::new)),
                                1, "Input no longer exists: " + displayedPath);
                    }
                }
                checkCliError(runCapturedCli(directory, "--inspect", missing),
                        1, "ZIP archive is not a regular file: " + displayedPath);
                checkCliError(runCapturedCli(directory, "--verify", missing, "notes.txt"), 1, displayedPath);
                checkCliError(runCapturedCli(directory, "--verify", "existing.zip", missing),
                        1, "Input no longer exists: " + displayedPath);
            }
            if (!Arrays.equals(Files.readAllBytes(source), original) || !Files.getLastModifiedTime(source).equals(sourceTime)
                    || !Arrays.equals(Files.readAllBytes(archive), archiveBefore) || !Files.getLastModifiedTime(archive).equals(archiveTime)
                    || !Arrays.equals(Files.readAllBytes(conflicting), conflictingBefore)
                    || !Files.getLastModifiedTime(conflicting).equals(conflictingTime)) {
                throw new AssertionError("Error formatting changed originals or existing archives");
            }
            try (var files = Files.list(directory)) {
                if (!files.map(path -> path.getFileName().toString()).sorted().toList()
                        .equals(List.of("conflicting.zip", "existing.zip", "notes.txt"))) {
                    throw new AssertionError("Failed CLI commands created output folders or temporary files");
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkCliError(CliOutput result, int status, String message) {
        String diagnostic = result.stderr().lines().filter(line -> line.startsWith("ByteShrink: ")).findFirst().orElse("");
        if (result.status() != status || !result.stdout().isEmpty() || !diagnostic.equals("ByteShrink: " + message)
                || result.stderr().chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r')) {
            throw new AssertionError("CLI diagnostic did not preserve its status and single-line message: " + result);
        }
    }

    private static void checkCliQuiet() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-quiet-").toAbsolutePath();
        byte[] original = new byte[8192];
        for (int i = 0; i < original.length; i++) original[i] = (byte) (i * 31 + i / 7);
        byte[] literal = "Literal --quiet input".getBytes(StandardCharsets.UTF_8);
        String previous = "Keep this previous destination intact.";
        try {
            Path source = Files.write(directory.resolve("notes.bin"), original);
            Path existing = Files.writeString(directory.resolve("existing.zip"), previous);
            Path literalSource = Files.write(directory.resolve("--quiet"), literal);
            var sourceTime = Files.getLastModifiedTime(source);
            var existingTime = Files.getLastModifiedTime(existing);
            var literalTime = Files.getLastModifiedTime(literalSource);
            Path archive = directory.resolve("archive.zip");
            for (List<String> options : List.of(List.<String>of(), List.of("--compare"),
                    List.of("--target-mb", "0.0000019"), List.of("--reproducible", "--compare"))) {
                List<String> arguments = new ArrayList<>(List.of("--cli", "--output", "archive.zip", "--level", "6"));
                arguments.addAll(options);
                arguments.add("notes.bin");
                CliOutput normal = runCapturedCli(directory, arguments.toArray(String[]::new));
                if (normal.status() != 0) throw new AssertionError("Normal compression failed: " + normal);
                byte[] normalZip = Files.readAllBytes(archive);
                arguments.add("--quiet");
                CliOutput quiet = runCapturedCli(directory, arguments.toArray(String[]::new));
                if (quiet.status() != 0 || !quiet.stderr().isEmpty() || !normal.stderr().contains("%")
                        || !quiet.stdout().equals(normal.stdout()) || !quiet.stdout().contains("Created and verified ")
                        || !quiet.stdout().contains("Compression level: ")
                        || !Arrays.equals(Files.readAllBytes(archive), normalZip)) {
                    throw new AssertionError("Quiet mode changed ZIP bytes or reports for " + options + ": " + quiet);
                }
                if (!options.isEmpty() && quiet.stdout().lines().filter(line -> line.matches("[0-9]\\t.*")).count() != 10) {
                    throw new AssertionError("Quiet mode omitted comparison rows: " + quiet.stdout());
                }
                try (ZipFile zip = new ZipFile(archive.toFile())) {
                    var entry = zip.getEntry("notes.bin");
                    if (zip.size() != 1 || entry == null) throw new AssertionError("Quiet ZIP entry is missing");
                    try (var input = zip.getInputStream(entry)) {
                        if (!Arrays.equals(input.readAllBytes(), original)) throw new AssertionError("Quiet ZIP changed source bytes");
                    }
                }
            }
            CliOutput preview = runCapturedCli(directory, "--cli", "--quiet", "--dry-run", "--compare", "--reproducible",
                    "--output", "preview/nested/archive.zip", "notes.bin");
            if (preview.status() != 0 || !preview.stderr().isEmpty() || !preview.stdout().contains("Dry run:")
                    || !preview.stdout().contains(ArchiveText.REPRODUCIBLE_LAYOUT) || Files.exists(directory.resolve("preview"))) {
                throw new AssertionError("Quiet preview lost its report or created output: " + preview);
            }
            for (List<String> invalid : List.of(List.of("--unknown"), List.of("--level", "10"), List.of("missing.bin"))) {
                for (String destination : List.of("existing.zip", "new-output/nested/archive.zip")) {
                    List<String> arguments = new ArrayList<>(List.of("--cli", "--quiet", "--output", destination, "notes.bin"));
                    arguments.addAll(invalid);
                    CliOutput error = runCapturedCli(directory, arguments.toArray(String[]::new));
                    if (error.status() != 1 || !error.stdout().isEmpty() || !error.stderr().startsWith("ByteShrink: ")) {
                        throw new AssertionError("Quiet mode hid an error or reported completion: " + error);
                    }
                }
            }
            CliOutput unsafe = runCapturedCli(directory, "--cli", "--quiet", "--output", "notes.bin", "notes.bin");
            if (unsafe.status() != 1 || !unsafe.stdout().isEmpty() || !unsafe.stderr().startsWith("ByteShrink: ")) {
                throw new AssertionError("Quiet mode did not reject overwriting an original: " + unsafe);
            }
            for (boolean quiet : List.of(false, true)) {
                List<String> arguments = new ArrayList<>(List.of("--cli"));
                if (quiet) arguments.add("--quiet");
                arguments.addAll(List.of("--output", "literal.zip", "--", "--quiet"));
                CliOutput result = runCapturedCli(directory, arguments.toArray(String[]::new));
                if (result.status() != 0 || (quiet ? !result.stderr().isEmpty() : !result.stderr().contains("%"))) {
                    throw new AssertionError("Literal --quiet changed progress behavior: " + result);
                }
                try (ZipFile zip = new ZipFile(directory.resolve("literal.zip").toFile())) {
                    var entry = zip.getEntry("--quiet");
                    if (zip.size() != 1 || entry == null) throw new AssertionError("Literal --quiet entry is missing");
                    try (var input = zip.getInputStream(entry)) {
                        if (!Arrays.equals(input.readAllBytes(), literal)) throw new AssertionError("Literal --quiet contents changed");
                    }
                }
            }
            if (!Arrays.equals(Files.readAllBytes(source), original) || !Files.getLastModifiedTime(source).equals(sourceTime)
                    || !Files.readString(existing).equals(previous) || !Files.getLastModifiedTime(existing).equals(existingTime)
                    || !Arrays.equals(Files.readAllBytes(literalSource), literal)
                    || !Files.getLastModifiedTime(literalSource).equals(literalTime)) {
                throw new AssertionError("Quiet commands changed an original or unrelated destination");
            }
            try (var files = Files.list(directory)) {
                if (!files.map(path -> path.getFileName().toString()).sorted().toList()
                        .equals(List.of("--quiet", "archive.zip", "existing.zip", "literal.zip", "notes.bin"))) {
                    throw new AssertionError("Quiet commands created output folders or left temporary files");
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private record CliOutput(int status, String stdout, String stderr) {}

    private static CliOutput runCapturedCli(Path directory, String... arguments) throws Exception {
        Path stdout = Files.createTempFile(directory, "stdout-", ".log");
        Path stderr = Files.createTempFile(directory, "stderr-", ".log");
        try {
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString()));
            command.addAll(List.of(arguments));
            Process process = new ProcessBuilder(command).directory(directory.toFile())
                    .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
                throw new AssertionError("Captured CLI command did not finish: " + Arrays.toString(arguments));
            }
            return new CliOutput(process.exitValue(), Files.readString(stdout), Files.readString(stderr));
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
        }
    }

    private static void checkCliFilenameDisplay() throws Exception {
        if (java.io.File.separatorChar == '\\') {
            System.out.println("SKIP: control-character filename checks require a Unix filesystem");
            return;
        }
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-display-").toAbsolutePath();
        String inputName = "notes\\draft\tline\nreturn\resc\u001B.txt";
        String archiveName = "backup\\copy\tline\nreturn\resc\u001B.zip";
        String displayedInput = "notes\\\\draft\\u0009line\\u000Areturn\\u000Desc\\u001B.txt";
        String displayedArchive = "backup\\\\copy\\u0009line\\u000Areturn\\u000Desc\\u001B.zip";
        byte[] original = { 0, 1, 9, 10, 13, 27, 65, (byte) 0xFF };
        try {
            Path source = Files.write(directory.resolve(inputName), original);
            Path archive = directory.resolve(archiveName);
            var sourceTime = Files.getLastModifiedTime(source);
            for (boolean inspect : List.of(false, true)) {
                byte[] archiveBefore = inspect ? Files.readAllBytes(archive) : null;
                var archiveTime = inspect ? Files.getLastModifiedTime(archive) : null;
                List<String> command = new ArrayList<>(List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString()));
                command.addAll(inspect ? List.of("--inspect", archiveName)
                        : List.of("--cli", "--output", archiveName, "--level", "6", inputName));
                Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor();
                    throw new AssertionError("CLI filename-display check did not finish");
                }
                String stdout;
                String stderr;
                try (var out = process.getInputStream(); var err = process.getErrorStream()) {
                    stdout = new String(out.readAllBytes(), StandardCharsets.UTF_8);
                    stderr = new String(err.readAllBytes(), StandardCharsets.UTF_8);
                }
                if (process.exitValue() != 0) throw new AssertionError("CLI rejected a literal filename: " + stdout + stderr);
                String expectedSummary = (inspect ? "Verified ZIP: " : "Created and verified ")
                        + directory + java.io.File.separator + displayedArchive;
                if (!stdout.lines().findFirst().orElse("").equals(expectedSummary) || stdout.lines().count() != 4
                        || stdout.indexOf('\u001B') >= 0) {
                    throw new AssertionError("CLI archive summary did not escape its path: " + stdout);
                }
                String expectedProgress = inspect ? displayedInput.replace("\\\\", "_") : displayedInput;
                if (!stderr.contains(expectedProgress) || stderr.replace("\r", "").lines().count() != 1
                        || stderr.indexOf('\t') >= 0 || stderr.indexOf('\u001B') >= 0) {
                    throw new AssertionError("CLI progress did not escape its filename: " + stderr);
                }
                if (!Arrays.equals(Files.readAllBytes(source), original) || !Files.getLastModifiedTime(source).equals(sourceTime)) {
                    throw new AssertionError("CLI display formatting changed the source");
                }
                if (inspect && (!Arrays.equals(Files.readAllBytes(archive), archiveBefore)
                        || !Files.getLastModifiedTime(archive).equals(archiveTime))) {
                    throw new AssertionError("CLI inspection changed the archive");
                }
                try (var files = Files.list(directory)) {
                    if (files.count() != 2) throw new AssertionError("CLI display formatting renamed or extracted files");
                }
            }
            try (ZipFile zip = new ZipFile(directory.resolve(archiveName).toFile())) {
                var entry = zip.getEntry(inputName.replace('\\', '_'));
                if (zip.size() != 1 || entry == null) throw new AssertionError("Display escaping changed the stored entry name");
                try (var input = zip.getInputStream(entry)) {
                    if (!Arrays.equals(input.readAllBytes(), original)) throw new AssertionError("ZIP contents did not round-trip");
                }
            }
            System.out.println("PASS: CLI progress and archive summaries escape control characters and backslashes without changing files or ZIP contents");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkTargetSizes() {
        List<String> values = List.of("25", "0.5", "1e3", "1e-6", "0.0000019", "1.23456789",
                "9223372036854.775807", "9223372036854.7758079", "9.223372036854775807E12");
        List<Long> expected = List.of(25_000_000L, 500_000L, 1_000_000_000L, 1L, 1L, 1_234_567L,
                Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
        for (int i = 0; i < values.size(); i++) {
            if (ArchiveMateApp.parseTargetBytes(values.get(i)) != expected.get(i)) {
                throw new AssertionError("Incorrect byte target for " + values.get(i));
            }
        }
        for (String value : List.of("", "abc", "NaN", "Infinity", "0", "-1", "0.0000009",
                "9223372036854.775808", "1e1000000000", "1e-1000000000", "1e2147483647",
                "1e-2147483647", "1e2147483648")) {
            try {
                ArchiveMateApp.parseTargetBytes(value);
                throw new AssertionError("Invalid target was accepted: " + value);
            } catch (IllegalArgumentException expectedError) {
                if (!expectedError.getMessage().contains("target size in MB")) {
                    throw new AssertionError("Target validation did not explain the error: " + value, expectedError);
                }
            }
        }
    }

    private static void checkCliTargetSizes() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-target-").toAbsolutePath();
        String originalInput = "Keep this target-size test source intact.";
        String originalArchive = "Keep the previous destination intact.";
        try {
            Path source = Files.writeString(directory.resolve("notes.txt"), originalInput);
            Path existing = Files.writeString(directory.resolve("existing.zip"), originalArchive);
            var sourceTime = Files.getLastModifiedTime(source);
            var archiveTime = Files.getLastModifiedTime(existing);
            for (String value : List.of("NaN", "0", "-1", "0.0000009", "9223372036854.775808",
                    "1e1000000000", "1e-1000000000", "1e2147483647", "1e-2147483647")) {
                for (String destination : List.of("existing.zip", "new-output/nested/archive.zip")) {
                    for (boolean dryRun : List.of(false, true)) {
                        String output = runTargetCli(directory, value, destination, dryRun, 1);
                        if (!output.contains("target size in MB") || output.contains("OutOfMemoryError")) {
                            throw new AssertionError("Invalid target did not produce a useful error: " + output);
                        }
                        if (!Files.readString(source).equals(originalInput) || !Files.getLastModifiedTime(source).equals(sourceTime)
                                || !Files.readString(existing).equals(originalArchive)
                                || !Files.getLastModifiedTime(existing).equals(archiveTime)) {
                            throw new AssertionError("Invalid target modified an input or existing destination");
                        }
                        try (var files = Files.list(directory)) {
                            if (files.count() != 2) throw new AssertionError("Invalid target created output folders or temporary files");
                        }
                    }
                }
            }
            for (String value : List.of("1.23456789", "9223372036854.7758079")) {
                long expected = value.startsWith("1.") ? 1_234_567L : Long.MAX_VALUE;
                String output = runTargetCli(directory, value, "new-output/nested/archive.zip", true, 0);
                if (!output.contains("Target bytes: " + expected + " (best effort)")) {
                    throw new AssertionError("Preview changed target rounding: " + output);
                }
            }
            try (var files = Files.list(directory)) {
                if (files.count() != 2) throw new AssertionError("Valid target preview created files or folders");
            }
            String output = runTargetCli(directory, "0.0000019", "verified.zip", false, 0);
            if (!output.contains("Created and verified") || !output.contains("Requested maximum was not achievable losslessly.")) {
                throw new AssertionError("Valid one-byte target did not complete safely: " + output);
            }
            try (ZipFile zip = new ZipFile(directory.resolve("verified.zip").toFile())) {
                var entry = zip.getEntry("notes.txt");
                if (zip.size() != 1 || entry == null) throw new AssertionError("Target-size ZIP has incorrect entries");
                try (var input = zip.getInputStream(entry)) {
                    if (!Arrays.equals(input.readAllBytes(), originalInput.getBytes(StandardCharsets.UTF_8))) {
                        throw new AssertionError("Target-size ZIP did not round-trip source bytes");
                    }
                }
            }
            if (!Files.readString(source).equals(originalInput) || !Files.getLastModifiedTime(source).equals(sourceTime)
                    || !Files.readString(existing).equals(originalArchive)
                    || !Files.getLastModifiedTime(existing).equals(archiveTime)) {
                throw new AssertionError("Valid target changed the source or unrelated destination");
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static String runTargetCli(Path directory, String value, String destination, boolean dryRun, int expectedStatus)
            throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx32m",
                "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(),
                "--cli", "--target-mb", value, "--output", destination, "notes.txt"));
        if (dryRun) command.add("--dry-run");
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new AssertionError("Target-size validation did not finish for " + value);
        }
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.exitValue() != expectedStatus) {
            throw new AssertionError("Unexpected target-size exit status for " + value + ": " + output);
        }
        return output;
    }

    private static void checkRemoval(int[] selection, List<Path> expected) {
        DefaultListModel<Path> model = new DefaultListModel<>();
        model.addAll(INPUTS);
        JList<Path> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        list.setSelectedIndices(selection);

        ArchiveMateApp.removeSelectedInputs(model, list.getSelectedIndices());

        List<Path> actual = Collections.list(model.elements());
        if (!actual.equals(expected)) {
            throw new AssertionError("Removing " + Arrays.toString(selection)
                    + " left " + actual + "; expected " + expected);
        }
    }

    private static void checkCliEndOfOptions() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-flags-").toAbsolutePath();
        List<String> names = List.of("--level", "--output", "--target-mb", "--help", "--", "-h", "-x", "-", "--level=6");
        try {
            for (String name : names) Files.writeString(directory.resolve(name), "Literal input: " + name);
            List<String> command = new ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(),
                    "--cli", "--output", "archive.zip", "--level", "6", "--target-mb", "1", "--"));
            command.addAll(names);
            Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("CLI -- separator test did not finish");
            }
            String output;
            try (var input = process.getInputStream()) {
                output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (process.exitValue() != 0) throw new AssertionError("CLI -- separator failed: " + output);
            try (ZipFile zip = new ZipFile(directory.resolve("archive.zip").toFile())) {
                if (zip.size() != names.size()) throw new AssertionError("CLI did not archive every literal input");
                for (String name : names) {
                    var entry = zip.getEntry(name);
                    if (entry == null) throw new AssertionError("CLI omitted literal input: " + name);
                    try (var input = zip.getInputStream(entry)) {
                        String contents = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                        if (!contents.equals("Literal input: " + name)) {
                            throw new AssertionError("CLI changed archived contents for: " + name);
                        }
                    }
                    if (!Files.readString(directory.resolve(name)).equals("Literal input: " + name)) {
                        throw new AssertionError("CLI changed the original input: " + name);
                    }
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkCliMissingValues() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-invalid-").toAbsolutePath();
        List<List<String>> suffixes = List.of(List.of(), List.of(""), List.of("--"), List.of("--level", "9"));
        try {
            for (String option : List.of("--output", "--level", "--target-mb")) {
                for (List<String> suffix : suffixes) {
                    List<String> command = new ArrayList<>(List.of(
                            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(),
                            "--cli", option));
                    command.addAll(suffix);
                    Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
                    if (!process.waitFor(10, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        throw new AssertionError("CLI missing-value check did not finish for " + option);
                    }
                    String output;
                    try (var input = process.getInputStream()) {
                        output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    }
                    if (process.exitValue() == 0 || !output.contains("Missing value for " + option + ".")) {
                        throw new AssertionError("CLI did not identify the incomplete option " + option + ": " + output);
                    }
                    try (var files = Files.list(directory)) {
                        if (files.findAny().isPresent()) throw new AssertionError("Invalid CLI arguments created files");
                    }
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkCliUnknownOptions() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-unknown-").toAbsolutePath();
        List<String> options = List.of("--levle", "--level=6", "-x", "-", "--inspect");
        String originalInput = "Keep this source data intact.";
        String originalArchive = "Keep the previous destination intact.";
        try {
            Files.writeString(directory.resolve("notes.txt"), originalInput);
            Files.writeString(directory.resolve("existing.zip"), originalArchive);
            // Existing option-like files must not turn a typo into a successful compression.
            for (String option : options) Files.writeString(directory.resolve(option), "Literal input: " + option);
            for (String option : options) {
                for (String destination : List.of("existing.zip", "new-output/nested/archive.zip")) {
                    List<String> command = List.of(
                            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                            "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(),
                            "--cli", "--output", destination, "--level", "6", "notes.txt", option);
                    Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
                    if (!process.waitFor(10, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        throw new AssertionError("CLI unknown-option check did not finish for " + option);
                    }
                    String output;
                    try (var input = process.getInputStream()) {
                        output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                    }
                    if (process.exitValue() == 0 || !output.contains("Unknown option: " + option + ".")
                            || !output.contains("Use -- before input paths")) {
                        throw new AssertionError("CLI did not explain the unknown option " + option + ": " + output);
                    }
                    if (!Files.readString(directory.resolve("existing.zip")).equals(originalArchive)) {
                        throw new AssertionError("Unknown CLI option replaced the previous destination");
                    }
                    if (!Files.readString(directory.resolve("notes.txt")).equals(originalInput)) {
                        throw new AssertionError("Unknown CLI option changed source contents");
                    }
                    for (String name : options) {
                        if (!Files.readString(directory.resolve(name)).equals("Literal input: " + name)) {
                            throw new AssertionError("Unknown CLI option changed a literal input: " + name);
                        }
                    }
                    try (var files = Files.list(directory)) {
                        if (files.count() != options.size() + 2) {
                            throw new AssertionError("Unknown CLI option created files or output folders");
                        }
                    }
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkUnsupportedLaunchArguments() throws Exception {
        Path directory = Files.createTempDirectory(Path.of("build"), "cli-launch-").toAbsolutePath();
        String originalInput = "Keep this input intact.";
        String originalArchive = "Keep this destination intact.";
        try {
            Files.writeString(directory.resolve("notes.txt"), originalInput);
            Files.writeString(directory.resolve("existing.zip"), originalArchive);
            for (String argument : List.of("--clii", "--dry-run", "--output", "notes.txt", "-x", "")) {
                String destination = argument.equals("--dry-run") ? "new-output/nested/archive.zip" : "existing.zip";
                List<String> command = List.of(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString(),
                        argument, "--output", destination, "notes.txt");
                Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new AssertionError("Unsupported launch-argument check did not finish");
                }
                String output;
                try (var input = process.getInputStream()) {
                    output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                if (process.exitValue() != 2 || !output.contains("Unrecognized launch argument '" + argument + "'")
                        || !output.contains("--cli --output") || !output.contains("--inspect <archive.zip>")
                        || output.contains("HeadlessException")) {
                    throw new AssertionError("Unsupported launch argument did not produce a safe usage error: " + output);
                }
                if (!Files.readString(directory.resolve("notes.txt")).equals(originalInput)
                        || !Files.readString(directory.resolve("existing.zip")).equals(originalArchive)) {
                    throw new AssertionError("Unsupported launch argument changed existing files");
                }
                try (var files = Files.list(directory)) {
                    if (files.count() != 2) throw new AssertionError("Unsupported launch argument created files or output folders");
                }
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkCliHelp(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-jar", "build/byteshrink.jar"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("CLI help did not finish for " + Arrays.toString(arguments));
        }
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.exitValue() != 0 || !output.contains("Usage:")
                || !output.contains("--output") || !output.contains("--level")
                || !output.contains("--target-mb") || !output.contains("--quiet") || !output.contains("best effort")) {
            throw new AssertionError("CLI help failed for " + Arrays.toString(arguments) + ": " + output);
        }
    }
}
