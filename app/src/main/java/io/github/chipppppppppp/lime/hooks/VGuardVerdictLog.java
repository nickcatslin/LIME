package io.github.chipppppppppp.lime.hooks;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns the V-Key (VGuard) log records LINE Pay hands to its logger into one summary line.
 *
 * security/c$b#invokeSuspend adds one record per detection to a list, joins the list with ", " and
 * sends the result to the logger (security/c.java:288), then sends a second record with the verdict
 * (security/c.java:339):
 *
 *   "[THREAT]-<detection>  [THREAT_CODE]-<code>  [PACKAGE_NAME]-<packages>  [TID]-<id>
 *    [MODEL]-<model>, [THREAT]-...", "[THREAT_BLOCK_RESULT]-<verdict>"
 *
 * A field value runs to the bracket of the field that follows it, and a label is always matched
 * whole, so a record stays readable when the separator changes and a label that is the prefix of
 * another one ("[THREAT]-" against "[THREAT_CODE]-") is never read into itself. A record is read
 * only while the fields that close it are there, because without them the value of the last field
 * it carries would run to the end of the record. A field a record does not carry is reported as
 * unknown instead of being guessed.
 *
 * Nothing here touches Xposed on purpose: the class only turns Strings into a String, so a plain
 * unit test can feed it exactly what the logger receives.
 */
final class VGuardVerdictLog {
    // Looked up as the literal "[THREAT]-": "[THREAT" would also open "[THREAT_CODE]-" and
    // "[THREAT_BLOCK_RESULT]-", and the body of a record would then start inside its own label.
    private static final String DETECTION_FIELD = "[THREAT]-";
    private static final String THREAT_CODE_FIELD = "[THREAT_CODE]-";
    private static final String PACKAGE_NAME_FIELD = "[PACKAGE_NAME]-";
    private static final String BLOCK_RESULT_FIELD = "[THREAT_BLOCK_RESULT]-";

    // The package list is as long as the installed app list, so the detail switch reports how many
    // packages a detection was made for and never the names themselves.
    private static final String PACKAGES_SEPARATOR = ", ";
    // A package name is a dot separated identifier that never starts with a digit, so a value that
    // is a version number instead of a list of packages does not match it.
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)*");
    private static final Pattern SAFE_DETECTION = Pattern.compile("[\\p{L}\\p{N}_ -]+");
    private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern SAFE_VERDICT = Pattern.compile("(?i:BLOCK|WARNING|INIT)");
    private static final String MASKED = "<masked>";
    private static final String PACKAGES_MASKED = "<%d packages masked>";
    private static final String PACKAGES_MASKED_ONE = "<1 package masked>";
    private static final String UNKNOWN_FIELD = "<unknown>";
    private static final String UNRECOGNISED_RECORD = "<unrecognised V-Key log record, %d characters>";

    private VGuardVerdictLog() {
    }

    static String summarizeIfEnabled(String record, boolean enabled) {
        return enabled ? summarize(record, true) : "";
    }

    /**
     * @param record   the log record the logger received: the detections and the verdict together
     * @param detailed add how many packages each detection was made for; the names stay out of it
     * @return one line for the log, "" when {@code record} is null, and a length report when nothing
     *         in it could be recognised, so that an unknown format is never echoed back
     */
    static String summarize(String record, boolean detailed) {
        if (record == null)
            return "";

        List<Detection> detections = parseDetections(record);
        String blockResult = field(record, BLOCK_RESULT_FIELD);

        StringBuilder summary = new StringBuilder();
        for (Detection detection : detections) {
            append(summary, "detection=", detection.detection);
            append(summary, "code=", detection.code);
            if (detailed)
                append(summary, "packages=", maskPackages(detection.packages));
        }
        if (!blockResult.isEmpty())
            append(summary, "block=", SAFE_VERDICT.matcher(blockResult).matches() ? blockResult : MASKED);

        // Only a record the parser could not read at all is reported by its length: a line that
        // carries the verdict alone holds no detection, and the verdict is a result on its own.
        if (detections.isEmpty() && blockResult.isEmpty())
            return String.format(UNRECOGNISED_RECORD, record.length());

        return "V-Key: " + summary;
    }

    private static void append(StringBuilder summary, String label, String value) {
        // The caller writes the "V-Key: " prefix, so the first field needs neither a comma nor a
        // space and the fields after it are separated by a comma and a space.
        if (summary.length() > 0)
            summary.append(", ");
        summary.append(label).append(value);
    }

    /** One {@link Detection} per record the parser could read, in the order the log holds them. */
    static List<Detection> parseDetections(String record) {
        List<Detection> detections = new ArrayList<>();
        if (record == null)
            return detections;

        for (String segment : segments(record)) {
            Detection detection = new Detection(segment);
            if (detection.readable)
                detections.add(detection);
        }

        return detections;
    }

    /**
     * The text of every detection record the log holds, its {@link #DETECTION_FIELD} label included
     * and the record separator left out. The verdict is a record of its own and holds no detection,
     * so the segment of the last detection stops where it opens.
     */
    private static List<String> segments(String record) {
        List<String> segments = new ArrayList<>();
        int from = record.indexOf(DETECTION_FIELD);
        while (from >= 0) {
            int after = from + DETECTION_FIELD.length();
            int next = record.indexOf(DETECTION_FIELD, after);
            int verdict = record.indexOf(BLOCK_RESULT_FIELD, after);
            int to = next >= 0 ? next : verdict >= 0 ? verdict : record.length();
            segments.add(record.substring(from, to));
            if (next < 0)
                break;
            from = next;
        }

        return segments;
    }

    /** The value of {@code field}, ending at the bracket of the field that follows it. */
    private static String field(String record, String field) {
        int from = record.indexOf(field);
        if (from < 0)
            return "";
        int valueFrom = from + field.length();
        int valueTo = record.indexOf('[', valueFrom);
        return record.substring(valueFrom, valueTo < 0 ? record.length() : valueTo).trim();
    }

    /**
     * How many packages one record was made for, and nothing else: a log that is read on a device
     * other than the one that wrote it must not carry the installed app list, so the detail switch
     * answers the count and the names stay out of the log.
     *
     * @param packages the value the record carries for the package field, {@link #UNKNOWN_FIELD}
     *                 when the record carries none
     * @return the count of the packages it holds, or {@link #MASKED} when the value is not a list of
     *         package names at all and may carry a field the LINE update added
     */
    private static String maskPackages(String packages) {
        if (UNKNOWN_FIELD.equals(packages))
            return UNKNOWN_FIELD;

        String[] names = packages.split(Pattern.quote(PACKAGES_SEPARATOR));
        for (String name : names)
            if (!PACKAGE_NAME.matcher(name).matches())
                // A list that is not a list of package names at all is masked as a whole: it may
                // carry a field that arrived with the LINE update, and echoing it back would leak it.
                return MASKED;

        return names.length == 1 ? PACKAGES_MASKED_ONE : String.format(PACKAGES_MASKED, names.length);
    }

    private static String known(String value) {
        return value.isEmpty() ? UNKNOWN_FIELD : value;
    }

    /**
     * One detection record: the detection, its threat code and the packages it was reported for.
     *
     * @param segment one record of the log, its {@link #DETECTION_FIELD} label included
     */
    static final class Detection {
        // The record ends with these two, and security/c.java:279-286 always builds them. Their
        // absence is the only way to tell a record that was truncated or reformatted from one whose
        // last field simply runs to the end of the record.
        private static final String[] CLOSING_FIELDS = { "[TID]-", "[MODEL]-" };

        final String detection;
        final String code;
        final String packages;
        /** False when the record carries neither field that closes it, so nothing in it is read. */
        final boolean readable;

        Detection(String segment) {
            readable = closes(segment);
            detection = readable ? safeField(field(segment, DETECTION_FIELD), SAFE_DETECTION) : UNKNOWN_FIELD;
            code = readable ? safeField(field(segment, THREAT_CODE_FIELD), SAFE_CODE) : UNKNOWN_FIELD;
            packages = readable ? known(field(segment, PACKAGE_NAME_FIELD)) : UNKNOWN_FIELD;
        }

        private static boolean closes(String segment) {
            for (String field : CLOSING_FIELDS)
                if (segment.indexOf(field) < 0)
                    return false;
            return true;
        }
    }

    private static String safeField(String value, Pattern allowed) {
        if (value.isEmpty()) return UNKNOWN_FIELD;
        return allowed.matcher(value).matches() ? value : MASKED;
    }
}
