#!/usr/bin/env bash
# Usage: check-every-module-tested.sh <gradle --console=plain log>
# Fails when a module in settings.gradle has unit test sources but no test task of it ran tests,
# for example because none of the task names the workflow passes to Gradle exists in that module.
set -euo pipefail

log=$1
pattern='^> Task (:.+):(testFullDebugUnitTest|testDebugUnitTest|jvmTest|testAndroidHostTest|test)( (FROM-CACHE|FAILED))?$'

declare -A tested
while IFS= read -r line; do
    if [[ $line =~ $pattern ]]; then
        tested[${BASH_REMATCH[1]}]=1
    fi
done < "$log"

missing=0
for module in $(grep -oP "^include '\K:[^']+" settings.gradle); do
    dir=${module#:}
    dir=${dir//://}
    for sourceSet in test jvmTest commonTest androidHostTest; do
        if [[ -n $(find "$dir/src/$sourceSet" -type f \( -name '*.kt' -o -name '*.java' \) -print -quit 2>/dev/null) ]]; then
            if [[ -z ${tested[$module]:-} ]]; then
                echo "::error title=Untested module::$module has tests in src/$sourceSet but none of its test tasks ran"
                missing=$((missing + 1))
            fi
            break
        fi
    done
done

[[ $missing == 0 ]] || exit 1
echo "Every module with unit test sources had a test task that ran."
