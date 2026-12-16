#!/usr/bin/env bash
# Usage: test-task-summary.sh <gradle --console=plain log>
# Writes Markdown for the job summary to stdout and a notice annotation to stderr.
set -euo pipefail

log=$1
pattern='^> Task (:([^ ]+:)?(testFullDebugUnitTest|testDebugUnitTest|jvmTest|testAndroidHostTest|test))( (.+))?$'

declare -A outcome
while IFS= read -r line; do
    if [[ $line =~ $pattern ]]; then
        outcome[${BASH_REMATCH[1]}]=${BASH_REMATCH[5]:-EXECUTED}
    fi
done < "$log"

list() {
    for task in "${!outcome[@]}"; do
        if [[ ${outcome[$task]} == "$1" ]]; then echo "$task"; fi
    done | sort
}

count() { list "$1" | grep -c . || true; }

executed=$(count EXECUTED)
restored=$(count FROM-CACHE)
failed=$(count FAILED)

echo "## Unit test tasks"
echo
echo "A task restored from the build cache (FROM-CACHE) did not run its tests: it replayed the result"
echo "of an earlier run whose inputs were identical."
echo
echo "| Outcome | Tasks |"
echo "|---|---|"
for o in EXECUTED FROM-CACHE FAILED UP-TO-DATE NO-SOURCE SKIPPED; do
    echo "| $o | $(count "$o") |"
done
echo "| total | ${#outcome[@]} |"
for o in EXECUTED FROM-CACHE FAILED; do
    n=$(count "$o")
    [[ $n == 0 ]] && continue
    echo
    echo "<details><summary>$o ($n)</summary>"
    echo
    list "$o" | sed 's/^/- `/; s/$/`/'
    echo
    echo "</details>"
done

if [[ ${#outcome[@]} == 0 ]]; then
    echo "::error title=Unit test tasks::No test task outcome found in $log" >&2
    exit 1
fi
echo "::notice title=Unit test tasks::$executed executed, $restored restored from the build cache without running, $failed failed" >&2
