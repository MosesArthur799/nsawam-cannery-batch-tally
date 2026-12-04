import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

// Nsawam Cannery: nightly production tally.
// Reads the day's shift logs, one file per production line per shift, and totals
// how many cases each line produced. Quality-hold cases are counted apart, because
// held stock cannot be shipped yet.
//
// How the work is shared: each worker reads one file into its own FileTally.
// Workers never touch shared data. When every worker is done, this class adds
// the FileTally results together, one by one, in file-name order.
//
// The test tools live in their own classes: LogGenerator writes the sample logs and
// StressHarness runs the tally many times. main() only picks which one to run.
public class BatchTally {

    static final Path DATA = Paths.get("data");

    static final int DEFAULT_TALLY_THREADS = 8;
    static final int DEFAULT_STRESS_RUNS = 200;
    static final int DEFAULT_STRESS_THREADS = 16;
    private static final String LOG_GLOB = "*.log";
    private static final int EXIT_BAD_ARGUMENTS = 2;
    private static final String USAGE =
            "Usage: BatchTally [run | tally [threads] | generate | stress [runs] [threads]]";

    // Results of the last tally. Only the thread that called tally() writes these, after all
    // workers finish. One BatchTally is meant for one caller: tally() is synchronized so two
    // calls on the same instance cannot mix their results, but read the fields from the same
    // thread that called tally().
    final Map<String, Long> totals = new HashMap<>();   // shippable cases per production line
    long heldCases = 0;                                   // quality-hold cases, counted apart
    final List<String> warnings = new ArrayList<>();     // one note per held run, for the morning shift

    /** One parsed command line. runs is only used by "stress". */
    record Command(String name, int runs, int threads) {
    }

    public static void main(String[] args) throws Exception {
        Command command;
        try {
            command = parseCommand(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(USAGE);
            System.exit(EXIT_BAD_ARGUMENTS);
            return;
        }
        switch (command.name()) {
            case "generate" -> LogGenerator.generate(DATA, System.out);
            case "stress" -> StressHarness.stress(DATA, command.runs(), command.threads(), System.out);
            default -> new BatchTally().runOnce(DATA, command.threads(), System.out);
        }
    }

    /**
     * Turns the command-line words into a Command. "run" (or no words at all) is a tally with
     * the default thread count. Unknown commands, extra words and numbers that are not
     * whole numbers of at least 1 are rejected with a clear message.
     */
    static Command parseCommand(String[] args) {
        Objects.requireNonNull(args, "args must not be null");
        String name = args.length > 0 ? args[0] : "run";
        return switch (name) {
            case "run" -> {
                expectAtMost(args, 1, name);
                yield new Command("tally", 0, DEFAULT_TALLY_THREADS);
            }
            case "tally" -> {
                expectAtMost(args, 2, name);
                yield new Command("tally", 0, positiveInt(args, 1, "threads", DEFAULT_TALLY_THREADS));
            }
            case "generate" -> {
                expectAtMost(args, 1, name);
                yield new Command("generate", 0, 0);
            }
            case "stress" -> {
                expectAtMost(args, 3, name);
                yield new Command("stress",
                        positiveInt(args, 1, "runs", DEFAULT_STRESS_RUNS),
                        positiveInt(args, 2, "threads", DEFAULT_STRESS_THREADS));
            }
            default -> throw new IllegalArgumentException("Unknown command: '" + name + "'");
        };
    }

    private static void expectAtMost(String[] args, int maxWords, String command) {
        if (args.length > maxWords) {
            throw new IllegalArgumentException("Too many arguments for '" + command + "': expected at most "
                    + (maxWords - 1) + ", got " + (args.length - 1));
        }
    }

    private static int positiveInt(String[] args, int index, String argName, int defaultValue) {
        if (args.length <= index) {
            return defaultValue;
        }
        int value;
        try {
            value = Integer.parseInt(args[index].trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(argName + " must be a whole number, got: '" + args[index] + "'", e);
        }
        if (value < 1) {
            throw new IllegalArgumentException(argName + " must be >= 1, got: " + value);
        }
        return value;
    }

    long tally(int threads) throws Exception {
        return tally(DATA, threads);
    }

    synchronized long tally(Path dataDir, int threads) throws Exception {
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
        } catch (InterruptedException e) {
            // Someone wants this thread to stop. Interrupt the workers too, so they do not
            // keep reading files that nobody will look at, then pass the interrupt on.
            pool.shutdownNow();
            throw e;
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
        for (long lineTotal : totals.values()) {
            grand = Math.addExact(grand, lineTotal);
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

    /** Runs one tally and prints the morning report. */
    void runOnce(Path dataDir, int threads, PrintStream out) throws Exception {
        long grand = tally(dataDir, threads);
        printReport(grand, out);
    }

    /** Prints the report for the last tally. Takes the stream as an argument so tests can read it. */
    void printReport(long grand, PrintStream out) {
        Objects.requireNonNull(out, "out must not be null");
        out.println("Shippable cases per line:");
        // A TreeMap keeps the lines sorted by name: LINE_A, LINE_B, LINE_C.
        Map<String, Long> sortedTotals = new TreeMap<>(totals);
        for (Map.Entry<String, Long> entry : sortedTotals.entrySet()) {
            out.println("  " + entry.getKey() + ": " + entry.getValue());
        }
        out.println("Held cases: " + heldCases + " (" + warnings.size() + " held runs)");
        out.println("Grand shippable total: " + grand);
    }

    static List<Path> listData(Path dataDir) throws IOException {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        List<Path> logFiles = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dataDir, LOG_GLOB)) {
            for (Path entry : entries) {
                logFiles.add(entry);
            }
        }
        // Every file is in the same folder, so sorting the full paths sorts them by file name.
        Collections.sort(logFiles);
        return logFiles;
    }
}
