/**
 * Represents the classification of a production run at Nsawam Cannery.
 * Sealed so that adding new run types (such as Rework) forces every switch
 * expression across the codebase to handle the new variant at compile time.
 */
public sealed interface RunType permits RunType.Standard, RunType.QualityHold {

    String STANDARD_TOKEN = "STANDARD";
    String QUALITY_HOLD_TOKEN = "QUALITY_HOLD";

    record Standard() implements RunType {}

    record QualityHold() implements RunType {}

    /**
     * Returns the canonical CSV token for this {@link RunType}.
     */
    default String csvToken() {
        return switch (this) {
            case Standard s -> STANDARD_TOKEN;
            case QualityHold q -> QUALITY_HOLD_TOKEN;
        };
    }

    /**
     * Parses a raw CSV run-type token into its corresponding {@link RunType}.
     *
     * @param raw the raw field text from a shift log record
     * @return the matching {@link RunType} instance
     * @throws IllegalArgumentException if {@code raw} is null, blank, or unrecognized
     */
    static RunType parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Run type must not be null");
        }
        if (raw.isBlank()) {
            throw new IllegalArgumentException("Run type must not be blank");
        }
        return switch (raw.trim()) {
            case STANDARD_TOKEN -> new Standard();
            case QUALITY_HOLD_TOKEN -> new QualityHold();
            default -> throw new IllegalArgumentException("Unknown run type: '" + raw + "'");
        };
    }
}
