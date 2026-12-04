import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/**
 * Test tool: writes the sample shift logs and the matching answer file (EXPECTED.txt).
 * A fixed random seed means the same files and the same answer come out every time.
 * Not used by the nightly tally itself.
 */
final class LogGenerator {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final String EXPECTED_FILENAME = "EXPECTED.txt";

    private static final String LINE_PREFIX = "LINE_";
    private static final int PRODUCTION_LINE_COUNT = 3;
    private static final long GENERATOR_SEED = 42L;
    private static final int MIN_CASES_PER_RUN = 40;
    private static final int CASES_RANDOM_BOUND = 121;
    private static final int HOLD_PROBABILITY_DENOMINATOR = 12;

    /** The correct answer for a set of logs, as stored in EXPECTED.txt. */
    record Expected(long grandTotal, long heldCases, int heldRunNotes) {

        static Expected read(Path dataDir) throws IOException {
            Objects.requireNonNull(dataDir, "dataDir must not be null");
            String[] fields = Files.readString(dataDir.resolve(EXPECTED_FILENAME)).trim().split(",");
            return new Expected(Long.parseLong(fields[0]), Long.parseLong(fields[1]), Integer.parseInt(fields[2]));
        }

        String toCsv() {
            return grandTotal + "," + heldCases + "," + heldRunNotes;
        }
    }

    private LogGenerator() {
    }

    /** Deletes the old *.log files in dataDir, writes new ones and EXPECTED.txt, and returns the answer. */
    static Expected generate(Path dataDir, PrintStream out) throws IOException {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        Objects.requireNonNull(out, "out must not be null");
        Files.createDirectories(dataDir);
        for (Path oldLog : BatchTally.listData(dataDir)) {
            Files.delete(oldLog);
        }
        String standardToken = new RunType.Standard().csvToken();
        String heldToken = new RunType.QualityHold().csvToken();
        Random random = new Random(GENERATOR_SEED);
        long expectedGrand = 0;
        long expectedHeldCases = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int fileIndex = 0; fileIndex < FILES; fileIndex++) {
            StringBuilder rows = new StringBuilder();
            String lineId = LINE_PREFIX + (char) ('A' + (fileIndex % PRODUCTION_LINE_COUNT));
            int shift = fileIndex / PRODUCTION_LINE_COUNT + 1;
            for (int recordIndex = 0; recordIndex < RECORDS_PER_FILE; recordIndex++) {
                String runId = lineId + "-S" + shift + "-" + (recordIndex + 1);
                long cases = MIN_CASES_PER_RUN + random.nextInt(CASES_RANDOM_BOUND);
                boolean held = random.nextInt(HOLD_PROBABILITY_DENOMINATOR) == 0;
                String token = held ? heldToken : standardToken;
                rows.append(lineId).append(',').append(runId).append(',').append(token).append(',').append(cases).append('\n');
                if (held) {
                    expectedHeldCases += cases;
                    expectedWarnings.add(FileTally.formatHeldWarning(lineId, runId, cases));
                } else {
                    expectedGrand += cases;
                }
            }
            Files.writeString(dataDir.resolve(String.format("%s_shift%02d.log", lineId, shift)), rows.toString());
        }
        Expected expected = new Expected(expectedGrand, expectedHeldCases, expectedWarnings.size());
        Files.writeString(dataDir.resolve(EXPECTED_FILENAME), expected.toCsv() + "\n");
        out.println("Generated " + FILES + " files. Expected: grand total " + expected.grandTotal()
                + ", held cases " + expected.heldCases() + ", " + expected.heldRunNotes() + " held-run notes.");
        return expected;
    }
}
