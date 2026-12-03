import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The counts for one log file (or, after merging, for many files).
 * Once built, a FileTally cannot be changed: its map and list are read-only copies.
 */
public record FileTally(Map<String, Long> shippableByLine, long heldCases, List<String> warnings) {

    public FileTally {
        Objects.requireNonNull(shippableByLine, "shippableByLine must not be null");
        Objects.requireNonNull(warnings, "warnings must not be null");
        if (heldCases < 0) {
            throw new IllegalArgumentException("heldCases must not be negative, got: " + heldCases);
        }
        // Copy the inputs so later changes by the caller cannot reach this tally.
        // Map.copyOf and List.copyOf also return read-only collections.
        shippableByLine = Map.copyOf(shippableByLine);
        warnings = List.copyOf(warnings);
    }

    /** Builds the morning-shift note for one held run. */
    public static String formatHeldWarning(String lineId, String runId, long cases) {
        return "Held: " + cases + " cases on " + lineId + ", run " + runId;
    }

    /**
     * Collects counts step by step. Used by one thread at a time:
     * inside a worker for one file, and by BatchTally to merge all files.
     */
    public static final class Builder {
        private final Map<String, Long> shippableByLine = new HashMap<>();
        private long heldCases = 0L;
        // A LinkedHashSet keeps notes in the order they were added and drops exact duplicates.
        private final Set<String> warnings = new LinkedHashSet<>();

        /** Adds one row from a log file. */
        public Builder add(ShiftRecord record) {
            Objects.requireNonNull(record, "record must not be null");
            // This switch has no default branch on purpose. RunType is sealed, so if a new
            // run type (such as Rework) is added, the compiler refuses to build until it is handled here.
            switch (record.runType()) {
                case RunType.Standard standard -> addToLine(record.lineId(), record.cases());
                case RunType.QualityHold qualityHold -> {
                    heldCases = Math.addExact(heldCases, record.cases());
                    warnings.add(formatHeldWarning(record.lineId(), record.runId(), record.cases()));
                }
            }
            return this;
        }

        /** Adds all counts and notes from another, finished FileTally. */
        public Builder merge(FileTally other) {
            Objects.requireNonNull(other, "other must not be null");
            for (Map.Entry<String, Long> entry : other.shippableByLine().entrySet()) {
                addToLine(entry.getKey(), entry.getValue());
            }
            heldCases = Math.addExact(heldCases, other.heldCases());
            warnings.addAll(other.warnings());
            return this;
        }

        public FileTally build() {
            return new FileTally(shippableByLine, heldCases, new ArrayList<>(warnings));
        }

        // Math.addExact throws ArithmeticException instead of silently wrapping round on overflow.
        private void addToLine(String lineId, long cases) {
            Long current = shippableByLine.get(lineId);
            if (current == null) {
                current = 0L;
            }
            shippableByLine.put(lineId, Math.addExact(current, cases));
        }
    }
}
