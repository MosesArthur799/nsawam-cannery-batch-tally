import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// Nsawam Cannery: nightly production tally.
// Reads the day's shift logs, one file per production line per shift, and totals
// how many cases each line produced. Quality-hold cases are counted apart, because
// held stock cannot be shipped yet.
//
// How the work is shared: each worker reads one file into its own FileTally.
// Workers never touch shared data. When every worker is done, this class adds
// the FileTally results together, one by one, in file-name order.
public class BatchTally {

    static final int FILES = 150;
    static final int RECORDS_PER_FILE = 60;
    static final Path DATA = Paths.get("data");

    private static final String DEFAULT_COMMAND = "run";
    private static final int DEFAULT_TALLY_THREADS = 8;
    private static final int DEFAULT_STRESS_RUNS = 200;
    private static final int DEFAULT_STRESS_THREADS = 16;
    private static final String LOG_GLOB = "*.log";
    private static final String EXPECTED_FILENAME = "EXPECTED.txt";
    private static final String LINE_PREFIX = "LINE_";
    private static final int PRODUCTION_LINE_COUNT = 3;
    private static final long GENERATOR_SEED = 42L;
    private static final int MIN_CASES_PER_RUN = 40;
    private static final int CASES_RANDOM_BOUND = 121;
    private static final int HOLD_PROBABILITY_DENOMINATOR = 12;
    private static final int MAX_STRESS_ERRORS_SHOWN = 10;

    // Results of the last tally. Only the main thread writes these, after all workers finish.
    final Map<String, Long> totals = new HashMap<>();   // shippable cases per production line
    long heldCases = 0;                                   // quality-hold cases, counted apart
    final List<String> warnings = new ArrayList<>();     // one note per held run, for the morning shift

    // Counts every log reader opened and closed. The stress mode reports them.
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : DEFAULT_COMMAND;
        switch (cmd) {
            case "generate" -> generate();
            case "stress" -> stress(
                    args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_STRESS_RUNS,
                    args.length > 2 ? Integer.parseInt(args[2]) : DEFAULT_STRESS_THREADS);
            case "tally" -> new BatchTally().runOnce(
                    args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_TALLY_THREADS);
            default -> new BatchTally().runOnce(DEFAULT_TALLY_THREADS);
        }
    }

    long tally(int threads) throws Exception {
        return tally(DATA, threads);
    }

    long tally(Path dataDir, int threads) throws Exception {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1, got: " + threads);
        }

        totals.clear();
        heldCases = 0;
        warnings.clear();

        // One worker job per log file, in file-name order.
        List<LogFileProcessor> tasks = new ArrayList<>();
        for (Path file : listData(dataDir)) {
            tasks.add(new LogFileProcessor(file));
        }

        // invokeAll runs the jobs on the pool's threads and waits until every job has finished.
        // It has no time limit. The results come back in the same order as the tasks list.
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<FileTally>> futures;
        try {
            futures = pool.invokeAll(tasks);
        } finally {
            pool.shutdown();
        }

        // All files are done. Check each result in file-name order and add it to the total.
        // If any worker failed, unwrapFuture throws that worker's exception here, so the
        // fields below are never filled with partial totals.
        FileTally.Builder combined = new FileTally.Builder();
        for (Future<FileTally> future : futures) {
            combined.merge(unwrapFuture(future));
        }
        FileTally result = combined.build();
        totals.putAll(result.shippableByLine());
        heldCases = result.heldCases();
        warnings.addAll(result.warnings());

        long grand = 0L;
        for (long v : totals.values()) {
            grand = Math.addExact(grand, v);
        }
        return grand;
    }

    // future.get() wraps a worker's exception in an ExecutionException.
    // Here we take the original exception back out and throw it, so the caller sees
    // the real error (with its file name and line number).
    private static FileTally unwrapFuture(Future<FileTally> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw e;
        }
    }

    void runOnce(int threads) throws Exception {
        long grand = tally(threads);
        System.out.println("Shippable cases per line:");
        // A TreeMap keeps the lines sorted by name: LINE_A, LINE_B, LINE_C.
        Map<String, Long> sortedTotals = new TreeMap<>(totals);
        for (Map.Entry<String, Long> entry : sortedTotals.entrySet()) {
            System.out.println("  " + entry.getKey() + ": " + entry.getValue());
        }
        System.out.println("Held cases: " + heldCases + " (" + warnings.size() + " held runs)");
        System.out.println("Grand shippable total: " + grand);
    }

    static BufferedReader openLog(Path f) throws IOException {
        Objects.requireNonNull(f, "file must not be null");
        FileReader fileReader = new FileReader(f.toFile(), StandardCharsets.UTF_8);
        READERS_OPENED.incrementAndGet();
        return new BufferedReader(fileReader) {
            private final AtomicBoolean closed = new AtomicBoolean(false);

            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    if (closed.compareAndSet(false, true)) {
                        READERS_CLOSED.incrementAndGet();
                    }
                }
            }
        };
    }

    static List<Path> listData(Path dataDir) throws IOException {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir, LOG_GLOB)) {
            for (Path p : ds) {
                out.add(p);
            }
        }
        // Every file is in the same folder, so sorting the full paths sorts them by file name.
        Collections.sort(out);
        return out;
    }

    // ---------------------------------------------------------------- generate
    static void generate() throws IOException {
        Files.createDirectories(DATA);
        for (Path p : listData(DATA)) {
            Files.delete(p);
        }
        String standardToken = new RunType.Standard().csvToken();
        String heldToken = new RunType.QualityHold().csvToken();
        Random rnd = new Random(GENERATOR_SEED);
        long expectedGrand = 0, expectedScalar = 0;
        Set<String> expectedWarnings = new HashSet<>();
        for (int i = 0; i < FILES; i++) {
            StringBuilder sb = new StringBuilder();
            String lineId = LINE_PREFIX + (char) ('A' + (i % PRODUCTION_LINE_COUNT));
            int shift = i / PRODUCTION_LINE_COUNT + 1;
            for (int j = 0; j < RECORDS_PER_FILE; j++) {
                String runId = lineId + "-S" + shift + "-" + (j + 1);
                long cases = MIN_CASES_PER_RUN + rnd.nextInt(CASES_RANDOM_BOUND);
                if (rnd.nextInt(HOLD_PROBABILITY_DENOMINATOR) == 0) {
                    sb.append(lineId).append(',').append(runId).append(',').append(heldToken).append(',').append(cases).append('\n');
                    expectedScalar += cases;
                    expectedWarnings.add(FileTally.formatHeldWarning(lineId, runId, cases));
                } else {
                    sb.append(lineId).append(',').append(runId).append(',').append(standardToken).append(',').append(cases).append('\n');
                    expectedGrand += cases;
                }
            }
            Files.writeString(DATA.resolve(String.format("%s_shift%02d.log", lineId, shift)), sb.toString());
        }
        Files.writeString(DATA.resolve(EXPECTED_FILENAME),
                expectedGrand + "," + expectedScalar + "," + expectedWarnings.size() + "\n");
        System.out.println("Generated " + FILES + " files. Expected: grand total " + expectedGrand
                + ", held cases " + expectedScalar + ", " + expectedWarnings.size() + " held-run notes.");
    }

    // ---------------------------------------------------------------- stress
    static void stress(int runs, int threads) throws Exception {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be >= 1, got: " + runs);
        }
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1, got: " + threads);
        }
        String[] e = Files.readString(DATA.resolve(EXPECTED_FILENAME)).trim().split(",");
        long expGrand = Long.parseLong(e[0]), expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        READERS_OPENED.set(0);
        READERS_CLOSED.set(0);
        int wrong = 0, crashedRuns = 0, shown = 0;
        for (int i = 0; i < runs; i++) {
            BatchTally job = new BatchTally();
            long grand = 0;
            boolean workerThrew = false;
            try {
                grand = job.tally(threads);
            } catch (Exception ex) {
                workerThrew = true;
            }
            // A worker failure now reaches tally() as an exception, so that is what "crashed" means here.
            boolean crashed = workerThrew;
            boolean bad = workerThrew || grand != expGrand || job.heldCases != expScalar || job.warnings.size() != expWarnings;
            if (crashed) crashedRuns++;
            if (bad) wrong++;
            if ((crashed || bad) && shown++ < MAX_STRESS_ERRORS_SHOWN) {
                System.out.println("run " + i + ": grand " + grand + " (expected " + expGrand + "), held cases "
                        + job.heldCases + " (expected " + expScalar + "), held-run notes " + job.warnings.size()
                        + " (expected " + expWarnings + ")" + (crashed ? ", a worker thread crashed" : ""));
            }
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + READERS_OPENED.get() + ", closed: " + READERS_CLOSED.get());
    }
}
