package dev.nath.byteshrink;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** End-to-end, read-only checks for comparing existing ZIPs with their original inputs. */
public final class ArchiveSourceVerificationSmokeTest {
    private record State(String kind, long size, FileTime modified, String digest) {}
    private record CliResult(String stdout, String stderr) {}
    @FunctionalInterface private interface Operation { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("build"), "source-verification-").toAbsolutePath();
        try {
            ArchiveSourceVerifier.Result matching = checkRoundTrip(root);
            ArchiveSourceVerifier.Result different = checkDifferences(root);
            checkInvalidArchives(root);
            checkCancellationAndChanges(root);
            checkCli(root);
            Map<String, State> beforeUi = snapshot(root);
            SwingUtilities.invokeAndWait(() -> {
                checkPanel(different);
                checkPanel(matching);
            });
            check(snapshot(root).equals(beforeUi), "Report searching or filtering changed files or metadata");
            System.out.println("PASS: source verification (exact bytes, full entry coverage, independent ZIPs, all difference types, CRC failure, cancellation, changed files, read-only UI with entry search and difference filtering, packaged CLI, and no file changes)");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static ArchiveSourceVerifier.Result checkRoundTrip(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("round-trip"));
        Path project = Files.createDirectories(directory.resolve("project/nested")).getParent();
        Files.createDirectory(project.resolve("empty"));
        byte[] binary = new byte[2 * 64 * 1024 + 17];
        new Random(947).nextBytes(binary);
        Path data = Files.write(project.resolve("nested/data.bin"), binary);
        Files.writeString(project.resolve("résumé-雪.txt"), "Unicode text and exact bytes.\n");
        Path empty = Files.write(directory.resolve("empty.bin"), new byte[0]);
        Path left = Files.createDirectory(directory.resolve("left"));
        Path right = Files.createDirectory(directory.resolve("right"));
        Files.writeString(left.resolve("same.txt"), "Left original");
        Files.writeString(right.resolve("same.txt"), "Right original");
        List<Path> inputs = List.of(project, data, empty, left.resolve("same.txt"), right.resolve("same.txt"));
        Path archive = project.resolve("backup.zip");
        new ArchiveService().compress(inputs, archive, 6, null, true, null, null);
        Map<String, State> before = snapshot(directory);
        ArchiveSourceVerifier.Result result = new ArchiveSourceVerifier().verify(inputs, archive, null, null);
        check(result.matches() && result.differences() == 0 && result.matchedEntries() == result.entries().size(),
                "A newly created all-level archive did not match its original inputs");
        check(result.entries().stream().anyMatch(entry -> entry.name().equals("same (2).txt")), "Duplicate-root naming changed");
        check(result.entries().stream().noneMatch(entry -> entry.name().endsWith("backup.zip")), "Archive inside inputs was not excluded");
        check(result.entries().stream().anyMatch(entry -> entry.name().equals("project/empty/")), "Empty folder was not verified");
        check(result.entries().stream().filter(entry -> entry.name().endsWith("data.bin")).count() == 1, "Overlapping inputs were not deduplicated");
        try {
            result.entries().clear();
            throw new AssertionError("Verification entries are mutable");
        } catch (UnsupportedOperationException expected) { /* immutable result */ }
        check(snapshot(directory).equals(before), "Successful verification changed files or metadata");

        FileTime dataTime = Files.getLastModifiedTime(data);
        byte[] edited = binary.clone();
        edited[edited.length - 1] ^= 1;
        Files.write(data, edited);
        Files.setLastModifiedTime(data, dataTime);
        Map<String, State> editedBefore = snapshot(directory);
        ArchiveSourceVerifier.Result changed = new ArchiveSourceVerifier().verify(inputs, archive, null, null);
        check(!changed.matches() && changed.differences() == 1
                && findEntry(changed, "project/nested/data.bin").status() == ArchiveSourceVerifier.Status.CONTENT_MISMATCH,
                "Same-size, same-mtime changes beyond two buffers were not detected");
        check(snapshot(directory).equals(editedBefore), "Mismatch verification changed files");
        Files.write(data, binary);
        Files.setLastModifiedTime(data, dataTime);
        check(snapshot(directory).equals(before), "Verification altered the source tree or ZIP");
        return result;
    }

    private static ArchiveSourceVerifier.Result checkDifferences(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("differences"));
        Path docs = Files.createDirectories(directory.resolve("docs/empty")).getParent();
        Files.createDirectory(docs.resolve("as-folder"));
        Files.createDirectory(docs.resolve("with-payload"));
        Files.writeString(docs.resolve("same.txt"), "same");
        Files.writeString(docs.resolve("changed.txt"), "after");
        Files.writeString(docs.resolve("size.txt"), "longer input");
        Files.write(docs.resolve("missing.txt"), new byte[0]);
        Files.writeString(docs.resolve("as-file"), "file");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        contents.put("docs/", new byte[0]);
        contents.put("docs/empty/", new byte[0]);
        contents.put("docs/same.txt", bytes("same"));
        contents.put("docs/changed.txt", bytes("prior"));
        contents.put("docs/size.txt", bytes("x"));
        contents.put("docs/as-file/", new byte[0]);
        contents.put("docs/as-folder", bytes("other"));
        contents.put("docs/with-payload/", bytes("unexpected folder content"));
        contents.put("outside.txt", bytes("extra"));
        contents.put("../escape.txt", bytes("never extract"));
        contents.put("<html>unsafe\nname.txt", bytes("literal name"));
        Path archive = writeZip(directory.resolve("archive.zip"), contents, false);
        Map<String, State> before = snapshot(directory);
        ArchiveSourceVerifier.Result result = new ArchiveSourceVerifier().verify(List.of(docs), archive, null, null);
        check(!result.matches() && result.matchedEntries() == 3 && result.differences() == 9 && result.entries().size() == 12,
                "Wrong source-comparison summary");
        checkStatus(result, "docs/same.txt", ArchiveSourceVerifier.Status.MATCH);
        checkStatus(result, "docs/changed.txt", ArchiveSourceVerifier.Status.CONTENT_MISMATCH);
        checkStatus(result, "docs/size.txt", ArchiveSourceVerifier.Status.CONTENT_MISMATCH);
        checkStatus(result, "docs/missing.txt", ArchiveSourceVerifier.Status.MISSING_FROM_ZIP);
        checkStatus(result, "docs/as-file", ArchiveSourceVerifier.Status.TYPE_MISMATCH);
        checkStatus(result, "docs/as-folder/", ArchiveSourceVerifier.Status.TYPE_MISMATCH);
        checkStatus(result, "docs/with-payload/", ArchiveSourceVerifier.Status.CONTENT_MISMATCH);
        for (String name : List.of("outside.txt", "../escape.txt", "<html>unsafe\nname.txt")) {
            checkStatus(result, name, ArchiveSourceVerifier.Status.EXTRA_IN_ZIP);
        }
        var missing = findEntry(result, "docs/missing.txt");
        check(missing.sourceBytes() == 0L && missing.zipBytes() == null && missing.zipType().equals("-"), "Absent ZIP side is ambiguous");
        var extra = findEntry(result, "outside.txt");
        check(extra.sourceBytes() == null && extra.zipBytes() == 5L && extra.sourceType().equals("-"), "Absent source side is ambiguous");
        check(findEntry(result, "docs/as-file").zipType().equals("DIR"), "File/folder mismatch lost its ZIP type");
        CliResult cli = runCli(directory, 1, "--verify", "archive.zip", "docs");
        check(cli.stdout().contains("Source comparison: DIFFERENT") && cli.stdout().contains("Differences: 9"), "CLI did not report differences");
        for (var status : ArchiveSourceVerifier.Status.values()) check(cli.stdout().contains(status.name() + "\t"), "CLI omitted " + status);
        check(cli.stdout().contains("<html>unsafe\\u000Aname.txt"), "CLI did not escape entry names");
        check(snapshot(directory).equals(before), "Difference reporting changed files, extracted entries, or changed metadata");
        return result;
    }

    private static void checkInvalidArchives(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("invalid"));
        Path source = Files.writeString(directory.resolve("file"), "payload-to-corrupt-418573");
        Path archive = writeZip(directory.resolve("corrupt.zip"), Map.of("unrelated.bin", Files.readAllBytes(source)), true);
        byte[] corrupt = Files.readAllBytes(archive);
        ByteBuffer header = ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN);
        int payload = 30 + Short.toUnsignedInt(header.getShort(26)) + Short.toUnsignedInt(header.getShort(28));
        corrupt[payload] ^= 1;
        Files.write(archive, corrupt);
        Path malformed = Files.writeString(directory.resolve("not-a-zip.zip"), "Not a ZIP archive");
        Map<String, byte[]> conflict = new LinkedHashMap<>();
        conflict.put("file", Files.readAllBytes(source));
        conflict.put("file/", new byte[0]);
        Path conflicting = writeZip(directory.resolve("conflicting.zip"), conflict, false);
        Map<String, State> before = snapshot(directory);
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, null, null), "CRC");
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), malformed, null, null), null);
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), conflicting, null, null), "conflicting");
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), directory.resolve("new/nested/missing.zip"), null, null), null);
        for (String name : List.of("corrupt.zip", "not-a-zip.zip", "conflicting.zip")) {
            CliResult cli = runCli(directory, 1, "--verify", name, "file");
            check(!cli.stdout().contains("Source comparison:") && !cli.stdout().contains("Verified ZIP:"), "Failed verification printed a completed report");
        }
        check(snapshot(directory).equals(before), "Invalid ZIP verification changed files or created folders");
        Path link;
        try {
            link = Files.createSymbolicLink(directory.resolve("link"), source.getFileName());
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException | SecurityException unsupported) {
            System.out.println("SKIP: source-verification symbolic-link check is not supported on this filesystem");
            return;
        }
        Path valid = writeZip(directory.resolve("valid.zip"), Map.of("file", Files.readAllBytes(source)), false);
        Map<String, State> linkedBefore = snapshot(directory);
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(link), valid, null, null), "Symbolic links");
        check(snapshot(directory).equals(linkedBefore), "Unsupported link verification changed files");
    }

    private static void checkCancellationAndChanges(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("cancellation"));
        byte[] original = new byte[8 * 64 * 1024 + 17];
        new Random(531).nextBytes(original);
        Path source = Files.write(directory.resolve("data.bin"), original);
        Path archive = directory.resolve("archive.zip");
        new ArchiveService().compress(List.of(source), archive, 6, null, null, null);
        Map<String, State> before = snapshot(directory);
        expectCancelled(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, null, () -> true));
        boolean[] inspecting = { false };
        expectCancelled(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, detail -> {
            if (detail.startsWith("Verifying ZIP: ") && detail.contains("data.bin")) inspecting[0] = true;
        }, () -> inspecting[0]));
        check(inspecting[0], "Cancellation did not run during ZIP verification");
        boolean[] comparing = { false };
        int[] polls = { 0 };
        expectCancelled(() -> new ArchiveSourceVerifier().verify(List.of(source), archive,
                detail -> { if (detail.equals("Comparing data.bin")) comparing[0] = true; },
                () -> comparing[0] && ++polls[0] >= 5));
        check(comparing[0] && polls[0] >= 5, "Cancellation did not reach streamed byte comparison");
        Thread.currentThread().interrupt();
        try {
            expectCancelled(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, null, null));
        } finally {
            Thread.interrupted();
        }
        check(snapshot(directory).equals(before), "Cancellation or interruption changed files or left temporary data");
        FileTime originalTime = Files.getLastModifiedTime(source);
        byte[] edited = original.clone();
        edited[edited.length - 1] ^= 1;
        for (String phase : List.of("Comparing data.bin", "Source comparison complete.")) {
            expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, detail -> {
                if (detail.equals(phase)) {
                    try {
                        Files.write(source, edited);
                        Files.setLastModifiedTime(source, FileTime.fromMillis(originalTime.toMillis() + 10_000));
                    } catch (IOException error) { throw new java.io.UncheckedIOException(error); }
                }
            }, null), "Original changed");
            check(Arrays.equals(Files.readAllBytes(source), edited), "Verifier replaced a changing original");
            Files.write(source, original);
            Files.setLastModifiedTime(source, originalTime);
            check(snapshot(directory).equals(before), "Changed-source verification altered the ZIP or other files");
        }
        FileTime zipTime = Files.getLastModifiedTime(archive);
        expectIo(() -> new ArchiveSourceVerifier().verify(List.of(source), archive, detail -> {
            if (detail.equals("Planning original files…")) {
                try { Files.setLastModifiedTime(archive, FileTime.fromMillis(zipTime.toMillis() + 10_000)); }
                catch (IOException error) { throw new java.io.UncheckedIOException(error); }
            }
        }, null), "ZIP archive changed");
        Files.setLastModifiedTime(archive, zipTime);
        check(snapshot(directory).equals(before), "Changed-archive verification changed bytes or other files");
    }

    private static void checkCli(Path root) throws Exception {
        Path directory = Files.createDirectory(root.resolve("cli"));
        Files.writeString(directory.resolve("--compare"), "literal input");
        Files.writeString(directory.resolve("notes.txt"), "ordinary input");
        writeZip(directory.resolve("--help"), Map.of("--compare", bytes("literal input"), "notes.txt", bytes("ordinary input")), false);
        Map<String, State> before = snapshot(directory);
        for (String[] arguments : List.of(
                new String[] { "--verify", "--", "--help", "--compare", "notes.txt" },
                new String[] { "--verify", "./--help", "--", "--compare", "notes.txt" })) {
            CliResult cli = runCli(directory, 0, arguments);
            check(cli.stdout().contains("Source comparison: MATCH") && cli.stdout().contains("Matched entries: 2 | Differences: 0"),
                    "CLI literal paths did not match");
            check(cli.stdout().contains("STATUS\tSOURCE_TYPE\tZIP_TYPE\tSOURCE_BYTES\tZIP_BYTES\tENTRY"), "CLI report lacks columns");
        }
        for (String flag : List.of("--help", "-h")) {
            check(runCli(directory, 0, "--verify", flag).stdout().contains("--verify"), "Verification help failed");
        }
        for (String[] arguments : List.of(
                new String[] { "--verify" }, new String[] { "--verify", "--" },
                new String[] { "--verify", "--", "--help" }, new String[] { "--verify", "", "notes.txt" },
                new String[] { "--verify", "--", "--help", "" }, new String[] { "--verify", "--output", "archive.zip", "notes.txt" },
                new String[] { "--verify", "./--help", "--levle" })) {
            CliResult cli = runCli(directory, 2, arguments);
            check(cli.stderr().contains("Usage:") && cli.stderr().contains("--verify"), "Invalid verification arguments lack usage");
        }
        check(!runCli(directory, 1, "--verify", "./--help", "missing.txt").stdout().contains("Source comparison:"),
                "Missing original produced a completed report");
        check(snapshot(directory).equals(before), "CLI verification or usage errors changed files");
        if (java.io.File.separatorChar != '\\') {
            String name = "raw\\name\tline\nesc\u001B.txt";
            String archiveName = "copy\nname.zip";
            Files.writeString(directory.resolve(name), "literal contents");
            writeZip(directory.resolve(archiveName), Map.of(name.replace('\\', '_'), bytes("literal contents")), false);
            Map<String, State> literalBefore = snapshot(directory);
            CliResult cli = runCli(directory, 0, "--verify", archiveName, name);
            check(cli.stdout().lines().count() == 5 && cli.stdout().contains("raw_name\\u0009line\\u000Aesc\\u001B.txt")
                    && cli.stdout().contains("copy\\u000Aname.zip") && cli.stdout().indexOf('\u001B') < 0
                    && cli.stderr().indexOf('\u001B') < 0, "Verification CLI did not escape literal names");
            check(snapshot(directory).equals(literalBefore), "Literal-path verification changed files");
        }
    }

    private static void checkPanel(ArchiveSourceVerifier.Result result) {
        ArchiveVerificationPanel panel = new ArchiveVerificationPanel(result);
        JTable table = component(panel, JTable.class);
        JCheckBox filter = component(panel, JCheckBox.class);
        JTextField search = component(panel, JTextField.class);
        JButton clear = component(panel, JButton.class);
        check(!clear.isEnabled(), "Clear should start disabled");
        check(table.getRowCount() == result.entries().size(), "Panel omitted comparison rows");
        for (int row = 0; row < table.getRowCount(); row++) {
            for (int column = 0; column < table.getColumnCount(); column++) check(!table.isCellEditable(row, column), "Report is editable");
        }
        check(table.getColumnClass(4) == Long.class && table.getColumnClass(5) == Long.class, "Byte columns are not numeric");
        check(Boolean.TRUE.equals(((JComponent) table.getDefaultRenderer(String.class)).getClientProperty("html.disable")),
                "Entry names can render as HTML");
        table.getRowSorter().toggleSortOrder(4);
        long previous = Long.MIN_VALUE;
        for (int row = 0; row < table.getRowCount(); row++) {
            Long value = (Long) table.getValueAt(row, 4);
            if (value != null) { check(value >= previous, "Source sizes do not sort numerically"); previous = value; }
        }
        var sortKeys = List.copyOf(table.getRowSorter().getSortKeys());
        filter.doClick();
        check(table.getRowCount() == result.differences(), "Differences-only filter has the wrong count");
        for (int row = 0; row < table.getRowCount(); row++) check(!table.getValueAt(row, 1).equals("MATCH"), "Filter retained a matching row");
        check(hasLabel(panel, result.differences() + " of " + result.entries().size() + " entries"), "Filtered count is wrong");
        filter.doClick();
        check(table.getRowCount() == result.entries().size() && table.getRowSorter().getSortKeys().equals(sortKeys),
                "Clearing the differences filter lost rows or sorting");
        search.setText("DoCs/");
        check(table.getRowCount() == (result.matches() ? 0 : 9), "Entry-name search did not ignore case");
        filter.doClick();
        check(table.getRowCount() == (result.matches() ? 0 : 6), "Name and differences filters were not combined");
        check(hasLabel(panel, (result.matches() ? 0 : 6) + " of " + result.entries().size() + " entries"), "Combined-filter count is wrong");
        search.setText("mIsSiNg.TxT");
        check(table.getRowCount() == (result.matches() ? 0 : 1), "Search did not retain a missing entry");
        search.setText("../");
        check(table.getRowCount() == (result.matches() ? 0 : 1), "Search treated punctuation as a pattern");
        search.setText("<HTML>UNSAFE\\u000A");
        check(table.getRowCount() == (result.matches() ? 0 : 1), "Search did not match escaped display names");
        search.setText("[not-a-regex");
        check(table.getRowCount() == 0 && hasLabel(panel, "0 of " + result.entries().size() + " entries"),
                "Literal search did not handle unmatched brackets or empty results");
        check(clear.isEnabled(), "Clear should stay available when no entries match");
        search.setText("");
        check(filter.isSelected() && table.getRowCount() == result.differences(), "Clearing text reset the differences filter");
        search.setText("no matching entry");
        clear.doClick();
        check(search.getText().isEmpty() && !filter.isSelected() && !clear.isEnabled()
                        && table.getRowCount() == result.entries().size()
                        && table.getRowSorter().getSortKeys().equals(sortKeys),
                "Clear did not reset both filters while preserving the result and numeric sort");
        search.setText("RÉSUMÉ-雪");
        check(table.getRowCount() == (result.matches() ? 1 : 0), "Search did not handle Unicode names");
        filter.doClick();
        check(table.getRowCount() == 0, "Differences filter included a matching search result");
        clear.doClick();
        search.setText("(2)");
        check(table.getRowCount() == (result.matches() ? 1 : 0), "Search did not find the duplicate-root suffix");
        clear.doClick();
        check(table.getRowCount() == result.entries().size() && table.getRowSorter().getSortKeys().equals(sortKeys)
                && hasLabel(panel, result.entries().size() + " of " + result.entries().size() + " entries"),
                "Search reset changed the full report or sorting");
    }

    private static CliResult runCli(Path directory, int status, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-jar", Path.of("build/byteshrink.jar").toAbsolutePath().toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new AssertionError("Verification CLI did not finish");
        }
        CliResult result;
        try (var out = process.getInputStream(); var err = process.getErrorStream()) {
            result = new CliResult(new String(out.readAllBytes(), StandardCharsets.UTF_8), new String(err.readAllBytes(), StandardCharsets.UTF_8));
        }
        check(process.exitValue() == status, "Unexpected verification exit status: " + result);
        return result;
    }

    private static Path writeZip(Path path, Map<String, byte[]> contents, boolean stored) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var item : contents.entrySet()) {
                ZipEntry entry = new ZipEntry(item.getKey());
                if (stored) {
                    CRC32 crc = new CRC32();
                    crc.update(item.getValue());
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(item.getValue().length);
                    entry.setCompressedSize(item.getValue().length);
                    entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);
                zip.write(item.getValue());
                zip.closeEntry();
            }
        }
        return path;
    }

    private static Map<String, State> snapshot(Path directory) throws Exception {
        Map<String, State> result = new LinkedHashMap<>();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted().toList()) {
                var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                String kind = attrs.isDirectory() ? "DIR" : attrs.isSymbolicLink() ? "LINK" : "FILE";
                String digest = attrs.isRegularFile() ? HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
                        : attrs.isSymbolicLink() ? Files.readSymbolicLink(path).toString() : "";
                result.put(directory.relativize(path).toString(), new State(kind, attrs.size(), attrs.lastModifiedTime(), digest));
            }
        }
        return result;
    }

    private static ArchiveSourceVerifier.Entry findEntry(ArchiveSourceVerifier.Result result, String name) {
        return result.entries().stream().filter(entry -> entry.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("Missing report entry: " + name));
    }
    private static void checkStatus(ArchiveSourceVerifier.Result result, String name, ArchiveSourceVerifier.Status status) {
        check(findEntry(result, name).status() == status, "Incorrect status for " + name);
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static void expectIo(Operation operation, String message) throws Exception {
        try { operation.run(); throw new AssertionError("Expected an I/O error"); }
        catch (IOException expected) { check(message == null || expected.getMessage().contains(message), "Wrong verification error: " + expected); }
    }
    private static void expectCancelled(Operation operation) throws Exception {
        try { operation.run(); throw new AssertionError("Expected cancellation"); }
        catch (CancellationException expected) { /* no completed result */ }
    }
    private static <T extends Component> T component(Component root, Class<T> type) {
        if (type.isInstance(root)) return type.cast(root);
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                T result = component(child, type);
                if (result != null) return result;
            }
        }
        return null;
    }
    private static boolean hasLabel(Component root, String text) {
        if (root instanceof JLabel label && label.getText().equals(text)) return true;
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) if (hasLabel(child, text)) return true;
        }
        return false;
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
