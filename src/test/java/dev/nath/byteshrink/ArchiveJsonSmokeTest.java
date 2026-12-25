package dev.nath.byteshrink;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/** Independent JSON decoding, report contracts, and packaged CLI integration checks. */
public final class ArchiveJsonSmokeTest {
    private static final Path JAR = Path.of("build/byteshrink.jar").toAbsolutePath();

    public static void main(String[] args) throws Exception {
        checkReports();
        Path root = Files.createTempDirectory(Path.of("build"), "json-test-").toAbsolutePath();
        try {
            checkCli(root);
            checkLiteralPaths(root);
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PASS: JSON reports (all CLI modes, schema and integer types, UTF-8 and escaped names, comparison/target results, all difference statuses, literal flags, failures, defaults, and file safety)");
    }

    private static void checkReports() {
        var result = new ArchiveService.Result(Path.of("archive.zip"), 1000, 123, 1, 0, 6, null, true,
                List.of(new ArchiveService.Trial(6, 123)), true);
        String expected = "{\"schemaVersion\":1,\"operation\":\"compress\",\"archive\":\"archive.zip\","
                + "\"inputBytes\":1000,\"archiveBytes\":123,\"bytesSaved\":877,\"fileCount\":1,\"directoryCount\":0,"
                + "\"level\":6,\"targetBytes\":null,\"targetMet\":null,\"reproducible\":true,"
                + "\"trials\":[{\"level\":6,\"archiveBytes\":123,\"bytesSaved\":877,\"targetMet\":null,\"selected\":true}]}";
        check(ArchiveJson.compression(result).equals(expected), "Compression schema differs from the version 1 contract");
        var larger = new ArchiveService.Result(Path.of("archive.zip"), 0, 123, 1, 0, 6, 1L, false);
        Map<String, Object> negative = decode(ArchiveJson.compression(larger));
        check(negative.get("bytesSaved").equals(-123L) && negative.get("targetMet").equals(false), "Negative savings or failed targets were lost");

        String name = "quote\"\\\t\r\n\b\f\u0000\u001B\u0085猫\uD83D\uDE00\u2028";
        var source = new ArchiveService.PlannedEntry(Path.of("source.txt"), name, false, Long.MAX_VALUE);
        var preview = new ArchiveService.Preview(Path.of("preview.zip"), Long.MAX_VALUE, 1, 0, 9, Long.MAX_VALUE,
                List.of(source), true, false);
        String encoded = ArchiveJson.preview(preview);
        Map<String, Object> planned = decode(encoded);
        check(planned.get("targetBytes").equals(Long.MAX_VALUE) && planned.get("inputBytes").equals(Long.MAX_VALUE), "Large integers lost precision");
        check(entries(planned).get(0).get("name").equals(name), "JSON string escaping did not round-trip literal text");
        check(encoded.contains("\\u0085") && encoded.contains("\\uD83D\\uDE00") && encoded.contains("\\u2028"), "Nonprinting or surrogate characters were emitted unsafely");
        var inspected = new ArchiveInspector.Entry(name, false, Long.MAX_VALUE, 12, 4_294_967_295L);
        Map<String, Object> inspection = decode(ArchiveJson.inspection(new ArchiveInspector.Result(Path.of("a.zip"), 123, Long.MAX_VALUE, 1, 0, List.of(inspected))));
        check(entries(inspection).get(0).get("crc32").equals(4_294_967_295L), "Unsigned CRC value was truncated");
        List<ArchiveSourceVerifier.Entry> differences = new ArrayList<>();
        for (var status : ArchiveSourceVerifier.Status.values()) {
            differences.add(new ArchiveSourceVerifier.Entry(name, status,
                    status == ArchiveSourceVerifier.Status.EXTRA_IN_ZIP ? null : source,
                    status == ArchiveSourceVerifier.Status.MISSING_FROM_ZIP ? null : inspected));
        }
        Map<String, Object> verification = decode(ArchiveJson.verification(new ArchiveSourceVerifier.Result(Path.of("a.zip"), 123, differences)));
        check(verification.get("matchedEntries").equals(1L) && verification.get("differences").equals(4L), "Difference totals are wrong");
        for (var entry : entries(verification)) {
            if (entry.get("status").equals("EXTRA_IN_ZIP")) check(entry.get("source") == null && entry.get("sourceType") == null && entry.get("sourceBytes") == null, "Absent source was not null");
            if (entry.get("status").equals("MISSING_FROM_ZIP")) check(entry.get("zipType") == null && entry.get("zipBytes") == null, "Absent ZIP entry was not null");
        }
        check(entries(decode(ArchiveJson.inspection(new ArchiveInspector.Result(Path.of("empty.zip"), 22, 0, 0, 0, List.of())))).isEmpty(), "Empty entries were not represented as an array");
    }

    private static void checkCli(Path root) throws Exception {
        Path data = Files.createDirectories(root.resolve("data"));
        Files.createDirectory(data.resolve("empty"));
        byte[] notes = "ByteShrink JSON reports preserve the original data.\n".repeat(100).getBytes(StandardCharsets.UTF_8);
        byte[] binary = new byte[131_073];
        new Random(492).nextBytes(binary);
        Files.write(data.resolve("notes.txt"), notes);
        String filename = java.io.File.separatorChar == '\\' ? "café-猫.bin" : "café-猫\\quote\"\tline\n.bin";
        Files.write(data.resolve(filename), binary);
        var sourceBefore = snapshot(data);
        long inputBytes = notes.length + binary.length;
        Path archive = root.resolve("archive.zip");
        for (List<String> mode : List.of(List.<String>of(), List.of("--compare"),
                List.of("--target-mb", "0.000001"), List.of("--compare", "--reproducible"))) {
            List<String> args = new ArrayList<>(List.of("--cli", "--quiet", "--output", "archive.zip", "--level", "6"));
            args.addAll(mode);
            args.add("data");
            Wire text = run(root, args.toArray(String[]::new));
            check(text.status() == 0 && text.stdout().startsWith("Created and verified ") && text.stderr().isEmpty(), "Default text output changed");
            byte[] before = Files.readAllBytes(archive);
            args.add("--json");
            Wire wire = run(root, args.toArray(String[]::new));
            Map<String, Object> report = document(wire, "compress", 0);
            check(wire.stderr().isEmpty(), "Quiet JSON compression emitted progress");
            check(report.get("archive").equals(archive.toString()) && report.get("archiveBytes").equals((long) before.length), "Compression archive metadata is wrong");
            check(report.get("inputBytes").equals(inputBytes) && report.get("bytesSaved").equals(inputBytes - before.length), "Compression byte counts are wrong");
            check(report.get("fileCount").equals(2L) && report.get("directoryCount").equals(2L), "Compression entry counts are wrong");
            check(report.get("reproducible").equals(mode.contains("--reproducible")), "Reproducible setting was lost");
            check(Arrays.equals(Files.readAllBytes(archive), before), "JSON reporting changed the ZIP bytes");
            List<Map<String, Object>> trials = objects(report.get("trials"));
            check(trials.size() == (mode.isEmpty() ? 1 : 10), "JSON omitted compression trials");
            check(trials.stream().filter(trial -> trial.get("selected").equals(true)).count() == 1, "Saved candidate is ambiguous");
            for (var trial : trials) {
                long bytes = (Long) trial.get("archiveBytes");
                check(trial.get("bytesSaved").equals(inputBytes - bytes), "Trial savings are wrong");
                if (trial.get("selected").equals(true)) check(trial.get("level").equals(report.get("level")) && bytes == before.length, "Selected trial is inconsistent");
                check(mode.contains("--target-mb") ? trial.get("targetMet").equals(false) : trial.get("targetMet") == null, "Trial target status is wrong");
            }
            check(mode.contains("--target-mb") ? report.get("targetBytes").equals(1L) && report.get("targetMet").equals(false)
                    : report.get("targetBytes") == null && report.get("targetMet") == null, "Target contract is wrong");
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                for (var expectedFile : Map.of("data/notes.txt", notes, "data/" + filename.replace('\\', '_'), binary).entrySet()) {
                    var entry = zip.getEntry(expectedFile.getKey());
                    check(entry != null, "Archive entry is missing");
                    try (var input = zip.getInputStream(entry)) { check(Arrays.equals(input.readAllBytes(), expectedFile.getValue()), "ZIP data did not round-trip"); }
                }
            }
            unchanged(data, sourceBefore);
        }
        var beforePreview = snapshot(root);
        Wire previewWire = run(root, "--cli", "--json", "--dry-run", "--compare", "--reproducible", "--output", "new-output/nested/archive.zip", "data");
        Map<String, Object> preview = document(previewWire, "preview", 0);
        check(previewWire.stderr().isEmpty() && preview.get("compareLevels").equals(true) && preview.get("reproducible").equals(true), "Preview settings are wrong");
        check(!preview.containsKey("archiveBytes") && preview.get("inputBytes").equals(inputBytes), "Preview claimed measured compression sizes");
        check(entries(preview).size() == 4, "Preview omitted planned entries");
        check(entries(preview).stream().anyMatch(entry -> entry.get("source").equals(data.resolve(filename).toString())
                && entry.get("name").equals("data/" + filename.replace('\\', '_'))), "Literal source or stored name was changed in JSON");
        unchanged(root, beforePreview);

        var beforeReads = snapshot(root);
        Map<String, Object> inspected = document(run(root, "--inspect", "archive.zip", "--json"), "inspect", 0);
        check(inspected.get("contentBytes").equals(inputBytes) && entries(inspected).size() == 4, "Inspection metadata is incomplete");
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            for (var entry : entries(inspected)) {
                var actual = zip.getEntry((String) entry.get("name"));
                check(actual != null && entry.get("size").equals(actual.getSize()) && entry.get("compressedSize").equals(actual.getCompressedSize())
                        && entry.get("crc32").equals(actual.getCrc()), "Inspection JSON disagrees with ZIP metadata");
            }
        }
        Map<String, Object> verified = document(run(root, "--verify", "--json", "archive.zip", "data"), "verify", 0);
        check(verified.get("matches").equals(true) && verified.get("matchedEntries").equals(4L) && verified.get("differences").equals(0L), "Matching verification was lost");
        check(entries(verified).stream().allMatch(entry -> entry.get("status").equals("MATCH")), "Matching entries were mislabeled");
        unchanged(root, beforeReads);

        Path alternate = Files.createDirectories(root.resolve("alternate/data"));
        byte[] changed = notes.clone();
        changed[0] ^= 1;
        Files.write(alternate.resolve("notes.txt"), changed);
        Files.writeString(alternate.resolve("empty"), "Folder replaced with a file.");
        Files.writeString(alternate.resolve("new.txt"), "Not in the ZIP.");
        var beforeMismatch = snapshot(root);
        Map<String, Object> mismatch = document(run(root, "--verify", "archive.zip", "alternate/data", "--json"), "verify", 1);
        Set<String> statuses = new HashSet<>();
        for (var entry : entries(mismatch)) statuses.add((String) entry.get("status"));
        check(statuses.equals(Set.of("MATCH", "CONTENT_MISMATCH", "TYPE_MISMATCH", "MISSING_FROM_ZIP", "EXTRA_IN_ZIP")), "JSON lost a difference category");
        check(mismatch.get("matches").equals(false) && mismatch.get("differences").equals(4L), "Mismatch must include a completed report with status 1");
        unchanged(root, beforeMismatch);

        Files.writeString(root.resolve("corrupt.zip"), "Invalid ZIP contents.");
        var beforeFailures = snapshot(root);
        for (String destination : List.of("archive.zip", "new-output/nested/archive.zip")) {
            failure(run(root, "--cli", "--json", "--quiet", "--output", destination, "--level", "10", "data"), 1);
        }
        failure(run(root, "--inspect", "--json", "corrupt.zip"), 1);
        failure(run(root, "--verify", "--json", "corrupt.zip", "data"), 1);
        failure(run(root, "--inspect", "--json"), 2);
        failure(run(root, "--inspect", "--json", "archive.zip", "extra"), 2);
        failure(run(root, "--verify", "--json", "archive.zip"), 2);
        failure(run(root, "--verify", "--json", "--output", "archive.zip", "data"), 2);
        failure(run(root, "--cli", "--json", "--quiet", "--output", "archive.zip", "missing"), 1);
        for (String mode : List.of("--cli", "--inspect", "--verify")) {
            Wire help = run(root, mode, "--json", "--help");
            check(help.status() == 0 && help.stdout().startsWith("Usage:") && help.stdout().contains("--json"), "JSON flag hid help");
        }
        unchanged(root, beforeFailures);
        unchanged(data, sourceBefore);
    }

    private static void checkLiteralPaths(Path root) throws Exception {
        Path inputDirectory = Files.createDirectory(root.resolve("literal-input"));
        Path source = Files.writeString(inputDirectory.resolve("--json"), "Literal flag input.");
        var original = snapshot(inputDirectory);
        Map<String, Object> created = document(run(inputDirectory, "--cli", "--json", "--quiet", "--output", root.resolve("literal.zip").toString(), "--", "--json"), "compress", 0);
        check(created.get("fileCount").equals(1L), "Literal flag input was omitted");
        Path outputDirectory = Files.createDirectory(root.resolve("literal-output"));
        Files.copy(root.resolve("literal.zip"), outputDirectory.resolve("--json"));
        var before = snapshot(outputDirectory);
        Map<String, Object> inspected = document(run(outputDirectory, "--inspect", "--json", "--", "--json"), "inspect", 0);
        check(entries(inspected).get(0).get("name").equals("--json"), "Literal stored name was interpreted as an option");
        document(run(outputDirectory, "--verify", "--json", "--", "--json", source.toString()), "verify", 0);
        Wire plain = run(outputDirectory, "--inspect", "--", "--json");
        check(plain.status() == 0 && plain.stdout().startsWith("Verified ZIP:"), "Literal --json enabled JSON mode");
        unchanged(outputDirectory, before);
        unchanged(inputDirectory, original);
    }

    private record Wire(int status, String stdout, String stderr) {}
    private record Image(byte[] bytes, FileTime modified) {}

    private static Wire run(Path directory, String... arguments) throws Exception {
        Path out = Files.createTempFile(directory, "json-stdout-", ".log");
        Path err = Files.createTempFile(directory, "json-stderr-", ".log");
        try {
            List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Djava.awt.headless=true", "-Dfile.encoding=US-ASCII", "-jar", JAR.toString()));
            command.addAll(List.of(arguments));
            Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
                throw new AssertionError("JSON CLI command did not finish: " + Arrays.toString(arguments));
            }
            return new Wire(process.exitValue(), Files.readString(out, StandardCharsets.UTF_8), Files.readString(err, StandardCharsets.UTF_8));
        } finally { Files.deleteIfExists(out); Files.deleteIfExists(err); }
    }

    private static Map<Path, Image> snapshot(Path root) throws Exception {
        Map<Path, Image> images = new LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted().toList()) images.put(path, Files.isDirectory(path) ? null
                    : new Image(Files.readAllBytes(path), Files.getLastModifiedTime(path)));
        }
        return images;
    }

    private static void unchanged(Path root, Map<Path, Image> before) throws Exception {
        Map<Path, Image> after = snapshot(root);
        check(before.keySet().equals(after.keySet()), "JSON command created, removed, renamed, or extracted files");
        for (var entry : before.entrySet()) {
            Image old = entry.getValue();
            Image current = after.get(entry.getKey());
            check(old == null ? current == null : current != null && Arrays.equals(old.bytes(), current.bytes()) && old.modified().equals(current.modified()),
                    "JSON command changed an existing file or modification time");
        }
    }

    private static void failure(Wire wire, int status) {
        check(wire.status() == status && wire.stdout().isEmpty() && !wire.stderr().isEmpty(), "Failed JSON command printed a completed report: " + wire);
    }

    private static Map<String, Object> document(Wire wire, String operation, int status) {
        check(wire.status() == status && wire.stdout().lines().count() == 1, "Expected one JSON document with status " + status + ": " + wire);
        Map<String, Object> document = decode(wire.stdout());
        check(document.get("schemaVersion").equals(1L) && document.get("operation").equals(operation), "JSON schema or operation is missing");
        return document;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> objects(Object value) { return (List<Map<String, Object>>) value; }
    private static List<Map<String, Object>> entries(Map<String, Object> report) { return objects(report.get("entries")); }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> decode(String text) {
        Reader reader = new Reader(text);
        Object value = reader.value();
        reader.space();
        check(reader.position == text.length() && value instanceof Map<?, ?>, "JSON has trailing output or is not an object");
        return (Map<String, Object>) value;
    }

    /** Independent reader for JSON reports: objects, arrays, strings, booleans, null, and integer numbers. */
    private static final class Reader {
        private final String text;
        private int position;
        Reader(String text) { this.text = text; }
        void space() { while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) position++; }
        boolean take(char c) { space(); if (position < text.length() && text.charAt(position) == c) { position++; return true; } return false; }
        void require(char c) { check(take(c), "Invalid JSON: expected " + c + " at " + position); }
        Object value() {
            space();
            check(position < text.length(), "Truncated JSON value");
            char c = text.charAt(position);
            if (c == '"') return string();
            if (take('{')) {
                Map<String, Object> object = new LinkedHashMap<>();
                if (take('}')) return object;
                do {
                    String key = string();
                    require(':');
                    check(!object.containsKey(key), "Duplicate JSON key");
                    object.put(key, value());
                } while (take(','));
                require('}');
                return object;
            }
            if (take('[')) {
                List<Object> array = new ArrayList<>();
                if (take(']')) return array;
                do { array.add(value()); } while (take(','));
                require(']');
                return array;
            }
            for (String literal : List.of("true", "false", "null")) {
                if (text.startsWith(literal, position)) {
                    position += literal.length();
                    return literal.equals("null") ? null : Boolean.valueOf(literal);
                }
            }
            int start = position;
            if (text.charAt(position) == '-') position++;
            while (position < text.length() && text.charAt(position) >= '0' && text.charAt(position) <= '9') position++;
            String number = text.substring(start, position);
            check(number.matches("-?(0|[1-9][0-9]*)"), "JSON report number must be an integer");
            return Long.valueOf(number);
        }
        String string() {
            require('"');
            StringBuilder value = new StringBuilder();
            while (position < text.length()) {
                char c = text.charAt(position++);
                if (c == '"') return value.toString();
                if (c == '\\') {
                    check(position < text.length(), "Truncated JSON escape");
                    char escaped = text.charAt(position++);
                    switch (escaped) {
                        case '"', '\\', '/' -> value.append(escaped);
                        case 'b' -> value.append('\b');
                        case 'f' -> value.append('\f');
                        case 'n' -> value.append('\n');
                        case 'r' -> value.append('\r');
                        case 't' -> value.append('\t');
                        case 'u' -> {
                            check(position + 4 <= text.length(), "Truncated JSON Unicode escape");
                            String hex = text.substring(position, position + 4);
                            check(hex.matches("[0-9a-fA-F]{4}"), "Invalid JSON Unicode escape");
                            value.append((char) Integer.parseInt(hex, 16));
                            position += 4;
                        }
                        default -> throw new AssertionError("Invalid JSON escape");
                    }
                } else {
                    check(c >= 32, "Raw control character in JSON string");
                    value.append(c);
                }
            }
            throw new AssertionError("Unterminated JSON string");
        }
    }

    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
