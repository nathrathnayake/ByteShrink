package dev.nath.byteshrink;

/** Literal, single-line display of file paths and ZIP entry names. */
final class ArchiveText {
    static final String REPRODUCIBLE_LAYOUT = "Reproducible ZIP: sorted entries; timestamps 2000-01-01 00:00.";

    private ArchiveText() {}

    static String escape(String value) {
        return escape(value, true);
    }

    /** Error messages may already contain escaped paths; retain those literal backslashes. */
    static String errorMessage(Throwable error) {
        return escape(String.valueOf(error.getMessage()), false);
    }

    private static String escape(String value, boolean escapeBackslashes) {
        StringBuilder result = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (escapeBackslashes && c == '\\') result.append("\\\\");
            else if (Character.isISOControl(c)) result.append(String.format("\\u%04X", (int) c));
            else result.append(c);
        }
        return result.toString();
    }
}
