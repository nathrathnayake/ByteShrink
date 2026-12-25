package dev.nath.byteshrink;

import java.util.LinkedHashMap;
import java.util.Map;

/** Versioned JSON reports; serialization performs no file I/O and retains literal names. */
final class ArchiveJson {
    private ArchiveJson() {}

    static String compression(ArchiveService.Result result) {
        var trials = result.trials().stream().map(trial -> fields(
                "level", trial.level(), "archiveBytes", trial.archiveBytes(),
                "bytesSaved", result.inputBytes() - trial.archiveBytes(),
                "targetMet", result.targetBytes() == null ? null : trial.archiveBytes() <= result.targetBytes(),
                "selected", trial.level() == result.level())).toList();
        return report("compress", "archive", result.archive().toString(),
                "inputBytes", result.inputBytes(), "archiveBytes", result.archiveBytes(), "bytesSaved", result.bytesSaved(),
                "fileCount", result.fileCount(), "directoryCount", result.directoryCount(), "level", result.level(),
                "targetBytes", result.targetBytes(), "targetMet", result.targetBytes() == null ? null : result.targetMet(),
                "reproducible", result.reproducible(), "trials", trials);
    }

    static String preview(ArchiveService.Preview preview) {
        var entries = preview.entries().stream().map(entry -> fields(
                "name", entry.entryName(), "source", entry.source().toString(),
                "directory", entry.directory(), "size", entry.size())).toList();
        return report("preview", "archive", preview.archive().toString(), "inputBytes", preview.inputBytes(),
                "fileCount", preview.fileCount(), "directoryCount", preview.directoryCount(), "level", preview.level(),
                "targetBytes", preview.targetBytes(), "compareLevels", preview.compareLevels(),
                "reproducible", preview.reproducible(), "entries", entries);
    }

    static String inspection(ArchiveInspector.Result result) {
        var entries = result.entries().stream().map(entry -> fields(
                "name", entry.name(), "directory", entry.directory(), "size", entry.size(),
                "compressedSize", entry.compressedSize(), "crc32", entry.crc32())).toList();
        return report("inspect", "archive", result.archive().toString(), "archiveBytes", result.archiveBytes(),
                "contentBytes", result.contentBytes(), "fileCount", result.fileCount(),
                "directoryCount", result.directoryCount(), "entries", entries);
    }

    static String verification(ArchiveSourceVerifier.Result result) {
        var entries = result.entries().stream().map(entry -> fields(
                "name", entry.name(), "status", entry.status().name(),
                "source", entry.source() == null ? null : entry.source().source().toString(),
                "sourceType", entry.source() == null ? null : entry.sourceType(),
                "zipType", entry.archived() == null ? null : entry.zipType(),
                "sourceBytes", entry.sourceBytes(), "zipBytes", entry.zipBytes())).toList();
        return report("verify", "archive", result.archive().toString(), "archiveBytes", result.archiveBytes(),
                "matches", result.matches(), "matchedEntries", result.matchedEntries(),
                "differences", result.differences(), "entries", entries);
    }

    private static String report(String operation, Object... values) {
        Map<String, Object> document = fields("schemaVersion", 1, "operation", operation);
        document.putAll(fields(values));
        StringBuilder json = new StringBuilder();
        append(json, document);
        return json.toString();
    }

    private static Map<String, Object> fields(Object... values) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) fields.put((String) values[index], values[index + 1]);
        return fields;
    }

    private static void append(StringBuilder json, Object value) {
        if (value == null) json.append("null");
        else if (value instanceof String text) appendString(json, text);
        else if (value instanceof Boolean || value instanceof Integer || value instanceof Long) json.append(value);
        else if (value instanceof Map<?, ?> object) {
            json.append('{');
            boolean first = true;
            for (var field : object.entrySet()) {
                if (!first) json.append(',');
                first = false;
                appendString(json, (String) field.getKey());
                json.append(':');
                append(json, field.getValue());
            }
            json.append('}');
        } else if (value instanceof Iterable<?> array) {
            json.append('[');
            boolean first = true;
            for (Object element : array) {
                if (!first) json.append(',');
                first = false;
                append(json, element);
            }
            json.append(']');
        } else throw new IllegalArgumentException("Unsupported JSON report value.");
    }

    private static void appendString(StringBuilder json, String text) {
        json.append('"');
        for (char character : text.toCharArray()) {
            switch (character) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (Character.isISOControl(character) || Character.isSurrogate(character)
                            || character == '\u2028' || character == '\u2029') {
                        json.append(String.format("\\u%04X", (int) character));
                    } else json.append(character);
                }
            }
        }
        json.append('"');
    }
}
