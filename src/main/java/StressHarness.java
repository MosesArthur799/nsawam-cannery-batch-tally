import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Test tool: runs the tally many times and counts how many runs give a wrong answer,
 * how many fail with an exception, and whether every log reader was closed.
 * Not used by the nightly tally itself.
 */
final class StressHarness {

    private static final int MAX_STRESS_ERRORS_SHOWN = 10;

    /** What a stress run found. */
    record Result(int runs, int wrongRuns, int failedRuns, int readersOpened, int readersClosed) {

        int correctRuns() {
            return runs - wrongRuns;
        }
    }

    private StressHarness() {
    }

    /**
     * Runs a fresh tally {@code runs} times on {@code threads} threads and compares each answer
     * with dataDir/EXPECTED.txt. The first few bad runs are printed with their cause.
     */
    static Result stress(Path dataDir, int runs, int threads, PrintStream out) throws Exception {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        Objects.requireNonNull(out, "out must not be null");
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be >= 1, got: " + runs);
        }
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1, got: " + threads);
        }
        LogGenerator.Expected expected = LogGenerator.Expected.read(dataDir);
        LogReaders.resetCounters();
        int wrongRuns = 0;
        int failedRuns = 0;
        int shown = 0;
        for (int run = 0; run < runs; run++) {
            BatchTally job = new BatchTally();
            long grand = 0;
            Exception failure = null;
            try {
                grand = job.tally(dataDir, threads);
            } catch (InterruptedException e) {
                // Stop the whole stress run if we are asked to; do not count it as a wrong answer.
                throw e;
            } catch (Exception e) {
                // A worker failure reaches tally() as an exception, so that is what "failed" means here.
                failure = e;
            }
            boolean failed = failure != null;
            boolean isWrong = failed
                    || grand != expected.grandTotal()
                    || job.heldCases != expected.heldCases()
                    || job.warnings.size() != expected.heldRunNotes();
            if (failed) {
                failedRuns++;
            }
            if (isWrong) {
                wrongRuns++;
                if (shown < MAX_STRESS_ERRORS_SHOWN) {
                    shown++;
                    out.println("run " + run + ": grand " + grand + " (expected " + expected.grandTotal()
                            + "), held cases " + job.heldCases + " (expected " + expected.heldCases()
                            + "), held-run notes " + job.warnings.size() + " (expected " + expected.heldRunNotes() + ")"
                            + (failed ? ", failed with: " + failure : ""));
                }
            }
        }
        Result result = new Result(runs, wrongRuns, failedRuns, LogReaders.OPENED.get(), LogReaders.CLOSED.get());
        out.println("--- " + runs + " runs on " + threads + " threads: " + result.wrongRuns() + " wrong, "
                + result.failedRuns() + " with a crashed worker, " + result.correctRuns() + " correct");
        out.println("--- log readers opened: " + result.readersOpened() + ", closed: " + result.readersClosed());
        return result;
    }
}
