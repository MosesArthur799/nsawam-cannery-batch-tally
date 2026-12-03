import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Plain Java test runner for the Nsawam Cannery tally (no test library needed).
 * Each test checks one rule. A failing test prints its name, the expected value
 * and the actual value, and the program exits with code 1.
 */
public final class BatchTallyTest {

    /** A piece of code that is expected to throw an exception. */
    private interface Action {
        void run() throws Exception;
    }

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        run("runTypeAcceptsOnlyKnownValues");
        run("shiftRecordRejectsBadValues");
        run("logParserReportsFileLineAndRowForBadRows");
        run("logFileProcessorAlwaysClosesItsReader");
        run("fileTallyCannotBeChangedAfterItIsBuilt");
        run("fileTallyMergeAddsCountsAndDropsDuplicateNotes");
        run("totalsNeverOverflowSilently");
        run("methodsRejectBadArguments");
        run("batchTallyMergesInFileNameOrder");
        run("batchTallyFailsWholeRunWhenOneWorkerFails");
        run("batchTallyMatchesExpectedTotals");

        int total = passed + failed;
        if (failed > 0) {
            System.err.println("BatchTallyTest failed: " + failed + "/" + total + " tests failed.");
            System.exit(1);
        }
        System.out.println("All BatchTallyTest checks passed (" + passed + "/" + total + ").");
    }

    /** Runs one test by name and records whether it passed. */
    private static void run(String testName) {
        try {
            switch (testName) {
                case "runTypeAcceptsOnlyKnownValues" -> runTypeAcceptsOnlyKnownValues();
                case "shiftRecordRejectsBadValues" -> shiftRecordRejectsBadValues();
                case "logParserReportsFileLineAndRowForBadRows" -> logParserReportsFileLineAndRowForBadRows();
                case "logFileProcessorAlwaysClosesItsReader" -> logFileProcessorAlwaysClosesItsReader();
                case "fileTallyCannotBeChangedAfterItIsBuilt" -> fileTallyCannotBeChangedAfterItIsBuilt();
                case "fileTallyMergeAddsCountsAndDropsDuplicateNotes" -> fileTallyMergeAddsCountsAndDropsDuplicateNotes();
                case "totalsNeverOverflowSilently" -> totalsNeverOverflowSilently();
                case "methodsRejectBadArguments" -> methodsRejectBadArguments();
                case "batchTallyMergesInFileNameOrder" -> batchTallyMergesInFileNameOrder();
                case "batchTallyFailsWholeRunWhenOneWorkerFails" -> batchTallyFailsWholeRunWhenOneWorkerFails();
                case "batchTallyMatchesExpectedTotals" -> batchTallyMatchesExpectedTotals();
                default -> throw new AssertionError("no test called " + testName);
            }
            passed++;
            System.out.println("[PASS] " + testName);
        } catch (AssertionError e) {
            // Our check methods already put the test name, expected and actual values in the message.
            failed++;
            System.err.println("[FAIL] " + e.getMessage());
        } catch (Throwable t) {
            failed++;
            System.err.println("[FAIL] " + testName + ": unexpected error " + t);
        }
    }

    // ------------------------------------------------------------------ tests

    /** RunType.parse accepts STANDARD and QUALITY_HOLD only, and RunType stays sealed. */
    private static void runTypeAcceptsOnlyKnownValues() {
        String test = "runTypeAcceptsOnlyKnownValues";
        checkEquals(test, "STANDARD parses", new RunType.Standard(), RunType.parse("STANDARD"));
        checkEquals(test, "spaces are trimmed", new RunType.QualityHold(), RunType.parse(" QUALITY_HOLD "));
        checkEquals(test, "Standard token", "STANDARD", new RunType.Standard().csvToken());
        checkEquals(test, "QualityHold token", "QUALITY_HOLD", new RunType.QualityHold().csvToken());

        checkThrows(test, "REWORK is not supported yet", IllegalArgumentException.class,
                "Unknown run type: 'REWORK'", () -> RunType.parse("REWORK"));
        checkThrows(test, "blank run type", IllegalArgumentException.class,
                "Run type must not be blank", () -> RunType.parse("  "));
        checkThrows(test, "null run type", IllegalArgumentException.class,
                "Run type must not be null", () -> RunType.parse(null));

        checkEquals(test, "RunType is sealed", true, RunType.class.isSealed());
        checkEquals(test, "only Standard and QualityHold are allowed",
                List.of(RunType.Standard.class, RunType.QualityHold.class),
                Arrays.asList(RunType.class.getPermittedSubclasses()));
    }

    /** ShiftRecord refuses null, blank and negative values, and allows zero cases. */
    private static void shiftRecordRejectsBadValues() {
        String test = "shiftRecordRejectsBadValues";
        RunType standard = new RunType.Standard();

        ShiftRecord zero = new ShiftRecord("LINE_A", "LINE_A-S1-1", standard, 0);
        checkEquals(test, "zero cases is allowed", 0L, zero.cases());

        checkThrows(test, "null lineId", NullPointerException.class,
                "lineId must not be null", () -> new ShiftRecord(null, "R1", standard, 10));
        checkThrows(test, "blank lineId", IllegalArgumentException.class,
                "lineId must not be blank", () -> new ShiftRecord(" ", "R1", standard, 10));
        checkThrows(test, "null runId", NullPointerException.class,
                "runId must not be null", () -> new ShiftRecord("LINE_A", null, standard, 10));
        checkThrows(test, "blank runId", IllegalArgumentException.class,
                "runId must not be blank", () -> new ShiftRecord("LINE_A", "", standard, 10));
        checkThrows(test, "null runType", NullPointerException.class,
                "runType must not be null", () -> new ShiftRecord("LINE_A", "R1", null, 10));
        checkThrows(test, "negative cases", IllegalArgumentException.class,
                "cases must not be negative, got: -1", () -> new ShiftRecord("LINE_A", "R1", standard, -1));
    }

    /** LogParser reads good rows, skips blank lines, and names the file, line and row for bad rows. */
    private static void logParserReportsFileLineAndRowForBadRows() {
        String test = "logParserReportsFileLineAndRowForBadRows";
        checkEquals(test, "blank line is skipped", Optional.empty(), LogParser.parseLine("   ", "a.log", 1));
        checkEquals(test, "good row", Optional.of(new ShiftRecord("LINE_B", "LINE_B-S2-5", new RunType.QualityHold(), 75)),
                LogParser.parseLine("LINE_B,LINE_B-S2-5,QUALITY_HOLD,75", "a.log", 2));

        checkThrows(test, "trailing comma", IllegalArgumentException.class,
                "Malformed record in bad.log at line 7: expected 4 fields, found 5 (offending row: 'LINE_A,R1,STANDARD,10,')",
                () -> LogParser.parseLine("LINE_A,R1,STANDARD,10,", "bad.log", 7));
        checkThrows(test, "missing column", IllegalArgumentException.class,
                "Malformed record in bad.log at line 8: expected 4 fields, found 3 (offending row: 'LINE_A,R1,STANDARD')",
                () -> LogParser.parseLine("LINE_A,R1,STANDARD", "bad.log", 8));
        checkThrows(test, "cases is not a number", IllegalArgumentException.class,
                "Invalid record in bad.log at line 9 (offending row: 'LINE_A,R1,STANDARD,abc'): cases must be a whole number, got: 'abc'",
                () -> LogParser.parseLine("LINE_A,R1,STANDARD,abc", "bad.log", 9));
        checkThrows(test, "unknown run type", IllegalArgumentException.class,
                "Invalid record in bad.log at line 10 (offending row: 'LINE_A,R1,REWORK,10'): Unknown run type: 'REWORK'",
                () -> LogParser.parseLine("LINE_A,R1,REWORK,10", "bad.log", 10));
        checkThrows(test, "negative cases", IllegalArgumentException.class,
                "Invalid record in bad.log at line 11 (offending row: 'LINE_A,R1,STANDARD,-5'): cases must not be negative, got: -5",
                () -> LogParser.parseLine("LINE_A,R1,STANDARD,-5", "bad.log", 11));
    }

    /** LogFileProcessor closes its reader after a good file and after a bad row half-way through. */
    private static void logFileProcessorAlwaysClosesItsReader() throws Exception {
        String test = "logFileProcessorAlwaysClosesItsReader";
        Path folder = Files.createTempDirectory("cannery-test");
        try {
            Path goodFile = writeLog(folder, "LINE_A_shift01.log",
                    "LINE_A,LINE_A-S1-1,STANDARD,50",
                    "LINE_A,LINE_A-S1-2,QUALITY_HOLD,20");
            Path badFile = writeLog(folder, "LINE_A_shift02.log",
                    "LINE_A,LINE_A-S2-1,STANDARD,50",
                    "LINE_A,LINE_A-S2-2,UNKNOWN_TYPE,25");
            Path missingFile = folder.resolve("missing.log");

            resetReaderCounters();
            FileTally good = new LogFileProcessor(goodFile).call();
            checkEquals(test, "good file standard cases", 50L, good.shippableByLine().get("LINE_A"));
            checkEquals(test, "good file held cases", 20L, good.heldCases());
            checkReaders(test, "good file", 1, 1);

            resetReaderCounters();
            checkThrows(test, "bad row on line 2", IllegalArgumentException.class,
                    "Invalid record in LINE_A_shift02.log at line 2",
                    () -> new LogFileProcessor(badFile).call());
            checkReaders(test, "bad row on line 2", 1, 1);

            resetReaderCounters();
            checkThrows(test, "missing file", IOException.class,
                    "Failed opening missing.log", () -> new LogFileProcessor(missingFile).call());
            checkReaders(test, "missing file", 0, 0);
        } finally {
            deleteFolder(folder);
        }
    }

    /** A FileTally keeps its own copies, and its map and list cannot be changed. */
    private static void fileTallyCannotBeChangedAfterItIsBuilt() {
        String test = "fileTallyCannotBeChangedAfterItIsBuilt";
        Map<String, Long> callerMap = new HashMap<>();
        callerMap.put("LINE_A", 100L);
        List<String> callerNotes = new ArrayList<>();
        callerNotes.add("Held: 10 cases on LINE_A, run R1");

        FileTally tally = new FileTally(callerMap, 10L, callerNotes);
        callerMap.put("LINE_B", 999L);
        callerNotes.add("Injected");

        checkEquals(test, "map is a copy", 1, tally.shippableByLine().size());
        checkEquals(test, "list is a copy", 1, tally.warnings().size());
        checkThrows(test, "map is read-only", UnsupportedOperationException.class, null,
                () -> tally.shippableByLine().put("LINE_C", 1L));
        checkThrows(test, "list is read-only", UnsupportedOperationException.class, null,
                () -> tally.warnings().add("x"));
    }

    /** Merging adds standard and held cases, and the same held-run note is kept only once. */
    private static void fileTallyMergeAddsCountsAndDropsDuplicateNotes() {
        String test = "fileTallyMergeAddsCountsAndDropsDuplicateNotes";
        FileTally first = new FileTally.Builder()
                .add(new ShiftRecord("LINE_A", "R1", new RunType.Standard(), 40))
                .add(new ShiftRecord("LINE_A", "R3", new RunType.QualityHold(), 15))
                .build();
        FileTally second = new FileTally.Builder()
                .add(new ShiftRecord("LINE_A", "R2", new RunType.Standard(), 60))
                .add(new ShiftRecord("LINE_A", "R3", new RunType.QualityHold(), 15))
                .build();

        FileTally merged = new FileTally.Builder().merge(first).merge(second).build();
        checkEquals(test, "standard cases added", 100L, merged.shippableByLine().get("LINE_A"));
        checkEquals(test, "held cases added", 30L, merged.heldCases());
        checkEquals(test, "duplicate note kept once",
                List.of("Held: 15 cases on LINE_A, run R3"), merged.warnings());
    }

    /** Adding past the largest long value throws instead of wrapping round to a wrong number. */
    private static void totalsNeverOverflowSilently() {
        String test = "totalsNeverOverflowSilently";
        FileTally huge = new FileTally(Map.of("LINE_A", Long.MAX_VALUE), Long.MAX_VALUE, List.of());
        FileTally one = new FileTally(Map.of("LINE_A", 1L), 1L, List.of());

        FileTally.Builder lineTotal = new FileTally.Builder().merge(huge);
        checkThrows(test, "line total overflow", ArithmeticException.class, "overflow",
                () -> lineTotal.merge(one));

        FileTally.Builder heldTotal = new FileTally.Builder()
                .merge(new FileTally(Map.of(), Long.MAX_VALUE, List.of()));
        checkThrows(test, "held total overflow", ArithmeticException.class, "overflow",
                () -> heldTotal.merge(new FileTally(Map.of(), 1L, List.of())));
    }

    /** Public methods refuse null or out-of-range arguments with a clear message. */
    private static void methodsRejectBadArguments() {
        String test = "methodsRejectBadArguments";
        checkThrows(test, "FileTally null map", NullPointerException.class,
                "shippableByLine must not be null", () -> new FileTally(null, 0, List.of()));
        checkThrows(test, "FileTally null list", NullPointerException.class,
                "warnings must not be null", () -> new FileTally(Map.of(), 0, null));
        checkThrows(test, "FileTally negative held", IllegalArgumentException.class,
                "heldCases must not be negative, got: -1", () -> new FileTally(Map.of(), -1, List.of()));
        checkThrows(test, "Builder.add(null)", NullPointerException.class,
                "record must not be null", () -> new FileTally.Builder().add(null));
        checkThrows(test, "Builder.merge(null)", NullPointerException.class,
                "other must not be null", () -> new FileTally.Builder().merge(null));
        checkThrows(test, "LogParser null file name", NullPointerException.class,
                "sourceName must not be null", () -> LogParser.parseLine("x", null, 1));
        checkThrows(test, "LogParser blank file name", IllegalArgumentException.class,
                "sourceName must not be blank", () -> LogParser.parseLine("x", " ", 1));
        checkThrows(test, "LogParser line 0", IllegalArgumentException.class,
                "lineNumber must be >= 1, got: 0", () -> LogParser.parseLine("x", "a.log", 0));
        checkThrows(test, "LogFileProcessor null file", NullPointerException.class,
                "file must not be null", () -> new LogFileProcessor(null));
        checkThrows(test, "tally null folder", NullPointerException.class,
                "dataDir must not be null", () -> new BatchTally().tally(null, 4));
        checkThrows(test, "tally 0 threads", IllegalArgumentException.class,
                "threads must be >= 1, got: 0", () -> new BatchTally().tally(Paths.get("data"), 0));
        checkThrows(test, "openLog null", NullPointerException.class,
                "file must not be null", () -> BatchTally.openLog(null));
        checkThrows(test, "listData null", NullPointerException.class,
                "dataDir must not be null", () -> BatchTally.listData(null));
        checkThrows(test, "stress 0 runs", IllegalArgumentException.class,
                "runs must be >= 1, got: 0", () -> BatchTally.stress(0, 1));
        checkThrows(test, "stress 0 threads", IllegalArgumentException.class,
                "threads must be >= 1, got: 0", () -> BatchTally.stress(1, 0));
    }

    /** Files are sorted by name, so the held-run notes always come out in the same order. */
    private static void batchTallyMergesInFileNameOrder() throws Exception {
        String test = "batchTallyMergesInFileNameOrder";
        Path folder = Files.createTempDirectory("cannery-test");
        try {
            // Written in reverse order on purpose.
            writeLog(folder, "LINE_C_shift01.log", "LINE_C,LINE_C-S1-1,QUALITY_HOLD,10");
            writeLog(folder, "LINE_B_shift01.log",
                    "LINE_B,LINE_B-S1-1,STANDARD,200",
                    "LINE_B,LINE_B-S1-2,QUALITY_HOLD,30");
            writeLog(folder, "LINE_A_shift01.log",
                    "LINE_A,LINE_A-S1-1,STANDARD,100",
                    "LINE_B,LINE_B-S1-2,QUALITY_HOLD,30");

            List<String> names = new ArrayList<>();
            for (Path file : BatchTally.listData(folder)) {
                names.add(file.getFileName().toString());
            }
            checkEquals(test, "files sorted by name",
                    List.of("LINE_A_shift01.log", "LINE_B_shift01.log", "LINE_C_shift01.log"), names);

            BatchTally job = new BatchTally();
            checkEquals(test, "shippable total", 300L, job.tally(folder, 4));
            checkEquals(test, "held cases", 70L, job.heldCases);
            checkEquals(test, "notes in file-name order, duplicate removed",
                    List.of("Held: 30 cases on LINE_B, run LINE_B-S1-2", "Held: 10 cases on LINE_C, run LINE_C-S1-1"),
                    job.warnings);
        } finally {
            deleteFolder(folder);
        }
    }

    /** One bad file fails the whole tally: no partial totals, and every opened reader is closed. */
    private static void batchTallyFailsWholeRunWhenOneWorkerFails() throws Exception {
        String test = "batchTallyFailsWholeRunWhenOneWorkerFails";

        // Case 1: a bad row in one file.
        Path folder = Files.createTempDirectory("cannery-test");
        try {
            writeLog(folder, "LINE_A_shift01.log", "LINE_A,LINE_A-S1-1,STANDARD,100");
            writeLog(folder, "LINE_B_shift01.log", "LINE_B,LINE_B-S1-1,STANDARD,-5");

            resetReaderCounters();
            BatchTally job = new BatchTally();
            checkThrows(test, "bad row fails the run", IllegalArgumentException.class,
                    "Invalid record in LINE_B_shift01.log at line 1", () -> job.tally(folder, 2));
            checkNoPartialTotals(test, "bad row", job);
            checkReaders(test, "bad row", 2, 2);
        } finally {
            deleteFolder(folder);
        }

        // Case 2: one ".log" entry is a folder, so it cannot be read.
        Path folder2 = Files.createTempDirectory("cannery-test");
        try {
            writeLog(folder2, "LINE_A_shift01.log", "LINE_A,LINE_A-S1-1,STANDARD,100");
            Files.createDirectory(folder2.resolve("LINE_C_unreadable.log"));

            resetReaderCounters();
            BatchTally job = new BatchTally();
            checkThrows(test, "unreadable file fails the run", IOException.class,
                    "Failed opening LINE_C_unreadable.log", () -> job.tally(folder2, 2));
            checkNoPartialTotals(test, "unreadable file", job);
            checkReaders(test, "unreadable file", 1, 1);
        } finally {
            deleteFolder(folder2);
        }
    }

    /** The real 150 files in data/ give the totals in data/EXPECTED.txt, and all 150 readers close. */
    private static void batchTallyMatchesExpectedTotals() throws Exception {
        String test = "batchTallyMatchesExpectedTotals";
        String[] expected = Files.readString(Paths.get("data", "EXPECTED.txt")).trim().split(",");

        resetReaderCounters();
        BatchTally job = new BatchTally();
        long grand = job.tally(16);

        checkEquals(test, "grand shippable total", Long.parseLong(expected[0]), grand);
        checkEquals(test, "held cases", Long.parseLong(expected[1]), job.heldCases);
        checkEquals(test, "held-run notes", Integer.parseInt(expected[2]), job.warnings.size());
        checkReaders(test, "150 data files", 150, 150);
    }

    // ---------------------------------------------------------------- helpers

    private static void checkEquals(String test, String what, Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(test + ": " + what + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    /**
     * Runs the action and checks that it throws the expected exception type.
     * If expectedText is not null, the exception message must contain it.
     */
    private static void checkThrows(String test, String what, Class<? extends Throwable> expectedType,
                                    String expectedText, Action action) {
        Throwable thrown = null;
        try {
            action.run();
        } catch (Throwable t) {
            thrown = t;
        }
        if (thrown == null) {
            throw new AssertionError(test + ": " + what
                    + " (expected=" + expectedType.getSimpleName() + ", actual=no exception)");
        }
        if (!expectedType.isInstance(thrown)) {
            throw new AssertionError(test + ": " + what
                    + " (expected=" + expectedType.getSimpleName() + ", actual=" + thrown + ")");
        }
        if (expectedText != null) {
            String message = thrown.getMessage();
            if (message == null || !message.contains(expectedText)) {
                throw new AssertionError(test + ": " + what
                        + " (expected message containing '" + expectedText + "', actual='" + message + "')");
            }
        }
    }

    private static void checkReaders(String test, String what, int expectedOpened, int expectedClosed) {
        checkEquals(test, what + ": readers opened", expectedOpened, BatchTally.READERS_OPENED.get());
        checkEquals(test, what + ": readers closed", expectedClosed, BatchTally.READERS_CLOSED.get());
    }

    private static void checkNoPartialTotals(String test, String what, BatchTally job) {
        checkEquals(test, what + ": totals stay empty", true, job.totals.isEmpty());
        checkEquals(test, what + ": held cases stay 0", 0L, job.heldCases);
        checkEquals(test, what + ": notes stay empty", true, job.warnings.isEmpty());
    }

    private static void resetReaderCounters() {
        BatchTally.READERS_OPENED.set(0);
        BatchTally.READERS_CLOSED.set(0);
    }

    private static Path writeLog(Path folder, String fileName, String... rows) throws IOException {
        Path file = folder.resolve(fileName);
        Files.writeString(file, String.join("\n", rows) + "\n");
        return file;
    }

    /** Deletes a temporary test folder and everything inside it (one level deep is enough here). */
    private static void deleteFolder(Path folder) {
        File[] children = folder.toFile().listFiles();
        if (children != null) {
            for (File child : children) {
                child.delete();
            }
        }
        folder.toFile().delete();
    }
}
