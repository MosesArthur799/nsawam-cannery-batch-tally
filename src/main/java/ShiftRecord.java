import java.util.Objects;

/**
 * Immutable domain record representing one production run entry in a shift log.
 */
public record ShiftRecord(String lineId, String runId, RunType runType, long cases) {

    public ShiftRecord {
        Objects.requireNonNull(lineId, "lineId must not be null");
        if (lineId.isBlank()) {
            throw new IllegalArgumentException("lineId must not be blank");
        }
        Objects.requireNonNull(runId, "runId must not be null");
        if (runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        Objects.requireNonNull(runType, "runType must not be null");
        if (cases < 0) {
            throw new IllegalArgumentException("cases must not be negative, got: " + cases);
        }
    }
}
