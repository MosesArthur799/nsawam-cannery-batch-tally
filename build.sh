#!/usr/bin/env bash
set -euo pipefail

case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) CP_SEP=';' ;;
    *) CP_SEP=':' ;;
esac

mkdir -p target/classes target/test-classes
javac -d target/classes src/main/java/*.java
javac -cp target/classes -d target/test-classes src/test/java/*.java
java -cp "target/classes${CP_SEP}target/test-classes" BatchTallyTest

if [ "${1:-test}" = "verify" ]; then
    java -cp target/classes BatchTally tally 16
    java -cp target/classes BatchTally stress 100 1
    java -cp target/classes BatchTally stress 200 16
fi
