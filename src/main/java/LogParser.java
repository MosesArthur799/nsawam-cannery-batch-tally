import java.util.Objects;
import java.util.Optional;

/**
 * Stateless CSV parser for Nsawam Cannery shift log lines.
 * Expected format: {@code <lineId>,<runId>,<runType>,<cases>}.
 */
public final class LogParser {

    private static final String CSV_DELIMITER = ",";
    private static final int EXPECTED_FIELD_COUNT = 4;
    private static final int SPLIT_KEEP_TRAILING_EMPTY = -1;
    private static final int LINE_ID_INDEX = 0;
    private static final int RUN_ID_INDEX = 1;
    private static final int RUN_TYPE_INDEX = 2;
    private static final int CASES_INDEX = 3;

    private LogParser() {}

    /**
     * Parses a single line from a shift log file.
     * Blank lines are ignored and return {@link Optional#empty()}.
     *
     * @param line       raw line text
     * @param sourceName file name used in error diagnostics
     * @param lineNumber 1-based line number used in error diagnostics
     * @return parsed {@link ShiftRecord}, or empty for a blank line
     * @throws NullPointerException     if {@code sourceName} is null
     * @throws IllegalArgumentException if {@code sourceName} is blank, {@code lineNumber < 1},
     *                                  the row is malformed, or field values are invalid
     */
    public static Optional<ShiftRecord> parseLine(String line, String sourceName, int lineNumber) {
        Objects.requireNonNull(sourceName, "sourceName must not be null");
        if (sourceName.isBlank()) {
            throw new IllegalArgumentException("sourceName must not be blank");
        }
        if (lineNumber < 1) {
            throw new IllegalArgumentException("lineNumber must be >= 1, got: " + lineNumber);
        }
        if (line == null || line.isBlank()) {
            return Optional.empty();
        }

        String[] parts = line.split(CSV_DELIMITER, SPLIT_KEEP_TRAILING_EMPTY);
        if (parts.length != EXPECTED_FIELD_COUNT) {
            throw new IllegalArgumentException(
                    "Malformed record in " + sourceName + " at line " + lineNumber
                            + ": expected " + EXPECTED_FIELD_COUNT + " fields, found " + parts.length
                            + " (offending row: '" + line + "')");
        }

        try {
            String lineId = parts[LINE_ID_INDEX].trim();
            String runId = parts[RUN_ID_INDEX].trim();
            RunType runType = RunType.parse(parts[RUN_TYPE_INDEX]);
            long cases = parseCases(parts[CASES_INDEX].trim());
            return Optional.of(new ShiftRecord(lineId, runId, runType, cases));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Invalid record in " + sourceName + " at line " + lineNumber
                            + " (offending row: '" + line + "'): " + e.getMessage(), e);
        }
    }

    private static long parseCases(String rawCases) {
        try {
            return Long.parseLong(rawCases);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("cases must be a whole number, got: '" + rawCases + "'", e);
        }
    }
}
