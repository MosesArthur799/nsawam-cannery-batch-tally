import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opens log files for reading and counts every reader that is opened and closed.
 * The counts let the tests and the stress harness prove that no reader is left open.
 * Workers get their readers here, so they do not depend on the BatchTally coordinator.
 */
public final class LogReaders {

    // Counts every log reader opened and closed, across all threads.
    static final AtomicInteger OPENED = new AtomicInteger();
    static final AtomicInteger CLOSED = new AtomicInteger();

    private LogReaders() {
    }

    /** Opens one log file as UTF-8. The caller must close the reader (use try-with-resources). */
    public static BufferedReader open(Path file) throws IOException {
        Objects.requireNonNull(file, "file must not be null");
        FileReader fileReader = new FileReader(file.toFile(), StandardCharsets.UTF_8);
        OPENED.incrementAndGet();
        return new BufferedReader(fileReader) {
            private final AtomicBoolean closed = new AtomicBoolean(false);

            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    // Count each reader once, even if close() is called twice.
                    if (closed.compareAndSet(false, true)) {
                        CLOSED.incrementAndGet();
                    }
                }
            }
        };
    }

    /** Sets both counters back to zero, before a test or a stress run. */
    static void resetCounters() {
        OPENED.set(0);
        CLOSED.set(0);
    }
}
