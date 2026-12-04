# Nsawam Cannery - Nightly Production Tally

## 1. Overview & Document Map

Every night, this program reads the cannery's shift logs in `data/` and adds up how many cases each production line made. There are 150 `.log` files. Each file has 60 rows, and each row looks like `lineId,runId,runType,cases`.

The program follows three business rules:

- **Normal runs (`STANDARD`):** their cases are added to the total for their line (`LINE_A`, `LINE_B`, `LINE_C`) and to the grand shippable total.
- **Held runs (`QUALITY_HOLD`):** their cases are **not** shippable yet. They are added to a separate held total (`heldCases`), and each one gets a note for the morning shift: `Held: <cases> cases on <lineId>, run <runId>`.
- **No duplicate notes:** if the same note appears twice, it is kept only once. Notes are listed in file-name order.

The program also checks every row as it reads it, so a broken row cannot quietly change the totals. See [section 7](#7-improvement-beyond-the-brief).

### Deliverables Map

| File | What it is |
| :--- | :--- |
| [DIAGNOSIS.md](DIAGNOSIS.md) | What was wrong with the starter code, why, and which problem is most dangerous. It is the oldest commit in this repository (`e531365`), made before any code change. `git log` lists the newest commit first, so it appears at the bottom. |
| [DESIGN.md](DESIGN.md) | How the fixed program works, why it was built this way, and how to add `"REWORK"` runs safely. |
| [build.sh](build.sh) | One command that compiles everything, runs the tests, and (with `verify`) runs the stress checks. Needs JDK 21. |
| [src/main/java/](src/main/java/) | The program: `RunType`, `ShiftRecord`, `LogParser`, `LogReaders`, `LogFileProcessor`, `FileTally`, `BatchTally`, plus the test tools `LogGenerator` and `StressHarness`. |
| [src/test/java/BatchTallyTest.java](src/test/java/BatchTallyTest.java) | 15 tests. No test library is needed. A failing test prints its name, the expected value and the actual value, and exits with code `1`. |
| [data/EXPECTED.txt](data/EXPECTED.txt) | The correct answer for the 150 files: `822257,73815,740` (shippable total, held cases, held-run notes). |
| [pom.xml](pom.xml) | Maven project file set to Java 21 and UTF-8. |

---

## 2. Running & Verifying It

You need **JDK 21**. Nothing else is needed.

| Command | What it does | What you should see |
| :--- | :--- | :--- |
| `./build.sh` | Compiles the program and the tests, then runs the 15 tests. | `All BatchTallyTest checks passed (15/15).` and exit code `0` |
| `./build.sh verify` | Does `./build.sh`, then runs `tally 16`, `stress 100 1` and `stress 200 16`. | 15/15 tests pass, the totals below, `0 wrong`, and every reader closed (`15000/15000` and `30000/30000`) |
| `java -cp target/classes BatchTally tally 16` | Runs one nightly tally with 16 worker threads. (`tally` with no number, or `run`, uses 8 threads.) | `LINE_A: 272569`, `LINE_B: 275978`, `LINE_C: 273710`, `Held cases: 73815 (740 held runs)`, `Grand shippable total: 822257` |
| `java -cp target/classes BatchTally generate` | Rebuilds the 150 log files and `data/EXPECTED.txt` from a fixed random seed. | `Generated 150 files. Expected: grand total 822257, held cases 73815, 740 held-run notes.` |
| `java -cp target/classes BatchTally stress 100 1` | Runs the tally 100 times with 1 thread and counts wrong answers. | `0 wrong`, `100 correct`, `opened: 15000, closed: 15000` |
| `java -cp target/classes BatchTally stress 200 16` | Runs the tally 200 times with 16 threads and counts wrong answers. | `0 wrong`, `200 correct`, `opened: 30000, closed: 30000` |
| `java -cp target/classes BatchTally tally zero` | Any unknown command, extra word, or number that is not a whole number of at least 1. | A clear message (for example `threads must be a whole number, got: 'zero'`), the usage line, and exit code `2`. Nothing is run. |

### Verbatim Captured Output (`./build.sh verify` on JDK 21)

```text
[PASS] runTypeAcceptsOnlyKnownValues
[PASS] shiftRecordRejectsBadValues
[PASS] logParserReportsFileLineAndRowForBadRows
[PASS] logFileProcessorAlwaysClosesItsReader
[PASS] fileTallyCannotBeChangedAfterItIsBuilt
[PASS] fileTallyMergeAddsCountsAndDropsDuplicateNotes
[PASS] totalsNeverOverflowSilently
[PASS] methodsRejectBadArguments
[PASS] batchTallyMergesInFileNameOrder
[PASS] batchTallyFailsWholeRunWhenOneWorkerFails
[PASS] batchTallyMatchesExpectedTotals
[PASS] reportPrintsLinesInNameOrder
[PASS] commandLineParsesArgumentsAndRejectsBadOnes
[PASS] generatorWritesLogsMatchingItsExpectedFile
[PASS] stressHarnessReportsFailuresWithTheirCause
All BatchTallyTest checks passed (15/15).
Shippable cases per line:
  LINE_A: 272569
  LINE_B: 275978
  LINE_C: 273710
Held cases: 73815 (740 held runs)
Grand shippable total: 822257
--- 100 runs on 1 threads: 0 wrong, 0 with a crashed worker, 100 correct
--- log readers opened: 15000, closed: 15000
--- 200 runs on 16 threads: 0 wrong, 0 with a crashed worker, 200 correct
--- log readers opened: 30000, closed: 30000
```

---

## 3. How the Code Is Organised

### Class Responsibilities

Each class has one job.

| Class | Its job |
| :--- | :--- |
| [RunType.java](src/main/java/RunType.java) | The kinds of run: `Standard` and `QualityHold`. `RunType.parse` turns the text `STANDARD` or `QUALITY_HOLD` into a `RunType`, and rejects anything else (including `null` and blank). It is a `sealed interface`, so no other kinds can exist. |
| [ShiftRecord.java](src/main/java/ShiftRecord.java) | Holds one checked row: `lineId`, `runId`, `runType`, `cases`. Refuses `null` or blank ids, a `null` run type, and negative cases. Zero cases is allowed. |
| [LogParser.java](src/main/java/LogParser.java) | Turns one line of text into a `ShiftRecord`. Skips blank lines. If a line is broken, the error names the file, the line number and the row. |
| [LogFileProcessor.java](src/main/java/LogFileProcessor.java) | One worker job for one file. Gets a reader from `LogReaders.open` inside `try-with-resources`, reads every line, and builds that file's `FileTally`. The reader is always closed, even if something goes wrong. If an `IOException` happens, the message says whether it was while opening, reading (with the line number) or closing. |
| [LogReaders.java](src/main/java/LogReaders.java) | Opens each log file as UTF-8 and counts every reader opened and closed (`OPENED`, `CLOSED`), so tests and the stress tool can prove nothing is left open. |
| [FileTally.java](src/main/java/FileTally.java) | The counts for one file: shippable cases per line, held cases, and held-run notes. Once built it cannot be changed. Its `Builder` adds rows and merges other `FileTally` results, using `Math.addExact` so a total can never overflow silently. |
| [BatchTally.java](src/main/java/BatchTally.java) | The coordinator. Finds and sorts the files, runs the workers with `ExecutorService.invokeAll`, checks each `Future.get()` in file-name order, adds up the results, and prints the report. `main` checks the command line (`parseCommand`) and hands `generate` and `stress` to the test tools below. |
| [LogGenerator.java](src/main/java/LogGenerator.java) | Test tool. Writes the 150 sample logs and `EXPECTED.txt` from a fixed seed. Not used by the nightly tally. |
| [StressHarness.java](src/main/java/StressHarness.java) | Test tool. Runs the tally many times, counts wrong and failed runs, prints the cause of the first few failures, and reports the reader counts. Not used by the nightly tally. |

### Scope Boundaries

- `LogReaders` opens every reader and counts every open and close. `BatchTally` does **not** open files, read rows or split CSV text, and workers do not call back into `BatchTally`.
- `LogFileProcessor` decides when a reader is closed: it calls `LogReaders.open` inside `try-with-resources`, so the reader closes when the block ends, even after an error.
- `LogGenerator` and `StressHarness` are test tools. The nightly tally never calls them.
- One `BatchTally` object is meant for one caller. `tally` is `synchronized`, so two calls on the same object cannot mix their results, but its result fields should be read by the thread that called `tally`.
- `LogParser` is the only place that splits CSV text.
- `FileTally.Builder` is the only place that adds numbers together and removes duplicate notes.

### Step-by-Step Data Flow

1. **Find and sort the files.** `BatchTally.listData` finds every `*.log` file in `data/` and sorts them by file name. The sort fixes the **merge order** at the end. The files themselves are still read **in parallel** by the worker threads.
2. **Run the workers.** `BatchTally.tally` makes one `LogFileProcessor` job per file and hands them all to a thread pool with `invokeAll(tasks)`. Each worker opens its file with `LogReaders.open` and fills its own private `FileTally.Builder`, so workers never share data while they run.
3. **Wait for everyone.** `invokeAll` waits until **every** file has finished. It has no time limit and does not stop other workers when one fails. If the main thread is interrupted while it waits, `shutdownNow()` stops the workers and the `InterruptedException` is passed on.
4. **Check the results in file-name order.** `BatchTally` calls `Future.get()` on each result, in the same order as the sorted files. If a worker failed, its exception is thrown at that point and the tally stops. Nothing is printed, and `totals`, `heldCases` and `warnings` stay empty.
5. **Add everything up.** If every worker succeeded, `FileTally.Builder.merge` adds the results together one by one, in file-name order. So the answer, and the order of the notes, is the same on every run.

---

## 4. What Was Wrong -> What Changed

The starter code's problems are explained in [DIAGNOSIS.md](DIAGNOSIS.md). The starter `BatchTally.java` itself is not stored in this repository.

| Problem (from DIAGNOSIS.md) | Why it happened | How it is fixed now |
| :--- | :--- | :--- |
| Wrong shippable and held totals when many threads run | 16 workers changed the same `HashMap` (`totals`) and `long` (`heldCases`) at the same time, so some additions were lost. | Each worker counts into its own private `FileTally.Builder`. Only the main thread adds the results together, after all workers finish. |
| Workers crashing (`ConcurrentModificationException`, 50 of 200 runs) | Workers read and changed the same `ArrayList` of notes at the same time. | Each worker keeps its own notes. The main thread merges them, and a `LinkedHashSet` removes duplicates. |
| Failures were hidden and partial totals were printed | Nothing checked whether each worker finished properly. | Workers are `Callable<FileTally>` jobs. `BatchTally` checks every `Future.get()` and fails the whole tally on the first error it finds, with no partial totals. |
| Files never closed (`30,000` opened, `0` closed) | `openLog` returned a reader that nobody closed. | `LogFileProcessor` uses `LogReaders.open` inside `try-with-resources`, so every reader is closed. |
| Run types checked as plain text | Only `"STANDARD"` and `"QUALITY_HOLD"` were checked with `if` statements, so any other run type was quietly not counted (DIAGNOSIS.md, Section 3, item 5). | `RunType` is a `sealed interface`. Unknown text is rejected by `RunType.parse`, and the code uses a `switch` with no `default` branch. |

---

## 5. Key Decisions & Trade-offs

| What we did | Instead of | Why |
| :--- | :--- | :--- |
| Give each worker its own private counts, then add them up at the end | Locks (`synchronized`) or `ConcurrentHashMap` around shared data | No shared data means no lost updates and no crashes, with nothing to lock. Work still runs in parallel. Adding up in file-name order gives the same answer every time. |
| `invokeAll(tasks)` and then check every `Future.get()` | Starting `Runnable` jobs and not checking them | `invokeAll` waits for every worker, so every reader is closed before we look at results. `Future.get()` passes a worker's exception back to us, so failures are never hidden. |
| `try-with-resources` in `LogFileProcessor`, reader made by `LogReaders.open` | Closing readers by hand | Java closes the reader automatically, even after an error. `LogReaders` stays the one place that counts opens and closes. |
| Readers opened by their own class, `LogReaders` | Workers calling back into `BatchTally.openLog` | Workers do not depend on the coordinator, and there is still one place that counts every open and close. |
| `LogGenerator` and `StressHarness` as their own classes | Keeping `generate` and `stress` inside `BatchTally` | `BatchTally` stays focused on the nightly job. The test tools can be changed without touching it. |
| `shutdownNow()` if the main thread is interrupted while waiting | Only `shutdown()` | `shutdown()` lets running workers carry on with files nobody will look at. `shutdownNow()` interrupts them, and the `InterruptedException` is passed on to the caller. |
| Read-only results (`ShiftRecord` record, `FileTally` with `Map.copyOf` and `List.copyOf`) | Objects that can be changed later | Once a worker hands back its result, nobody can change it by accident. |
| `sealed interface RunType` with `Standard` and `QualityHold` | Plain text and `if`/`else` chains | Unknown run types are rejected when the row is read, and the compiler checks that every `switch` handles every kind of run. |

---

## 6. Adding the Upcoming `"REWORK"` Run Type (Concrete Walkthrough)

`"REWORK"` is a new kind of run the cannery says is coming. It is **not** added yet. Today `RunType` allows only `Standard` and `QualityHold`, and a `REWORK` row is rejected with `Unknown run type: 'REWORK'`.

To add it later:

1. **In `RunType.java`:**
   - Add `String REWORK_TOKEN = "REWORK";`, add `record Rework() implements RunType {}`, and add `RunType.Rework` to the `permits` list.
   - Add `case REWORK_TOKEN -> new Rework();` to `RunType.parse`. **This step must be done by hand.** `parse` switches on text and has a `default` branch, so the compiler cannot remind you.
2. **Build, and let the compiler find the rest:**
   - `RunType.csvToken()` and `FileTally.Builder.add` both `switch` over `RunType` with **no `default` branch**. Because `RunType` is sealed, the build fails until each of them has a `case Rework` line. The compiler may show these one at a time. Fix one, build again, and repeat until it builds.
   - Then decide the business rule for rework cases inside `FileTally.Builder.add`.
3. **Update the tests:** change `runTypeAcceptsOnlyKnownValues` (it checks that only two kinds exist and that `REWORK` is rejected), and add tests for how rework rows are counted.

**What the compiler does not check:** it only checks a `switch` over `RunType` that has **no `default` branch**. A `default` branch, or an `if`/`instanceof` chain, would quietly accept the new kind without handling it. So new code should use a `switch` without `default`.

---

## 7. Improvement Beyond the Brief

### What the Brief Asked For vs. What Was Added

The brief asked us to fix the wrong totals and crashes, close the files, stop hiding failures, and prepare for `"REWORK"`.

The extra improvement is **strict row checking with clear error messages**: a broken or impossible row can never quietly change the totals.

- **`ShiftRecord`** refuses `null` or blank `lineId` and `runId`, a `null` `runType`, and negative `cases`.
- **`LogParser`** splits each row with `line.split(",", -1)`, so a trailing comma or a missing column is caught. Every error names the file, the line number and the row, and keeps the original error as its `cause`.
- **`FileTally.Builder`** adds with `Math.addExact`, so a total that grows too large throws an error instead of wrapping round to a wrong number.

### Why It Matters (Corrupt Input: Unguarded Parsing vs. Rebuilt)

| Broken row | Without row checks | Now |
| :--- | :--- | :--- |
| Negative cases, for example `LINE_B,LINE_B-S1-1,STANDARD,-5` | A plain number parse accepts `-5`, and 5 cases are quietly taken off the total. | The tally fails with `Invalid record in <file> at line <n> (offending row: '...'): cases must not be negative, got: -5`. No totals are printed. |
| Extra or missing column, for example `LINE_A,R1,STANDARD,10,` | A plain `split(",")` drops the empty last field, so the row looks fine. | The tally fails with `Malformed record in <file> at line <n>: expected 4 fields, found 5`. |
| Not a number, for example `LINE_A,R1,STANDARD,abc` | A `NumberFormatException` with no file name or line number. | The error names the file, the line and the bad value `'abc'`. |

The person fixing the problem knows exactly which file and line to open, instead of searching 150 files.

### Concrete Proof in the Test Suite

- `shiftRecordRejectsBadValues` checks every `ShiftRecord` rule and its exact message.
- `logParserReportsFileLineAndRowForBadRows` checks that a trailing comma, a missing column, a non-number, an unknown run type and a negative number each give the full file, line and row in the message.
- `totalsNeverOverflowSilently` checks that adding past the largest `long` throws `ArithmeticException`.
- `batchTallyFailsWholeRunWhenOneWorkerFails` checks that a `-5` row fails the whole tally with no partial totals.

---

## 8. Failures & Exceptions Reference

| What goes wrong | Exception | Thrown by | Message names |
| :--- | :--- | :--- | :--- |
| Row has the wrong number of fields | `IllegalArgumentException` | `LogParser.parseLine` | File, line number, field count, the row |
| `cases` is not a whole number | `IllegalArgumentException` (cause: `NumberFormatException`) | `LogParser.parseLine` | File, line number, the row, the bad value |
| Run type is unknown, blank or `null` | `IllegalArgumentException` | `RunType.parse` (wrapped by `LogParser.parseLine` when it comes from a file) | File, line number, the row, the bad run type |
| Blank id, `null` value or negative cases in a row | `IllegalArgumentException` (from a file) or `NullPointerException` (direct call) | `ShiftRecord` (wrapped by `LogParser.parseLine` when it comes from a file) | File, line number, the row, the rule that failed |
| File cannot be opened, read or closed | `IOException` | `LogFileProcessor.call` | `Failed opening <file>`, `Failed reading <file> at line <n>`, or `Failed closing <file> after reading <n> lines`, plus the original error as `cause` |
| Any worker fails | The worker's own exception | `BatchTally.tally` (taken out of `Future.get()`) | Same as above. Thrown after every file has finished. No totals are printed. |
| A total grows past the largest `long` | `ArithmeticException` | `FileTally.Builder` (`Math.addExact`) | Java's standard overflow message |
| The main thread is interrupted while waiting | `InterruptedException` | `invokeAll` inside `BatchTally.tally`, which then calls `shutdownNow()` to interrupt the workers | Java's standard message |
| A method gets `null`, or a number below 1 for `threads` or `runs` | `NullPointerException` or `IllegalArgumentException` | `FileTally`, `LogParser`, `LogReaders`, `LogFileProcessor`, `BatchTally`, `StressHarness` | The argument name and, for numbers, the bad value |
| Bad command line (unknown command, extra words, a number that is not a whole number of at least 1) | `IllegalArgumentException`, caught in `main` | `BatchTally.parseCommand` | The bad word or value, then the usage line. Exit code `2`. |
| A run fails during `stress` | Counted, not thrown | `StressHarness.stress` | The run number, its totals, and `failed with: <the exception>` for the first 10 bad runs |

---

## 9. Tests & Before/After Evidence

### Regression Tests (`src/test/java/BatchTallyTest.java`)

Each test checks one rule. The tests run in this order.

| Test | The rule it checks |
| :--- | :--- |
| `runTypeAcceptsOnlyKnownValues` | `RunType.parse` accepts `STANDARD` and `QUALITY_HOLD` (spaces trimmed) and rejects `REWORK`, blank and `null` with exact messages. `RunType` is sealed and allows only `Standard` and `QualityHold`. |
| `shiftRecordRejectsBadValues` | `ShiftRecord` allows zero cases and rejects `null` or blank ids, a `null` run type and negative cases, with exact messages. |
| `logParserReportsFileLineAndRowForBadRows` | Blank lines are skipped, a good row is read correctly, and five kinds of bad row each produce a message with the file, line and row. |
| `logFileProcessorAlwaysClosesItsReader` | The reader is closed after a good file (1 opened, 1 closed) and after a bad row on line 2 (1 opened, 1 closed). A missing file opens nothing (0 and 0). |
| `fileTallyCannotBeChangedAfterItIsBuilt` | Changing the caller's map or list later does not change the `FileTally`, and its map and list are read-only. |
| `fileTallyMergeAddsCountsAndDropsDuplicateNotes` | Merging adds shippable and held cases, and the same held-run note is kept once. |
| `totalsNeverOverflowSilently` | Adding past the largest `long` throws `ArithmeticException` for both line totals and held cases. |
| `methodsRejectBadArguments` | `null` or out-of-range arguments to `FileTally`, `LogParser`, `LogFileProcessor` and `BatchTally` are refused with the exact message. |
| `batchTallyMergesInFileNameOrder` | `listData` sorts files by name, and the tally lists held-run notes in file-name order with duplicates removed. |
| `batchTallyFailsWholeRunWhenOneWorkerFails` | A bad row in one file, or one unreadable file, fails the whole tally. No partial totals are kept, and every opened reader is closed. |
| `batchTallyMatchesExpectedTotals` | The real 150 files give exactly the numbers in `data/EXPECTED.txt` with 16 threads, and all 150 readers are closed. |
| `reportPrintsLinesInNameOrder` | The printed report lists lines in name order, then held cases, then the grand total, exactly as before. |
| `commandLineParsesArgumentsAndRejectsBadOnes` | `run`, `tally [threads]`, `generate` and `stress [runs] [threads]` parse with the same defaults as before. Unknown commands, extra words, non-numbers and numbers below 1 are rejected with exact messages. |
| `generatorWritesLogsMatchingItsExpectedFile` | `generate` (in a temporary folder) removes old logs, writes 150 files and an `EXPECTED.txt` equal to the one in `data/`, and a real tally of those files matches it. |
| `stressHarnessReportsFailuresWithTheirCause` | `stress` counts correct runs, counts failed runs, prints the exception that caused each failure, and every reader is closed. |

The tests are listed once, by name and method, in `allTests()`. A test cannot be listed but never run.

**Not covered by these tests:** the last few lines of `main` (printing the usage line and calling `System.exit`). The argument parsing they depend on is tested through `parseCommand`.

### Before & After Metrics

The "before" numbers come from [DIAGNOSIS.md](DIAGNOSIS.md). The "after" numbers come from the output in section 2.

| Check | Starter code | Now |
| :--- | :--- | :--- |
| `stress 100 1` (1 thread) | `100` correct, `0` wrong, `0` crashed | `100` correct, `0` wrong, `0` crashed |
| `stress 100 1` readers opened / closed | `15,000` / `0` | `15,000` / `15,000` |
| `stress 200 16` (16 threads) | `0` correct, `200` wrong, `50` crashed | `200` correct, `0` wrong, `0` crashed |
| `stress 200 16` readers opened / closed | `30,000` / `0` | `30,000` / `30,000` |
| Totals with 16 threads | Wrong, and different every run (for example `453,055` or `766,465`) | `822257` shippable, `73815` held, `740` notes, matching `data/EXPECTED.txt` |

### Kept on Purpose

- The printed report looks exactly as before (`Shippable cases per line:`, `Held cases:`, `Grand shippable total:`), and so does the held-run note (`Held: <cases> cases on <lineId>, run <runId>`). Anything that reads this output still works.
- The commands `tally`, `generate` and `stress` and their defaults are unchanged, so the checks in `DIAGNOSIS.md` and `build.sh` still run the same way. The one difference: an unknown command used to run a tally quietly, and now it is rejected with a message and exit code `2`.
