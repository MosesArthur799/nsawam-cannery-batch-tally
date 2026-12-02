# Nsawam Cannery: What Is Wrong With the Nightly Tally Program

## 1. Environment & How I Tested

- **Java Runtime:** OpenJDK 21 (checked with `java -version`)
- **Build command:** `javac -d target/classes src/main/java/*.java`
- **Quiet Mode command (1 worker, 100 runs):** `java -cp target/classes BatchTally stress 100 1`
- **Busy Mode command (16 workers, 200 runs):** `java -cp target/classes BatchTally stress 200 16`

### Test Results

1. **Busy Mode (16 workers sharing the 150 files, repeated 200 times):**
   - **200 out of 200 runs gave the wrong total.**
   - **50 out of 200 runs had a worker crash mid-job.**
   - **0 runs were completely right.**
   - **30,000 log readers were opened, and 0 were closed.** The program's own closed counter stayed at `0`.
   - *Example:* On one run (`run 0`), a worker crashed and the program reported **453,055** cases instead of the real **822,257**. On another run (`run 3`), **nobody crashed**, but it still reported **766,465** cases instead of **822,257**, and **73,608** held cases instead of **73,815**.

2. **Quiet Mode (1 worker doing all 150 files alone, repeated 100 times):**
   - **100 out of 100 runs gave the exact right total.**
   - **0 workers crashed.**
   - **15,000 log readers were opened, and 0 were closed.**

---

## 2. Summary of What Happens and When

- **Wrong case counts:** Happens **only when several workers run at the same time**. The missing amount changes every run.
- **Worker crashes:** Happens **only when several workers run at the same time** (50 out of 200 runs).
- **Files left open:** Happens **100% of the time**. Even with 1 worker, **no file is ever closed**.
- **Adding "Rework" runs later:** A hidden trap for the future. A new run type could be missed without any warning.

### Why it only happens sometimes, and only when busy

- Two workers only clash if they touch the same total at almost the same instant. For any one update, that is rare.
- But 16 workers update the same 3 line totals and the same held total thousands of times in every run. So some clashes happen in every run, and all 200 busy runs were wrong.
- Thread timing is different every run. So a different amount is lost each time.
- With 1 worker, nothing overlaps. So every run is right. The mistake is always in the code. It only shows when several workers run at once.
- Crashes are rarer (50 of 200 runs) than wrong totals (200 of 200). A crash needs one worker to add a note at the exact moment another worker is reading the list. That window is smaller.

---

## 3. Why These Problems Happen

The line numbers below point to the original starter `BatchTally.java`, as it was handed over before any fix. That starter file is not stored in this repository, so these line numbers do not match the fixed `BatchTally.java`.

1. **Workers overwrite each other's counts (`BatchTally.java`, lines 19–21, 49–52):**
   - All 16 workers add their numbers to **one shared scoreboard** (`totals` and `heldCases`) at the same time.
   - Example: `LINE_A` shows `10,000`. Two workers read it at the same split-second. Worker 1 adds `50` and writes `10,050`. Worker 2, who also saw `10,000`, adds `80` and writes `10,080`. Worker 1's `50` cases are gone.
   - Adding to a total takes three steps: read the number, add to it, write it back. Nothing stops two workers from doing these steps at the same time.
   - With 1 worker, nobody else touches the scoreboard, so every number is right.

2. **Workers crash when reading and writing warning notes at the same time (`BatchTally.java`, lines 59–65):**
   - One worker is going through the shared `warnings` list. At the same moment, another worker adds a note to it. Java stops the first worker with `ConcurrentModificationException`.
   - Checking "is this note already there?" and adding the note are two separate steps. Two workers can both see "not there" and both add it. So the note count can also be wrong, even when nothing crashes.

3. **Crashes are hidden (`BatchTally.java`, lines 54–56, 69–71):**
   - When a worker crashes or cannot read a file, the program does not stop or warn anyone.
   - This happens because nothing checks whether each worker finished. The worker's error has nowhere to go, so the main program never hears about it.
   - The crashed worker loses the rest of the file it was reading. No row after the crash point is counted.
   - The program still prints a partial total as if everything worked.

4. **Files are opened and never closed (`BatchTally.java`, line 41):**
   - Every time the program opens a log file (`openLog`), it never closes it.
   - The program's own counter proves this: 30,000 readers opened, `0` closed.
   - The test runs did not hit an operating-system `Too many open files` error. But every open reader holds a file handle until the program ends. This is a resource-exhaustion risk: a longer job, or a night with more files, would run out of file handles and fail.

5. **Run names are checked as plain text (`BatchTally.java`, lines 48–53):**
   - The code checks `"STANDARD"` and `"QUALITY_HOLD"` with simple text `if` statements. Any other run type matches neither check, so its cases are quietly not counted. When the cannery adds `"REWORK"` runs, those cases would be lost without a warning.

---

## 4. Which Problem Is Most Dangerous for the Cannery (Worst to Least)

1. **#1 Worst: Silent wrong numbers and miscounted held cases.** The program finishes with no warning and gives false totals. If held cases are miscounted, **uninspected fruit could be shipped to customers**, or orders could be shorted. Because the report looks normal, nobody knows to recount.
2. **#2: Silent worker crashes.** A crashed worker stops mid-file and loses the rest of that file's rows, and nobody is told.
3. **#3: Running out of file handles.** Every reader is left open (0 of 30,000 closed). Testing did not reach the operating-system limit, but a bigger or longer job would, and the night job would stop. Staff would have to count by hand, but at least nobody is given wrong numbers.
4. **#4: Future risk when adding "Rework" runs.** Rework cases could be skipped without warning if the code does not check run types strictly.

### How the five causes map to the four ranked impacts

| Cause in Section 3 | Ranked impact in Section 4 |
| :--- | :--- |
| 1. Workers overwrite each other's counts | #1 Silent wrong numbers |
| 2. Workers crash on the shared warnings list | #2 Silent worker crashes (the lost rows and wrong note count also add to #1) |
| 3. Crashes are hidden | #2 Silent worker crashes (the partial total it prints also adds to #1) |
| 4. Files are opened and never closed | #3 Running out of file handles |
| 5. Run names are checked as plain text | #4 Future risk when adding "Rework" runs |