package dev.nath.byteshrink;

/** Literal, single-line display of file paths and ZIP entry names. */
final class ArchiveText {
    static final String REPRODUCIBLE_LAYOUT = "Reproducible ZIP: sorted entries; timestamps 2000-01-01 00:00.";

    private ArchiveText() {}

    static String escape(String value) {
        StringBuilder result = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (c == '\\') result.append("\\\\");
            else if (Character.isISOControl(c)) result.append(String.format("\\u%04X", (int) c));
            else result.append(c);
        }
        return result.toString();
    }
}
