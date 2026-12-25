# ByteShrink

ByteShrink is a small Java 17 desktop app and command-line tool for making **lossless ZIP archives** from files and folders.

## What it does

- Adds individual files or whole folders to a ZIP archive.
- Accepts files and folders by drag and drop into the desktop input list.
- Offers ZIP/Deflate levels 0–9, from store-only to maximum compression.
- Can compare every level and keep the smallest verified result, with or without a maximum archive size.
- Reports the actual size and savings of each verified candidate and identifies the ZIP saved.
- Offers an opt-in reproducible ZIP layout with sorted entry names and fixed stored timestamps for repeatable builds.
- Verifies that every planned file and folder is present, no unexpected entries exist, each decoded file's size matches its planned source size, folder entries have zero content bytes, and every entry's size and CRC match the ZIP metadata before replacing the destination.
- Keeps folder structure, supports empty folders, and avoids collisions when selected items have the same name.
- Leaves the original files untouched. Cancellation is checked during folder scanning, writing, and verification; temporary archives are removed.
- Checks for input-file changes during compression; detected changes preserve any previous destination and remove temporary archives.
- Rejects output paths that refer to an input file through a different path, such as a symbolic-link folder alias.
- Reports unsupported inputs, including symbolic links inside selected folders, instead of silently skipping them.
- Validates inputs before creating output folders, keeping newly created output folders out of the ZIP.
- Previews the planned ZIP entries, source paths, and uncompressed sizes without creating or replacing files.
- Includes a command-line mode for scripts and headless systems.
- Emits versioned UTF-8 JSON reports for compression, previews, ZIP inspection, and comparison with originals.
- Inspects existing ZIPs, lists their contents, and verifies every entry's size and CRC without extracting or changing files.
- Verifies an existing ZIP against its original files and folders, reporting exact content and entry differences without changing either side.

ZIP entry paths follow actual filesystem folders. Literal backslashes in file or folder names are replaced with underscores in the ZIP: for example, `report\2026.txt` becomes `report_2026.txt` in the same folder. Source names and contents stay unchanged. If cleaned nested names collide, preview and compression reject the plan before creating output folders or replacing the destination.

## Important limit

Lossless compression cannot guarantee that any input will fit an arbitrary target size. ZIP/Deflate only removes patterns it can represent more compactly. Photos, videos, PDFs, and existing archives are often already compressed, so the ZIP can be nearly the same size or slightly larger. When a target cannot be reached, ByteShrink keeps the smallest verified ZIP it found and says so.

When a target size is set or **Compare all levels** / `--compare` is enabled, ByteShrink writes and verifies candidates at levels 0 through 9. That can take longer and use temporary disk space for the best result found so far plus the candidate being tested. With neither option, it creates one archive at the selected level. Comparison reads the inputs up to ten times; keep them stable while it runs.

Before saving, ByteShrink reopens the selected ZIP and repeats its entry, size, and CRC verification, then confirms its total size still matches the verified candidate's recorded size. Detected corruption, size changes, or cancellation abort without replacing an existing destination, and temporary candidates are removed. This final check adds one read of the selected ZIP in single-level, comparison, and target-size modes; it does not recompress or reread the original file contents. Progress shows **Rechecking selected ZIP before saving…** during this step.

Folder entries undergo the same size and CRC readback as file entries, with an expected content size of zero. A bad folder CRC or unexpected folder payload is rejected before saving. Verification stops as soon as any entry exceeds its planned size.

ByteShrink checks each planned regular file's size, modification time, identity, and type before and after reading it, and checks all planned files again before replacing the destination. Detected changes or unavailable inputs cause the run to fail; pause edits to that file and retry. These checks also apply between compression levels in target-size mode. They do not create a filesystem snapshot: changes that preserve all checked metadata, newly added files, or changes after the final check may not be detected. Keep inputs stable while compression runs.

## Requirements

- Java 17 or newer
- No third-party libraries

## Run the desktop app

On macOS or Linux:

```bash
./run.sh
```

On Windows, run `build.bat`, then launch with `java -jar build\byteshrink.jar`.

The desktop input list supports multiple selection. **Remove selected** removes only the selected entries; **Clear** removes every entry from the list.

## Command-line use

Running without arguments opens the desktop app. Compression and preview commands start with `--cli`; inspection starts with `--inspect`, and verification against original inputs starts with `--verify`. An unsupported first argument produces a usage error with exit status 2, without opening the desktop app or creating or replacing files.

To display the options without opening the desktop app:

```bash
./run.sh --help
```

`-h`, `--cli --help`, and `--cli -h` also display help and exit successfully. In `--cli` mode, help flags can also appear after other options, before `--`.

`--output`, `--level`, and `--target-mb` each require a following value. Missing or blank values produce an option-specific error and a nonzero exit status. Prefix output filenames that begin with `--` or equal `-h` with `./` so they are treated as values.

```bash
./run.sh --cli --output backup.zip --level 9 ./Documents ./notes.txt
```

For scripts or scheduled jobs, add `--quiet` to suppress compression progress on standard error:

```bash
./run.sh --cli --quiet --output backup.zip --level 9 ./Documents ./notes.txt
```

Successful quiet compression leaves standard error empty. Completion summaries and comparison tables still go to standard output, errors still go to standard error, and exit statuses are unchanged. `--quiet` takes no value and applies only to `--cli`; it is also accepted with `--dry-run`, which already has no progress output. Put the flag before `--`. To archive an input literally named `--quiet`, use `--cli --output backup.zip -- --quiet`.

To try to keep the archive under 25 MB:

```bash
./run.sh --cli --output upload.zip --target-mb 25 ./project-folder
```

`--target-mb` runs all ten ZIP levels and chooses the smallest verified output. A target value is best-effort and does not discard information.

Target sizes use decimal MB (1 MB = 1,000,000 bytes). The desktop and CLI accept decimal or scientific notation, such as `0.5` or `5e-1`, and round down fractions of a byte. Values must be at least `0.000001` MB (one byte) and less than `9223372036854.775808` MB, so the rounded byte count fits a Java `long`. Invalid values, including extreme exponents outside this range, produce a clear validation error before compression or preview creates output folders or replaces a destination.

Unknown options such as `--levle` or `-x` produce an error naming the option and a nonzero exit status before creating or replacing an archive or creating output folders. For literal input filenames beginning with `-`, use a `./` prefix or `--` before the input paths. Every argument after `--` is treated as a file or folder path:

```bash
./run.sh --cli --output backup.zip -- --level --output
```

CLI compression progress and successful archive-path summaries escape backslashes as `\\` and control characters as `\uXXXX`. For example, a newline in a filename displays as `\u000A`, keeping filenames from inserting extra status lines or terminal control sequences. This formatting affects console text only; source/output paths and stored ZIP names and bytes retain their existing behavior.

CLI error messages also display control characters as `\uXXXX`, including errors in compression, dry runs, inspection, and verification against originals. A rejected path or argument containing a newline, tab, or Escape character stays within its diagnostic line. Existing backslashes and already-escaped ZIP entry labels are retained. This changes error text only; exit statuses and file handling are unchanged.

## JSON reports for scripts

Add `--json` to any CLI mode to print **one JSON object followed by a newline** on standard output. Text summaries and tables remain the default. JSON is always written as UTF-8, including when the JVM's default character encoding differs. Progress and errors remain on standard error; `--quiet` can suppress compression progress as usual.

```bash
# Compare all levels, save a reproducible ZIP, and capture its complete results:
./run.sh --cli --json --quiet --compare --reproducible --output backup.zip ./project > compression.json

# Validate and describe the planned entries without creating an archive:
./run.sh --cli --json --dry-run --output backup.zip ./project > plan.json

# Verify an existing ZIP and report all entry metadata:
./run.sh --inspect --json backup.zip > inspection.json

# Compare the verified ZIP with the original inputs:
./run.sh --verify --json backup.zip ./project > verification.json
```

Use distinct paths for the ZIP and report files, and keep reports outside selected input folders. Shell redirection creates the report file before ByteShrink runs.

`--json` takes no value and must appear before `--`. Arguments after `--` remain literal paths, including a file named `--json`:

```bash
./run.sh --cli --json --quiet --output flags.zip -- --json
./run.sh --inspect --json -- --json
./run.sh --verify --json flags.zip -- --json
```

Help flags before `--` still print help text. Without `--json`, existing text output and exit statuses are preserved.

### Schema version 1

Every document contains `schemaVersion` (integer `1`), `operation` (`compress`, `preview`, `inspect`, or `verify`), and `archive` (the absolute archive path). JSON strings decode to literal filesystem paths and stored ZIP names, with quotes, backslashes, control characters, and Unicode represented using JSON string encoding. Source filenames containing literal backslashes still follow ByteShrink's existing ZIP-name cleaning rules.

| Operation | Other fields | Array contents |
|---|---|---|
| `compress` | `inputBytes`, `archiveBytes`, `bytesSaved`, `fileCount`, `directoryCount`, saved `level`, `targetBytes`, `targetMet`, `reproducible`, `trials` | Each trial has `level`, `archiveBytes`, `bytesSaved`, `targetMet`, and boolean `selected`. Exactly one trial is selected. |
| `preview` | `inputBytes`, `fileCount`, `directoryCount`, requested `level`, `targetBytes`, `compareLevels`, `reproducible`, `entries` | Each planned entry has `name`, absolute `source`, boolean `directory`, and `size` in bytes. Folder sizes are zero. |
| `inspect` | `archiveBytes`, `contentBytes`, `fileCount`, `directoryCount`, `entries` | Each verified entry has `name`, boolean `directory`, `size`, `compressedSize`, and unsigned integer `crc32`. |
| `verify` | `archiveBytes`, boolean `matches`, `matchedEntries`, `differences`, `entries` | Each entry has `name`, `status`, `source`, `sourceType`, `zipType`, `sourceBytes`, and `zipBytes`. |

`targetBytes` and `targetMet` are `null` when no target was requested. Savings can be negative. With a target, `targetMet` is a boolean for the saved ZIP and for each trial. Preview is metadata only and has no measured `archiveBytes` or target outcome. `compareLevels` is also true when a target implies all-level comparison.

Verification statuses are `MATCH`, `MISSING_FROM_ZIP`, `EXTRA_IN_ZIP`, `TYPE_MISMATCH`, and `CONTENT_MISMATCH`. Present types are `FILE` or `DIR`; an absent side has a `null` type and byte count. `source` is `null` for an extra ZIP entry. Names are compared using the same source-to-entry mapping as compression.

For example, a metadata-only preview of a five-byte file could return:

```json
{
  "schemaVersion": 1,
  "operation": "preview",
  "archive": "/absolute/backup.zip",
  "inputBytes": 5,
  "fileCount": 1,
  "directoryCount": 0,
  "level": 9,
  "targetBytes": null,
  "compareLevels": false,
  "reproducible": false,
  "entries": [
    {"name": "notes.txt", "source": "/absolute/notes.txt", "directory": false, "size": 5}
  ]
}
```

All byte counts and CRC values are JSON integers. Use an integer-capable parser for full 64-bit byte counts; JavaScript `Number` can round integers above 9,007,199,254,740,991. Consumers should read fields by name and tolerate additional fields. Reports are assembled in memory, so very large entry lists need additional memory for the JSON document.

Successful commands exit with status **0**. A completed verification with differences exits with status **1** and includes the full JSON report with `matches: false`. Validation, I/O, or integrity failures leave standard output empty and print an error to standard error. Inspection/verification syntax errors use status **2**; compression validation errors use status **1**. No error JSON is emitted. JSON reporting does not change compression settings, lossless verification, original-file protection, or the read-only behavior of preview/inspection/source verification.

## Compare levels and review the results

In the desktop app, select **Compare all levels and keep the smallest ZIP** to compare without entering a target size. Click **Create ZIP archive** to write and verify all ten levels. After compression, a resizable, read-only results table shows each tested level, full ZIP size in bytes, bytes saved, target status when applicable, and the **Saved ZIP** marker. Click column headings to sort sizes numerically. The summary identifies the output path and the compression level actually saved. Ordinary single-level runs show one verified candidate.

For the CLI:

```bash
./run.sh --cli --compare --output smallest.zip ./project-folder
```

`--compare` takes no value. It always tests levels 0–9, even if `--level` is also supplied. The level value must still be valid; it controls compression only when neither comparison nor a target is requested. A target already implies comparison, so `--target-mb` produces the same per-level report without needing `--compare`. Supplying both options still makes exactly ten attempts.

After the normal success summary, a comparison prints tab-separated columns: `LEVEL`, `ZIP_BYTES`, `SAVED_BYTES`, `TARGET`, and `SELECTED`. `TARGET` is `n/a` without a target, or `met` / `over`; exactly one row is marked `yes` under `SELECTED`. Sizes include ZIP headers and metadata. Negative saved bytes mean the ZIP is larger than the input. Every listed candidate has passed entry, size, and CRC verification.

The smallest verified ZIP is saved; equal sizes keep the first tested level (the lowest level in a full comparison). Other candidate files are deleted, while their sizes remain in the report. To create a different listed level, rerun with `--level n` and omit both `--compare` and `--target-mb`. Cancellation, validation failure, or detected source changes abort the operation and preserve any previous destination; temporary candidates are removed.

Comparison can also be previewed without writing candidates or output folders:

```bash
./run.sh --cli --compare --dry-run --output smallest.zip ./project-folder
```

The preview describes the all-level mode and planned entries; actual candidate sizes are available only after compression. Comparison cannot guarantee an arbitrary target size or a reduction for already-compressed input, and no alternate candidate archives are retained.

## Create reproducible ZIPs

Enable **Reproducible ZIP (sorted entries, fixed timestamps)** in the desktop app, or add `--reproducible` in CLI compression mode. ByteShrink sorts entries by their case-sensitive ZIP names using Java String order and stores every file/folder timestamp as **2000-01-01 00:00**, a fixed local ZIP time without a timezone tag. Preview and completion reports identify this mode. Original names, contents, and filesystem timestamps are unchanged; source safety checks and full ZIP verification still apply.

```bash
# A fixed level for repeatable build artifacts:
./run.sh --cli --reproducible --output release.zip --level 6 ./project-folder

# Compare all ten levels using the same reproducible layout:
./run.sh --cli --reproducible --compare --output smallest.zip ./project-folder

# Combine reproducibility with a best-effort target:
./run.sh --cli --reproducible --target-mb 25 --output upload.zip ./project-folder

# Review sorted entries and the timestamp policy without writing files:
./run.sh --cli --reproducible --dry-run --output release.zip ./project-folder
```

`--reproducible` takes no value and must appear before `--`. An input literally named `--reproducible` can still be archived with `--cli --output backup.zip -- --reproducible`. This flag applies to compression and preview; inspection and source verification can read reproducible ZIPs without a special option.

Byte-for-byte repeatability requires the same ZIP entry names, types, contents, compression level/settings, and Java ZIP/Deflate implementation. Different source modification times, filesystem traversal orders, and JVM timezones do not affect this mode's stored layout. Keep the same selection order for duplicate root names so their suffixes refer to the same originals. ZIP/Deflate bytes can differ across JDK or compression-library versions. Keep inputs stable during each run; this mode does not create a filesystem snapshot or guarantee a target size.

This option intentionally replaces stored source timestamps with the fixed date; it does not preserve original timestamps for later extraction. Without the option, ByteShrink continues storing available source timestamps. Reproducible mode does not sort or rename the original files, add payload transformations, or retain alternate candidate archives.

## Preview before creating a ZIP

In the desktop app, add inputs, choose an output path and compression settings, then click **Preview ZIP…**. Scanning runs in the background with **Cancel** support. The resizable, read-only preview lists each planned ZIP entry, its file/folder type, its uncompressed size, and its absolute source path. Click column headings to sort, including sorting sizes numerically. The summary shows file/folder counts, total uncompressed bytes, and the selected level or all-level comparison/target mode.

Use **Find entry or source** to search displayed entry names and source paths without scanning again. Matching ignores case and treats punctuation literally; the visible-entry count updates as you type. **Clear** restores all rows and preserves the chosen sort order. Searching changes only the table view: all planned entries remain included in compression, and summary counts and sizes still describe the full plan.

Preview uses the same planning and input-file protection as compression: overlapping selections are deduplicated, duplicate root names receive the same suffixes, empty folders are included, unsupported links and duplicate ZIP entry names are rejected, and the chosen output is omitted when it is inside a selected folder. No ZIPs, temporary archives, or output folders are created, and an existing destination stays untouched. Preview does not ask to replace an existing file. **Create ZIP archive** performs the normal replacement confirmation and compression afterwards.

For scripts and headless systems, add `--dry-run` to the compression command:

```bash
./run.sh --cli --dry-run --output backup.zip --level 9 ./Documents ./notes.txt
```

To preview a target-size search:

```bash
./run.sh --cli --dry-run --output upload.zip --target-mb 25 ./project-folder
```

`--output` is required even for a dry run so ByteShrink can validate the destination and exclude it from selected folders. Successful previews exit with status 0 and print a summary followed by tab-separated columns: `TYPE`, `SIZE_BYTES`, `ENTRY`, and `SOURCE`. Validation errors exit with status 1. Folder sizes are zero; the total counts file content bytes. Control characters and backslashes are escaped for display. Use `--` before literal input filenames such as `--dry-run`, as with normal compression.

Remove `--dry-run` from the command to create the archive. Preview reads metadata only: it does not read or verify file contents, estimate compressed size, determine whether a target can be met, or test destination writability. It is a point-in-time view, not a filesystem snapshot. Compression always scans and validates inputs again, so later changes may alter the plan or cause a safe failure. The resulting ZIP still undergoes full entry, size, and CRC verification before replacing the destination.

## Inspect and verify an existing ZIP

In the desktop app, click **Inspect ZIP…** and choose an archive. ByteShrink reads and verifies all entries, then opens a resizable, read-only table showing entry names, file/folder types, uncompressed sizes, compressed sizes, and CRC-32 checksums. Click column headings to sort the results, including sorting sizes numerically. The summary shows file and folder counts, total content size, and ZIP size.

Use **Find entry** to filter the verified table by name without repeating inspection. Matching ignores case and treats punctuation literally. The **Show** selector switches between **All entries**, **Files only**, and **Folders only**, and combines with the name search: for example, search for `docs/` and choose **Files only** to show matching files without folder rows. The visible-entry count updates with either filter. **Clear** resets both filters, restores all entries, and preserves the chosen sort order. Summary sizes and counts always describe the full archive.

Inspection runs in the background with progress and **Cancel** support. It does not use the compression input list or output location. No contents are extracted, and the archive and original files stay unchanged on success, cancellation, or verification failure.

For scripts or a headless system:

```bash
./run.sh --inspect backup.zip
```

Or inspect a built JAR without rebuilding:

```bash
java -jar build/byteshrink.jar --inspect backup.zip
```

Use the optional `--` separator to inspect a ZIP whose filename looks like an option. For example, to verify an archive literally named `--help`:

```bash
./run.sh --inspect -- --help
```

Exactly one path must follow the separator, and it is treated literally, including names such as `-h` or `--`. Without the separator, `--inspect --help` still displays help.

`--inspect` is a standalone mode. Compression options such as `--output`, `--level`, and `--target-mb` do not apply to it. Successful inspection exits with status 0 and prints a summary followed by tab-separated columns: `TYPE`, `SIZE_BYTES`, `COMPRESSED_BYTES`, `CRC32`, and `ENTRY`. Errors exit with status 1; missing or extra inspection arguments exit with status 2. `--inspect --help` displays help.

Verification reads every uncompressed byte and checks it against the ZIP's declared size and CRC, including empty entries and folder entries. Duplicate entry names, incomplete metadata, CRC/size mismatches, and archives changed during inspection are rejected. Archive paths in the desktop summary and CLI, and entry names in both reports, display backslashes as `\\` and control characters as `\uXXXX` (for example, a newline displays as `\u000A`). This formatting does not rename the archive or change its stored entry names.

Inspection supports ZIP formats readable by Java's standard ZIP library, including stored and Deflate entries. Encrypted ZIPs, split archives, and other unsupported compression methods cannot be verified. Full verification can take time for large archives; it streams contents through a fixed-size buffer. CRC-32 checks detect accidental corruption, not authenticity, and inspection does not repair an archive.

## Verify a ZIP against original files

ZIP inspection checks the archive's own size and CRC metadata. **Verify with inputs…** also checks that its entries match the original files and folders you select. It first verifies every ZIP entry, then compares corresponding file contents byte for byte, including empty files. It reports missing entries, extra entries, file/folder type differences, and changed contents. Neither side is extracted, rewritten, renamed, or repaired.

In the desktop app, add the originals to the input list, click **Verify with inputs…**, and choose the existing ZIP. Compression level, target, and output fields are not used. Verification runs in the background with **Cancel** support. The resizable, read-only report lists each entry's status, source/ZIP types, and uncompressed byte counts. Sort byte columns numerically or select **Show differences only**; filtering keeps the full comparison and summary intact.

Use **Find entry** to search displayed entry names with literal, case-insensitive text, including escaped names such as `\u000A` for a newline. Search combines with **Show differences only**, and the visible-entry count updates as you type. **Clear** resets both filters, restores all rows, and preserves the selected sort order. Searching changes only the report view; it does not repeat verification or change its results, summary counts, or files.

For scripts and headless systems:

```bash
./run.sh --verify backup.zip ./Documents ./notes.txt

# Or use the existing build without rebuilding:
java -jar build/byteshrink.jar --verify backup.zip ./Documents ./notes.txt
```

Use the same top-level selections used to create the archive. Folder roots are included in entry names, overlapping selections are deduplicated, and duplicate root names use the usual suffixes; keep the selection order when duplicate names are involved. A ZIP inside a selected folder is omitted from the source plan. Empty folders and explicit directory entries are compared too: a ZIP that omits directory entries can report missing folders even when its file bytes match. Compression level, timestamps stored in the ZIP, and permissions are not compared.

Verification is a standalone mode. Use `--verify --help` or `--verify -h` for help. Compression options are not accepted. Use `--` before literal paths that look like options, either before the archive or before the input paths:

```bash
# A ZIP named --help containing an original file named --compare:
./run.sh --verify -- --help --compare

# An ordinary archive with an original file named --help:
./run.sh --verify backup.zip -- --help
```

Completed comparisons print a summary and tab-separated columns: `STATUS`, `SOURCE_TYPE`, `ZIP_TYPE`, `SOURCE_BYTES`, `ZIP_BYTES`, and `ENTRY`. Sizes are uncompressed content bytes; source folders have zero bytes, while ZIP folders show any stored payload size. A missing side is displayed as `-`. Names and progress messages escape control characters and backslashes for literal display.

| Status | Meaning |
|---|---|
| `MATCH` | Both sides have the same entry type and, for files, identical bytes. |
| `MISSING_FROM_ZIP` | A planned source entry is absent from the ZIP. |
| `EXTRA_IN_ZIP` | A ZIP entry is absent from the source plan. |
| `TYPE_MISMATCH` | One side is a file and the other is a folder. |
| `CONTENT_MISMATCH` | Content lengths or file bytes differ; source folders have zero content bytes. |

Exit status is **0** when all entries match, **1** for a completed comparison with differences or a verification/I/O error, and **2** for invalid command syntax. A completed mismatch includes the report; corruption, unavailable inputs, or detected changes abort without printing a completed comparison. Ambiguous ZIPs containing both a file and folder at the same entry path are rejected. Symbolic-link inputs and unsupported ZIP formats follow the existing compression and inspection restrictions.

Verification streams through fixed-size buffers. Matching files require reading the ZIP once for integrity and again for comparison, plus reading the originals; large archives can take time. Source and ZIP type, identity, size, and modification-time checks detect changes during the run, including checks before returning the result. Keep both sides stable. This is not a filesystem snapshot: metadata-preserving changes during reads, additions between planning and metadata capture, and changes after the final check may not be detected. A match confirms the selected entry names, types, and bytes observed during this run; it does not establish authenticity or restore metadata.

## Use the Java service

`ArchiveService.compress` accepts a `null` progress listener for silent use in single-level, comparison, and target-size modes. The last argument is an optional cancellation supplier; passing `null` still allows cancellation by thread interruption.

```java
import dev.nath.byteshrink.ArchiveService;
import dev.nath.byteshrink.ArchiveSourceVerifier;
import java.nio.file.Path;
import java.util.List;

var result = new ArchiveService().compress(
        List.of(Path.of("notes.txt")), Path.of("backup.zip"), 9, null, null, null);

var verification = new ArchiveSourceVerifier().verify(
        List.of(Path.of("notes.txt")), Path.of("backup.zip"), null, null);
System.out.println(verification.matches());

// New overload: compareLevels=false, reproducible=true.
var repeatable = new ArchiveService().compress(
        List.of(Path.of("notes.txt")), Path.of("repeatable.zip"), 6, null, false, true, null, null);
var planned = new ArchiveService().preview(
        List.of(Path.of("notes.txt")), Path.of("repeatable.zip"), 6, null, false, true, null);
```

The new compression and preview overloads accept `compareLevels` followed by `reproducible`. `Result.reproducible()` and `Preview.reproducible()` record the requested layout. Existing overloads and result/preview constructors keep reproducibility disabled by default.

`ArchiveSourceVerifier.verify` accepts an optional status-message listener and cancellation supplier. Thread interruption always cancels. Its immutable result contains every matched or different entry, with `matchedEntries()` and `differences()` counts; errors and cancellation return no completed result.

## Build and test

```bash
./build.sh
./test.sh
```

The integration check compresses text and random binary data, checks that the entries round-trip byte for byte, and checks that an impossible target is reported accurately.
Service checks also cover omitted progress callbacks across compression modes, empty-folder preservation, and cancellation without replacing an existing destination or leaving temporary archives.
Selected-ZIP safety checks inject a CRC mismatch, a valid ZIP comment that changes the recorded archive size, or shortened/enlarged file contents with valid ZIP metadata and padding that preserves the total archive size. They cover single-level, comparison, and target-size runs with new/existing destinations, cancellation during the final streaming recheck, unchanged original/destination bytes and modification times, and temporary-file cleanup.
Folder-entry checks corrupt a folder CRC or insert a valid nonempty folder payload while retaining the same ZIP byte count. They cover all compression modes and both source/reproducible timestamp policies, checking source-folder preservation, new/existing destination safety, and cleanup.
Changed-input checks grow a file during writing, edit a nested file between target-size candidates, and remove a file after ZIP verification; each case checks both new and existing destinations, source safety, and temporary-archive cleanup.
Headless Swing checks also cover removing single, adjacent, separated, and all input selections, plus removing an empty selection.
The built JAR is checked in a headless environment with help flags, unsupported launch arguments, missing option values, unknown options, preservation of existing outputs on argument errors, and input filenames that look like options.
Quiet-mode checks capture standard output and error separately across single-level, comparison, target-size, reproducible, and dry-run commands. They check identical ZIP bytes and summaries, lossless contents, visible errors, literal `--quiet` filenames, unchanged original/destination bytes and modification times, and no output folders or temporary files on invalid commands.
On Unix filesystems, CLI display checks use source and archive filenames containing literal backslashes, tabs, newlines, carriage returns, and Escape characters. They verify escaped progress and success summaries, unchanged source/archive bytes and modification times, no extraction or renaming, and byte-for-byte ZIP contents.
Error-display checks capture the built JAR's standard output and error separately for malformed arguments and missing paths across compression, dry runs, inspection, and source verification. They cover tabs, newlines, carriage returns, Escape, DEL, and C1 controls, preserve already-escaped ZIP labels and literal backslashes, and check unchanged originals/archive bytes and modification times with no new output folders or temporary files.
Target-size checks cover decimal/scientific notation, fractional-byte rounding, one-byte and maximum byte counts, malformed values, and extreme exponents. Packaged CLI checks run with a 32 MB heap and verify prompt errors in compression and dry-run modes, unchanged source/destination bytes and modification times, no output folders on invalid targets, and a lossless round trip for a valid target.
Inspector checks cover ZIPs created independently and by ByteShrink, Unicode/control-character names, empty ZIPs/files/folders, corrupt payloads, duplicate entries, cancellation, changed archives, no extraction or archive modification, escaped desktop archive-path summaries with unchanged ZIP bytes and modification times, the desktop table with combined name/type filters and reset behaviour, literal option-like archive filenames, and success/error behaviour through the built JAR.
Preview checks compare file hashes, modification times, and folder trees before and after successful, invalid, and cancelled previews. They cover duplicate/overlapping roots, source-to-entry mapping, symbolic-link aliases, unsupported nested links, preflight name collisions, literal-backslash names and real folder boundaries, read-only desktop sorting and name/source search, Unicode/control-character display, the packaged `--dry-run` CLI, byte-for-byte agreement with the actual ZIP, and fresh scans after inputs change.
Comparison checks cross-check all ten reported sizes against independently created single-level ZIPs, verify the selected ZIP byte for byte, exercise equal-size tie selection and target outcomes, and check immutable results, read-only desktop sorting, packaged CLI reports, no-write previews, literal flag filenames, cancellation, changed-source safety, and temporary-file cleanup.
Source-verification checks cover all-level ByteShrink ZIPs and independently written ZIPs, Unicode and empty entries, overlapping/duplicate inputs, archive exclusion, all five status codes, same-size/same-mtime edits beyond two buffers, corrupt extra entries, conflicting paths, unsupported links, initial/streaming cancellation and interruption, changing originals and archives, immutable results, headless table sorting and combined name/difference filtering, literal punctuation and escaped/Unicode names, reset behavior, and packaged CLI exit codes and literal filenames. File hashes, modification times, and folder trees check that successful, mismatched, cancelled, and failed reads and report searches preserve data and do not extract or create files.
Reproducibility checks compare complete ZIP bytes from equivalent source trees with different creation/selection orders and timestamps, then rebuild in single-level, comparison, and target-size modes. They verify fixed entry times and sorted names, byte-for-byte source agreement, no-write previews, legacy defaults and constructors, read-only desktop reports, packaged CLI output across UTC/Auckland/Los Angeles JVM timezones, literal flag filenames, invalid arguments, cancellation, changing-input safety, and temporary-file cleanup.
JSON checks independently decode every report type, check the versioned field contract, exact 64-bit integers, null values, unsigned CRCs, escaped text and Unicode, and all five verification statuses. Packaged JAR checks run with a US-ASCII default JVM encoding to verify UTF-8 JSON, default text output, single-level/all-level/target/reproducible byte identity, no-write previews and verification, literal `--json` filenames, help, syntax and integrity failures, exit codes, unchanged original/archive bytes and modification times, and no temporary files left behind. The JSON suite is included in `./test.sh` and requires no third-party libraries or extra runtimes.

## ZIP level guide

| Level | Meaning |
|---:|---|
| 0 | Store files without compression |
| 1–2 | Faster, lighter compression |
| 3–6 | Balanced |
| 7–9 | Stronger compression, usually slower |

Compression levels are choices within ZIP/Deflate. They do not produce a guaranteed ratio or exact output size.
