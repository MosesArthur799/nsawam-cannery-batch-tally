import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * One worker job: reads one log file and returns its counts as a FileTally.
 * Each worker uses only its own Builder, so workers never share data while they run.
 */
public final class LogFileProcessor implements Callable<FileTally> {

    /** How far the worker got with its file. Used to say where an IOException happened. */
    private enum Stage {
        OPENING, READING, CLOSING
    }

    private final Path file;

    public LogFileProcessor(Path file) {
        this.file = Objects.requireNonNull(file, "file must not be null");
    }

    @Override
    public FileTally call() throws IOException {
        FileTally.Builder builder = new FileTally.Builder();
        String fileName = file.getFileName().toString();

        int linesRead = 0;
        Stage stage = Stage.OPENING;

        // try-with-resources closes the reader at the end of this block,
        // even when a bad row or a read error throws an exception.
        try (BufferedReader reader = LogReaders.open(file)) {
            stage = Stage.READING;
            String line = reader.readLine();
            while (line != null) {
                linesRead++;
                Optional<ShiftRecord> record = LogParser.parseLine(line, fileName, linesRead);
                if (record.isPresent()) {
                    builder.add(record.get());
                }
                line = reader.readLine();
            }
            // Reading is done. An IOException from here on can only come from close().
            stage = Stage.CLOSING;
        } catch (IOException e) {
            throw new IOException(describeFailure(stage, fileName, linesRead) + ": " + e.getMessage(), e);
        }

        return builder.build();
    }

    /** Starts the error message: names the file and how far the worker got in it. */
    private static String describeFailure(Stage stage, String fileName, int linesRead) {
        return switch (stage) {
            case OPENING -> "Failed opening " + fileName;
            case READING -> "Failed reading " + fileName + " at line " + (linesRead + 1);
            case CLOSING -> "Failed closing " + fileName + " after reading " + linesRead + " lines";
        };
    }
}
