# Nsawam Cannery - How the Fixed Program Works

## 1. The Big Idea

The old program used 16 worker threads at once. They all wrote to one shared set of totals at the same time. They wrote over each other's numbers, and sometimes they crashed.

The fix is simple: **each worker gets its own private counts.**

- Each worker reads one file and counts it into its own `FileTally.Builder`.
- No other worker can touch those counts.
- When every worker is done, the main thread adds all the results together, one by one.

Because no two workers ever write to the same data, they cannot get in each other's way. The work still runs in parallel, so it stays fast.

---

## 2. What Happens, Step by Step

1. **Find and sort the files.** `BatchTally.listData` finds all 150 `.log` files and sorts them by name. The sort fixes the **merge order** at the end. The files are still read **in parallel** by the workers.
2. **Hand out the work.** `BatchTally.tally` makes one `LogFileProcessor` job per file and gives them to a thread pool with `invokeAll(tasks)`. Each job opens its file with `LogReaders.open`, reads it, and returns a `FileTally`.
3. **Wait for every file.** `invokeAll` waits until every job has finished. It has no time limit. If one job fails, the others still finish. If the main thread is interrupted while it waits, `shutdownNow()` stops the workers and the interrupt is passed on.
4. **Check the results in file-name order.** `BatchTally` calls `Future.get()` on each result, in sorted order. If any job failed, its error is thrown here and the tally stops. Nothing is printed, and the totals stay empty.
5. **Add it all up.** If every job succeeded, `FileTally.Builder.merge` adds the results together in file-name order. The answer, and the order of the held-run notes, is the same every time.

---

## 3. Who Does What

| Class | Its one job |
| :--- | :--- |
| `RunType` | The kinds of run: `Standard` (`STANDARD`) and `QualityHold` (`QUALITY_HOLD`). `RunType.parse` rejects any other text. |
| `ShiftRecord` | One checked row: line, run, kind of run, number of cases. |
| `LogParser` | Turns one line of text into a `ShiftRecord`. If the line is broken, the error names the file, the line and the row. |
| `LogReaders` | Opens each log file and counts every reader opened and closed. |
| `LogFileProcessor` | One worker job. Gets a reader from `LogReaders.open` inside `try-with-resources`, reads one file, and builds its `FileTally`. The reader is always closed, even after an error. |
| `FileTally` | One file's counts and held-run notes. Read-only once built. Its `Builder` adds rows and merges other results. |
| `BatchTally` | The coordinator. Sorts the files, runs the jobs with `invokeAll`, checks every `Future.get()` in file-name order, adds up the results and prints the report. `main` checks the command line and hands `generate` and `stress` to the test tools. |
| `LogGenerator` | Test tool. Writes the 150 sample logs and `EXPECTED.txt` from a fixed seed. The nightly tally never calls it. |
| `StressHarness` | Test tool. Runs the tally many times, counts wrong and failed runs, and prints the cause of each failure it shows. The nightly tally never calls it. |

**Who opens and closes files:** `LogReaders.open` opens each reader and counts it. `LogFileProcessor` is the only caller, and it uses `try-with-resources`, so Java closes the reader automatically when the block ends.

---

## 4. Why This Design and Not Another

| Choice | Other option | Why we chose this |
| :--- | :--- | :--- |
| Private counts per worker, added up at the end | Put locks (`synchronized`) or `ConcurrentHashMap` around the shared totals | With no shared data there is nothing to lock and nothing to get wrong. Locks would also make workers wait for each other. |
| `invokeAll` and then `Future.get()` on every result | Start `Runnable` jobs and never check them | `Future.get()` gives back a worker's error, so failures can never be hidden again. |
| `try-with-resources` | Calling `close()` by hand | Java always closes the reader, even when an error happens half-way through a file. |
| Readers opened by their own class, `LogReaders` | Workers calling back into `BatchTally.openLog` | Workers do not depend on the coordinator, and there is still one place that counts every open and close. |
| `LogGenerator` and `StressHarness` as their own classes | Keeping `generate` and `stress` inside `BatchTally` | `BatchTally` stays focused on the nightly job. The test tools can be changed without touching it. |
| `shutdownNow()` if the main thread is interrupted | Only `shutdown()` | `shutdown()` lets workers keep reading files nobody will look at. `shutdownNow()` interrupts them. |
| Read-only `FileTally` (`Map.copyOf`, `List.copyOf`) | Maps and lists that can still be changed | Once a worker hands back its result, nobody can change it by accident. |
| `sealed interface RunType` | Plain text compared with `if` statements | Unknown run types are rejected, and the compiler checks that every `switch` handles every kind of run (see section 6). |

---

## 5. My Improvement: Bad Rows Can Never Sneak Into the Totals

**In one sentence:** if a log has a broken or impossible row, the tally stops and says exactly where the row is.

**What counts as a bad row:**

- Too many or too few fields (checked in `LogParser` with `line.split(",", -1)`, which keeps empty fields so a trailing comma is caught).
- A blank line id or run id (checked in `ShiftRecord`).
- A number of cases that is not a whole number, or is below zero.
- A kind of run the program does not know.

**Why this matters to the cannery:**

- Without these checks, a row saying a run made `-5` cases would quietly take 5 cases off the total.
- Now that row stops the job with a message like `Invalid record in LINE_B_shift01.log at line 1 (offending row: '...'): cases must not be negative, got: -5`.
- The person fixing it knows which file and line to open, instead of searching 150 files.

**A small extra safety net:** `FileTally.Builder` adds with `Math.addExact`. If a total ever grew past the largest `long`, it would throw an error instead of wrapping round to a wrong number. Totals this large are not expected today, and the check costs almost nothing.

### Why one bad row stops the whole tally

| Choice | What the morning shift sees | Risk |
| :--- | :--- | :--- |
| Skip the bad row and print totals | A report that looks normal but is wrong. | A skipped held run could be shipped without inspection. This is the biggest risk in `DIAGNOSIS.md`. |
| **Stop and print nothing (chosen)** | A clear error with the file, line and row. | Someone fixes one line and runs the tally again. |

A wrong number that looks right cannot be caught later. A clear error can be fixed in minutes.

---

## 6. Getting Ready for the New "REWORK" Runs

The cannery says a new kind of run, **REWORK**, is coming. It is **not** added yet. `RunType` allows only `Standard` and `QualityHold`.

**How the compiler helps:** `RunType` is a `sealed interface`, so Java knows the full list of kinds. Two places in the code use a `switch` over `RunType` with **no `default` branch**: `RunType.csvToken()` and `FileTally.Builder.add`. If someone adds `Rework` to the list, the build fails until both places handle it.

**What the compiler does not catch:**

- A `switch` **with** a `default` branch, or an `if`/`instanceof` chain, would quietly accept `Rework` without handling it. New code should use a `switch` with no `default`.
- `RunType.parse` reads the text from the file. It switches on a `String` and has a `default` branch that rejects unknown text. So `case "REWORK"` must be added to `parse` **by hand**.

**Nothing is missed, even before REWORK is added:**

| What could happen | Starter code (from `DIAGNOSIS.md`) | Now |
| :--- | :--- | :--- |
| REWORK rows appear in the logs before the code supports them | Plain-text `if` checks matched neither `"STANDARD"` nor `"QUALITY_HOLD"`, so the rows were quietly not counted. | `RunType.parse` rejects them and the tally stops with `Unknown run type: 'REWORK'`, plus the file and line. |
| Someone adds `Rework` but forgets one `switch` | Nothing warned them. | The build fails until every `switch` with no `default` handles `Rework`. |

---

## 7. Why Each Problem Happened

`DIAGNOSIS.md` explains the problems for the cannery. This section adds the technical cause of each one.

| Problem | Technical cause |
| :--- | :--- |
| Cases went missing | Adding to a total takes three steps: read the number, add to it, write it back. Two threads can read the same old number at the same moment, and one thread's write wipes out the other's. The shared `HashMap` and `long` had no protection, and `HashMap` is not safe for many threads. |
| Workers crashed | One worker was going through the shared `ArrayList` of notes while another worker added to it. Java noticed the list changed mid-loop and threw `ConcurrentModificationException`. |
| Crashes were hidden | Nothing checked whether each worker finished. A crashed worker lost the rest of its file, and the program still printed its partial totals. |
| Files were left open | `openLog` opened every file and nothing closed it. This has nothing to do with threads, so it happened on every run, even with 1 thread. |
| Run types were fragile | Plain-text `if` checks ignore any run type they do not know, without telling anyone. |

### Why the counting problems came and went, and only under load

- Two threads only clash if they touch the same total at almost the same instant. For any one update, that is rare.
- With 16 threads updating the same 3 line totals and one held total thousands of times, those rare clashes happen many times in every run. So all 200 busy runs were wrong.
- Thread timing changes every run, so the amount lost changed every run.
- With 1 thread, nothing overlaps, so every run was right. The mistake was always in the code. It needed several threads at once to show up.
- Crashes (50 of 200 runs) were rarer, because a note had to be added **while** another worker was going through the list.
