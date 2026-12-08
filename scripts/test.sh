#!/usr/bin/env bash
# Single entry point for Insto's tests. Locally, run the smallest set that covers the change; CI runs the full gate.
#
#   scripts/test.sh changed      tests related to the files changed against origin/main (default; nothing for docs only)
#   scripts/test.sh jvm          plain JVM tests through Gradle, no Robolectric (~1 minute once compiled)
#   scripts/test.sh robolectric  only the Robolectric tests (the slow part)
#   scripts/test.sh all          the whole unit-test suite
#   scripts/test.sh ci           the blocking gate GitHub runs on every PR: checks, logic tests, debug APK and lint
#   scripts/test.sh advisory     the non-blocking tests (Robolectric flows, source-scanning rules); CI only reports them
#   scripts/test.sh isolated     every test class in its own JVM: finds tests that depend on another class's leftovers
#   scripts/test.sh core         Android-free tests without the Android SDK (scripts/test-phone-core.py)
#   scripts/test.sh <Pattern>…   only matching test classes, e.g. InstinctDoorbellFlowTest '*Gemini*'
#   scripts/test.sh gradle <…>   Gradle itself, with the SDK, key and repositories of the tests (scripts/bootstrap-dev.sh)
#
# Extra Gradle flags can go in GRADLE_ARGS, e.g. GRADLE_ARGS=--offline scripts/test.sh jvm
# Repositories: INSTO_MAVEN_MIRROR=1 resolves Maven Central through Google's mirror, INSTO_MAVEN_MIRROR=0 through
# Central. Unset: the mirror in cloud sessions (CLAUDE_CODE_REMOTE); elsewhere one check of Central, saved in
# .gradle/insto-maven-repos and reused (delete that file to check again). --offline never checks.
# A cold environment (no Gradle distribution, SDK packages missing, or not prepared by scripts/bootstrap-dev.sh for
# the current build scripts) gets a warning; with --offline, an error before Gradle starts.
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-changed}
if [[ "$mode" == -h || "$mode" == --help ]]; then
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"
  exit 0
fi

# The SDK, the debug key, the repositories and the warm/cold check: scripts/dev-env.sh, shared with the bootstrap.
source scripts/dev-env.sh

# Gradle runs only: the Android SDK, the debug key and the repositories are set up once, on first use.
gradle_flags=()
prepared=
prepare_gradle() {
  [[ -n "$prepared" ]] && return
  prepared=1
  insto_use_default_sdk
  insto_ensure_debug_keystore
  local policy cold
  policy=$(insto_repo_policy)
  if [[ "$policy" == mirror ]]; then
    echo "Resolving Maven Central through Google's mirror (scripts/gradle/central-mirror.init.gradle.kts)." >&2
    gradle_flags=(-I scripts/gradle/central-mirror.init.gradle.kts)
  fi
  [[ "$mode" == gradle ]] && return  # scripts/bootstrap-dev.sh is what warms the environment
  cold=$(insto_cold_reason "$policy")
  [[ -z "$cold" ]] && return
  # Offline, a cold environment can only fail, after a long configuration: say why now instead.
  if [[ " ${GRADLE_ARGS:-} " == *" --offline "* ]]; then
    echo "The environment is cold: $cold. --offline would fail; run scripts/bootstrap-dev.sh first." >&2
    exit 3
  fi
  echo "The environment is cold: $cold. This run downloads what it lacks; scripts/bootstrap-dev.sh prepares it once." >&2
}

run_gradle() { prepare_gradle; ./gradlew ${GRADLE_ARGS:-} "${gradle_flags[@]}" "$@"; }
gradle() { run_gradle :app:testDebugUnitTest "$@"; }

changed_files() {
  local base
  base=$(git merge-base HEAD origin/main 2>/dev/null || git rev-parse HEAD~1)
  { git diff --name-only "$base"; git diff --name-only; git ls-files --others --exclude-standard; } | sort -u
}

changed_patterns() {
  grep -E '^app/src/(main|test)/java/.*\.kt$' | while read -r path; do
    local name
    name=$(basename "$path" .kt)
    if [[ "$path" == app/src/test/* ]]; then
      [[ "$name" == *Test ]] && echo "*.$name"
    else
      echo "*.$name*Test"
    fi
  done | sort -u
}

# The fast checks of the workflow's `checks` job.
ci_checks() {
  local expected
  expected=$(grep -oE 'SHA-256: `[0-9a-f]{64}`' app/libs/README.md | grep -oE '[0-9a-f]{64}')
  echo "$expected  app/libs/android-vad-webrtc-2.0.10.aar" | sha256sum --check --strict
  node scripts/test-bitacora-gs.js
  (cd relay/insto-webpush-relay && npm test)
}

case "$mode" in
  all) gradle ;;
  ci)
    ci_checks
    # The workflow's blocking `test` job, task for task.
    run_gradle --continue -PinstoTests=blocking testDebugUnitTest assembleDebug lintDebug
    python3 scripts/summarize-android-tests.py --require-results 'Blocking Android checks' success /dev/null app/build/test-results/testDebugUnitTest
    echo "scripts/test.sh ci: the blocking gate GitHub runs passed (advisory tests: scripts/test.sh advisory)." >&2
    ;;
  advisory) gradle -PinstoTests=advisory ;;
  jvm) gradle -PinstoTests=jvm ;;
  isolated) GRADLE_ARGS="${GRADLE_ARGS:-} -I scripts/gradle/isolate-test-classes.init.gradle.kts --no-configuration-cache" gradle --rerun ;;
  robolectric) gradle -PinstoTests=robolectric ;;
  core) python3 scripts/test-phone-core.py ;;
  gradle) shift; run_gradle "$@" ;;
  changed)
    files=$(changed_files)
    mapfile -t patterns < <(changed_patterns <<<"$files")
    if [[ ${#patterns[@]} -gt 0 ]]; then
      printf 'Tests related to the change: %s\n' "${patterns[*]}" >&2
      args=()
      for pattern in "${patterns[@]}"; do args+=(--tests "$pattern"); done
      # A changed production file may have no test of its own: instoLenientFilter makes that not an error.
      gradle "${args[@]}" -PinstoLenientFilter
    elif grep -qE '^(app/|gradle/|scripts/gradle/|gradlew|[^/]*\.gradle\.kts$|gradle\.properties$)' <<<"$files"; then
      echo "Build changes without Kotlin changes against origin/main: running the JVM tests." >&2
      gradle -PinstoTests=jvm
    else
      echo "No changes against origin/main that affect the Android build: nothing to compile or test." >&2
    fi
    ;;
  *)
    args=()
    for pattern in "$@"; do args+=(--tests "$( [[ "$pattern" == *'*'* || "$pattern" == *.* ]] && echo "$pattern" || echo "*.$pattern")"); done
    gradle "${args[@]}"
    ;;
esac
