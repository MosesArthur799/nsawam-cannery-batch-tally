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

    private final Path file;

    public LogFileProcessor(Path file) {
        this.file = Objects.requireNonNull(file, "file must not be null");
    }

    @Override
    public FileTally call() throws IOException {
        FileTally.Builder builder = new FileTally.Builder();
        String fileName = file.getFileName().toString();

        int lineNumber = 0;
        boolean opened = false;
        boolean finishedReading = false;

        // try-with-resources closes the reader at the end of this block,
        // even when a bad row or a read error throws an exception.
        try (BufferedReader reader = BatchTally.openLog(file)) {
            opened = true;
            String line = reader.readLine();
            while (line != null) {
                lineNumber++;
                Optional<ShiftRecord> record = LogParser.parseLine(line, fileName, lineNumber);
                if (record.isPresent()) {
                    builder.add(record.get());
                }
                line = reader.readLine();
            }
            finishedReading = true;
        } catch (IOException e) {
            String stage;
            if (!opened) {
                stage = "Failed opening " + fileName;
            } else if (finishedReading) {
                stage = "Failed closing " + fileName + " after reading " + lineNumber + " lines";
            } else {
                stage = "Failed reading " + fileName + " at line " + (lineNumber + 1);
            }
            throw new IOException(stage + ": " + e.getMessage(), e);
        }

        return builder.build();
    }
}
