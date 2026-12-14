#!/usr/bin/env bash
# Single entry point for Insto's tests. Locally, run the smallest set that covers the change; CI runs the full gate.
#
#   scripts/test.sh changed      the checks the changed files need, against origin/main (default; see below)
#   scripts/test.sh jvm          plain JVM tests through Gradle, no Robolectric (~1 minute once compiled)
#   scripts/test.sh robolectric  only the Robolectric tests (the slow part)
#   scripts/test.sh all          the whole unit-test suite
#   scripts/test.sh ci           the blocking gate GitHub runs on every PR: checks, logic tests, debug APK and lint
#   scripts/test.sh advisory     remaining flows and source checks, failing on anything outside the baseline
#   scripts/test.sh isolated     every test class in its own JVM: finds tests that depend on another class's leftovers
#   scripts/test.sh core         Android-free tests without the Android SDK (scripts/test-phone-core.py)
#   scripts/test.sh <Pattern>…   only matching test classes, e.g. InstinctDoorbellFlowTest '*Gemini*'
#   scripts/test.sh gradle <…>   Gradle itself, with the SDK, key and repositories of the tests (scripts/bootstrap-dev.sh)
#
# changed sorts the changed files (committed since the merge base with origin/main, staged, unstaged, untracked,
# deleted and both sides of a rename) by kind: documentation runs nothing; Kotlin runs the tests whose names match;
# resources, the Manifest, assets and Android configuration compile the app and run lint; build files and
# dependencies run the JVM tests; Bash, Python, the log's Apps Script and the relay run their own checks. Matching
# test names to file names does not guarantee coverage: CI runs the whole gate. INSTO_CHANGED_BASE=<commit> sets
# the base when origin/main is missing (shallow clones).
#
# Extra Gradle flags can go in GRADLE_ARGS, e.g. GRADLE_ARGS=--offline scripts/test.sh jvm
# Repositories: INSTO_MAVEN_MIRROR=1 resolves Maven Central through Google's mirror, INSTO_MAVEN_MIRROR=0 through
# Central. Unset: the mirror in cloud sessions (CLAUDE_CODE_REMOTE); elsewhere one check of Central, saved in
# .gradle/insto-maven-repos and reused (delete that file to check again). --offline never checks.
# A cold environment (no Gradle distribution, SDK packages missing, or not prepared by scripts/bootstrap-dev.sh for
# the current build scripts) gets a warning; with --offline, an error before Gradle starts.
#
# When Gradle fails, the log is classified as code (compilation, lint, tests), infrastructure (network, 403/429,
# Gradle distribution, SDK, unavailable dependency or plugin), memory, or unknown. Only a transient infrastructure
# failure (429, 5xx, a network error) is retried, once, after a wait that fits a budget of INSTO_RECOVERY_BUDGET
# seconds (120; Retry-After when the log shows one). Code, memory and unknown failures are reported, never retried.
# A cause retried in the last 10 minutes is not retried again. Only a complete advisory run with known test failures can override a Gradle test failure.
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

# --- Gradle runs: the log is kept to classify a failure; only transient infrastructure failures are retried once.
recovery_budget=${INSTO_RECOVERY_BUDGET:-120}
recovery_record=.gradle/insto-recovery
pending="the checks of this run"  # what is left to CI when a run is blocked; each mode says it more precisely
last_log=
gradle_started=

# Sets failure_kind (code, infrastructure, memory, unknown), failure_cause, and for infrastructure retry_wait: the
# seconds to wait before the one retry, empty when retrying cannot help. Only phrases that Gradle, the wrapper or
# Robolectric print count: an exception name alone may come from a test's own output.
classify_failure() {
  local log=$1 after
  failure_kind=unknown failure_cause="no known failure in the log" retry_wait=
  if grep -qE 'OutOfMemoryError|Java heap space|GC overhead limit exceeded|insufficient memory for the Java Runtime|Cannot allocate memory|daemon disappeared unexpectedly|DaemonDisappearedException' "$log"; then
    failure_kind=memory failure_cause="out of memory (a JVM heap, Metaspace, or the Gradle daemon killed)"
  elif grep -qE '^e: |Compilation error|Script compilation error|AAPT: error|Android resource (linking|compilation) failed|Manifest merger failed|Lint found [0-9]* ?errors' "$log"; then
    failure_kind=code failure_cause=$(code_cause "$log")
  elif grep -qE 'status code 429|response code: 429|429 Too Many Requests' "$log"; then
    failure_kind=infrastructure failure_cause="rate limited (HTTP 429) by $(failed_host "$log")" retry_wait=30
  elif grep -qE 'status code 403|response code: 403|403 Forbidden' "$log"; then
    failure_kind=infrastructure failure_cause="forbidden (HTTP 403) by $(failed_host "$log"): retrying the same request cannot help"
  elif grep -qE 'status code 5[0-9][0-9]|response code: 5[0-9][0-9]' "$log"; then
    failure_kind=infrastructure failure_cause="server error (HTTP 5xx) from $(failed_host "$log")" retry_wait=15
  elif grep -qE 'No cached version .*offline mode|available for offline mode' "$log"; then
    failure_kind=infrastructure failure_cause="--offline, and a dependency is not in the caches: run scripts/bootstrap-dev.sh online"
  elif grep -qE 'SDK location not found|Failed to find target with hash string|Failed to find Build Tool|failed to find target' "$log"; then
    failure_kind=infrastructure failure_cause="the Android SDK lacks a package (scripts/bootstrap-dev.sh installs it)"
  elif grep -qE 'Could not install Gradle distribution|Exception in thread "main" java\.(net|io)\.' "$log"; then
    failure_kind=infrastructure failure_cause="the Gradle distribution could not be downloaded" retry_wait=10
  elif grep -qE "Could not find [^ ]+:[^ ]+|Plugin \[id: [^]]*\] was not found" "$log"; then
    failure_kind=infrastructure failure_cause="a dependency or plugin is not in the repositories (a version that does not exist?)"
  elif grep -qE 'Could not (resolve|GET|HEAD|download)|Could not get resource|Failed to fetch maven artifact' "$log"; then
    failure_kind=infrastructure failure_cause="network error reaching $(failed_host "$log")" retry_wait=10
  elif grep -qE 'Execution failed for task .*:(compile|lint)' "$log"; then
    failure_kind=code failure_cause=$(code_cause "$log")
  elif grep -qE 'There were failing tests|tests completed, [0-9]+ failed|Execution failed for task .*:test' "$log"; then
    failure_kind=code failure_cause="tests failed (see the failures above)"
  fi
  # Retry-After, when a proxy or server message shows it, replaces the default wait.
  if [[ -n "$retry_wait" ]]; then
    after=$(grep -oiE 'Retry-After"?:? *"?[0-9]+' "$log" | grep -oE '[0-9]+$' | tail -n 1 || true)
    [[ -n "$after" ]] && retry_wait=$after
  fi
  return 0
}
code_cause() {
  if grep -qE 'AAPT: error|Android resource (linking|compilation) failed|Manifest merger failed' "$1"; then echo "Android resources or Manifest do not build"
  elif grep -qE 'Script compilation error|Could not compile build file' "$1"; then echo "a build script does not compile"
  elif grep -qE 'Lint found [0-9]* ?errors|Execution failed for task .*:lint' "$1"; then echo "Android lint found errors (see the lint report)"
  else echo "Kotlin does not compile (the e: lines above)"; fi
}
failed_host() {
  local host
  host=$(grep -oE 'https?://[^/ '"'"'"]+' "$1" | grep -vE 'gradle\.org/(docs|help)|help\.gradle\.org|scans\.gradle' | tail -n 1 || true)
  echo "${host:-a repository}"
}

# A retry this cause already got from an earlier run in the last 10 minutes, so that agent, script and Gradle do not
# multiply the attempts.
retried_recently() {
  local cause=$1 when saved
  [[ -f "$recovery_record" ]] || return 1
  IFS=$'\t' read -r when saved <"$recovery_record" || return 1
  [[ "$saved" == "$cause" && $(( $(date +%s) - when )) -lt 600 ]]
}

gradle_once() {
  local status
  touch "$gradle_started" || return 1
  set +e
  ./gradlew ${GRADLE_ARGS:-} "${gradle_flags[@]}" "$@" 2>&1 | tee "$last_log"
  status=$?
  set -e
  return "$status"
}

# Gradle's own requests already retry a few times within seconds; this adds at most one run, and only here.
run_gradle() {
  prepare_gradle
  local status=0 started=$SECONDS
  last_log=$(mktemp "${TMPDIR:-/tmp}/insto-gradle.XXXXXX")
  gradle_started=$last_log.start
  gradle_once "$@" || status=$?
  [[ $status -eq 0 ]] && { forget_log; return 0; }
  classify_failure "$last_log"
  if [[ "$failure_kind" == infrastructure && -n "$retry_wait" && "$mode" != gradle ]]; then
    if retried_recently "$failure_cause"; then
      report_blocked "$status" "already retried for this cause in the last 10 minutes"
    elif (( retry_wait > recovery_budget )); then
      report_blocked "$status" "the server asks to wait ${retry_wait} s, beyond the recovery budget of ${recovery_budget} s"
    else
      echo "scripts/test.sh: infrastructure: $failure_cause. One retry in ${retry_wait} s." >&2
      mkdir -p "$(dirname "$recovery_record")"
      printf '%s\t%s\n' "$(date +%s)" "$failure_cause" >"$recovery_record"
      sleep "$retry_wait"
      status=0
      gradle_once "$@" || status=$?
      [[ $status -eq 0 ]] && { forget_log; echo "scripts/test.sh: the retry passed." >&2; return 0; }
      classify_failure "$last_log"
      [[ "$failure_kind" == infrastructure ]] && report_blocked "$status" "the retry failed too"
    fi
  elif [[ "$failure_kind" == infrastructure ]]; then
    local why="retrying cannot help"
    [[ -n "$retry_wait" ]] && why="the bootstrap's own runs are not retried here"
    report_blocked "$status" "$why"
  fi
  case "$failure_kind" in
    code) echo "scripts/test.sh: code: $failure_cause. Not a network problem: not retried; fix the code (no repository, cache or SDK change helps)." >&2 ;;
    memory) echo "scripts/test.sh: memory: $failure_cause. Not retried. Try GRADLE_ARGS=--max-workers=2, or ./gradlew --stop to free other daemons." >&2 ;;
    unknown) echo "scripts/test.sh: Gradle failed (exit $status) with no known cause in the log: not retried, and not assumed to be the network. Read the failure above." >&2 ;;
  esac
  echo "scripts/test.sh: full log in $last_log (after $((SECONDS - started)) s)." >&2
  [[ -n "${keep_log:-}" ]] || rm -f "$gradle_started"
  return "$status"
}
# A successful run's log goes, unless changed mode still has to read it (keep_log).
forget_log() { [[ -n "${keep_log:-}" ]] || rm -f "$last_log" "$gradle_started"; }
report_blocked() {
  {
    echo "scripts/test.sh: blocked by infrastructure: $failure_cause ($2)."
    echo "  Pending: $pending. Leave them to CI (the pull request's test job); do not retry by hand or change repositories, caches or the SDK for this."
    if [[ "$failure_cause" == *maven-central.storage-download.googleapis.com* ]]; then
      echo "  The mirror is unavailable: INSTO_MAVEN_MIRROR=0 uses Maven Central instead (Gradle resolves everything again)."
    fi
  } >&2
}

# Force just the test task. Compilation, resource processing and lint keep their caches.
verified_tests() {
  local suite=$1 status=0 outcome=success summary verdict=0
  local -a verify=(--require-results) tasks=(:app:testDebugUnitTest --rerun)
  shift
  if [[ "$suite" != selected ]]; then
    tasks+=("-PinstoTests=$suite")
    verify+=(--suite "$suite")
  fi
  if [[ "$suite" == advisory ]]; then
    verify+=(--baseline app/src/test/advisory-baseline.txt --fail-on-new)
  fi
  run_gradle_keep "${tasks[@]}" "$@" || { status=$?; outcome=failure; }
  summary=$(python3 -I scripts/summarize-android-tests.py "${verify[@]}" --newer-than "$gradle_started" \
    "Android tests ($suite)" "$outcome" "$last_log" app/build/test-results/testDebugUnitTest) || verdict=$?
  echo "$summary"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then echo "$summary" >>"$GITHUB_STEP_SUMMARY"; fi
  if (( status != 0 && (status != 1 || verdict != 0) )); then return "$status"; fi
  rm -f "$last_log" "$gradle_started"
  return "$verdict"
}

# After a successful test run: whether tests ran now, were up to date, came from the build cache, or none matched.
report_tests() {
  local summary
  if grep -qE '^> Task :app:testDebugUnitTest UP-TO-DATE' "$1"; then
    echo "scripts/test.sh: the selected tests are up to date: they passed before on this same code; none ran now." >&2
  elif grep -qE '^> Task :app:testDebugUnitTest FROM-CACHE' "$1"; then
    echo "scripts/test.sh: the selected tests came from the build cache (passed with identical inputs); none ran now." >&2
  elif summary=$(python3 scripts/summarize-android-tests.py --newer-than "$gradle_started" 'Selected tests' success \
                   "$1" app/build/test-results/testDebugUnitTest 2>/dev/null) && [[ "$summary" == *'All passed.'* ]]; then
    echo "scripts/test.sh: ${summary##*$'\n'}" >&2
  else
    echo "scripts/test.sh: compiled, but no specific tests ran: no test matched the change." >&2
  fi
}
# --- changed: which files changed, and which checks each kind needs.
note() { echo "$*" >&2; }

change_base() {
  local ref base
  if [[ -n "${INSTO_CHANGED_BASE:-}" ]]; then git rev-parse --verify "$INSTO_CHANGED_BASE^{commit}"; return; fi
  for ref in origin/main main; do
    git rev-parse -q --verify "$ref^{commit}" >/dev/null || continue
    if base=$(git merge-base HEAD "$ref" 2>/dev/null); then
      # A stale origin/main makes main's newer commits look like the branch's: more tests than needed, never fewer.
      (( $(git rev-list --count "$base..HEAD") <= 30 )) ||
        note "HEAD is $(git rev-list --count "$base..HEAD") commits ahead of $ref: if $ref is stale, git fetch origin main narrows the selection."
      echo "$base"
      return
    fi
    note "No common history with $ref (shallow clone): comparing with $ref itself, which also lists main's own changes."
    git rev-parse "$ref"
    return
  done
  if git rev-parse -q --verify 'HEAD~1^{commit}' >/dev/null; then
    note "No origin/main or main: comparing with HEAD~1 only. Earlier commits of the branch are not covered; set INSTO_CHANGED_BASE=<commit> or fetch main (git fetch origin main)."
    git rev-parse HEAD~1
  fi
}

# Every path that changed, one per line: deletions and both sides of a rename included.
changed_files() {
  local base
  base=$(change_base)
  {
    if [[ -n "$base" ]]; then
      git diff --name-only --no-renames "$base"
    elif git rev-parse -q --verify HEAD >/dev/null; then
      git diff --name-only --no-renames HEAD
    fi
    git ls-files --others --exclude-standard
  } | sort -u
  [[ -n "$base" ]] || echo "?unknown-base"
}

# The test classes named after the changed Kotlin files: *Foo*Test for production code, the class itself for a test,
# and the tests that mention a changed test helper.
changed_patterns() {
  grep -E '^app/src/(main|test)/java/.*\.kt$' | while read -r path; do
    local name
    name=$(basename "$path" .kt)
    if [[ "$path" == app/src/test/* && "$name" == *Test ]]; then
      echo "*.$name"
    elif [[ "$path" == app/src/test/* ]]; then
      grep -rlw --include='*Test.kt' "$name" app/src/test/java 2>/dev/null | sed 's#.*/\(.*\)\.kt$#*.\1#' || true
    else
      echo "*.$name*Test"
    fi
  done | sort -u
}

# The kind of each changed path (see the header).
change_kind() {
  case "$1" in
    '?unknown-base') echo unknown-base ;;
    docs/instinct-bitacora.gs|scripts/test-bitacora-gs.js) echo apps-script ;;
    docs/instinct-catalog*) echo catalog ;;
    relay/*) echo relay ;;
    scripts/gradle/*|build.gradle.kts|settings.gradle.kts|gradle.properties|gradle/wrapper/*|gradlew|gradlew.bat) echo build ;;
    gradle/libs.versions.toml) echo dependencies ;;
    scripts/*.sh|scripts/*/*.sh) echo bash ;;
    scripts/*.py|scripts/*/*.py) echo python ;;
    app/src/test/test-tiers.txt|app/src/test/advisory-baseline.txt) echo ci-only ;;
    *.md|docs/*|*.txt|LICENSE*|metadata.json) echo docs ;;
    .github/*) echo ci-only ;;
    app/src/main/java/*.kt|app/src/test/java/*.kt) echo kotlin ;;
    app/src/main/res/*|app/src/main/AndroidManifest.xml|app/src/main/assets/*|app/src/main/aidl/*|app/libs/*.aar|app/build.gradle.kts|app/proguard-rules.pro|app/lint-baseline.xml|app/src/main/baseline-prof.txt) echo android ;;
    app/src/androidTest/*) echo android-test ;;
    app/src/test/resources/*) echo test-resources ;;
    app/*) echo build ;;
    *) echo other ;;
  esac
}

changed_mode() {
  local files kinds path kind status=0 run_jvm= android= lint= check
  local -a patterns=() gradle_args=() checks=() skipped=()
  files=$(changed_files)
  if [[ -z "$files" ]]; then
    note "No changes against origin/main: nothing to compile or test."
    return 0
  fi
  kinds=$(while read -r path; do echo "$(change_kind "$path") $path"; done <<<"$files")
  mapfile -t patterns < <(changed_patterns <<<"$files")
  while read -r kind path; do
    case "$kind" in
      unknown-base) note "The base of the change is unknown (no origin/main, main or HEAD~1): running the JVM tests."; run_jvm=1 ;;
      catalog) patterns+=('*.InstinctCatalogJsonTest' '*.InstinctMailboxTest' '*.InstinctRoutinesTest') ;;
      build) run_jvm=1 ;;
      dependencies) run_jvm=1 android=1 lint=1 ;;
      android) android=1 lint=1 ;;
      test-resources)
        mapfile -t -O "${#patterns[@]}" patterns < <(grep -rlF --include='*Test.kt' "$(basename "$path")" app/src/test/java 2>/dev/null |
          sed 's#.*/\(.*\)\.kt$#*.\1#' || true)
        ;;
      apps-script) checks+=('node scripts/test-bitacora-gs.js') ;;
      relay) checks+=('(cd relay/insto-webpush-relay && npm test)') ;;
      bash)
        case "$path" in
          scripts/test.sh|scripts/dev-env.sh|scripts/test-test-sh.sh) checks+=('bash scripts/test-test-sh.sh') ;;
        esac
        case "$path" in
          scripts/bootstrap-dev.sh|scripts/dev-env.sh|scripts/test-bootstrap-dev.sh) checks+=('bash scripts/test-bootstrap-dev.sh') ;;
        esac
        case "$path" in
          scripts/release-gate.sh|scripts/test-release-gate.sh) checks+=('bash scripts/test-release-gate.sh') ;;
        esac
        [[ -f "$path" ]] && checks+=("bash -n $path")
        ;;
      python)
        case "$path" in
          scripts/test-phone-core.py|scripts/test-phone-core-download.py) checks+=('python3 -I scripts/test-phone-core-download.py') ;;
          scripts/android_test_inventory.py|scripts/test-summarize-android-tests.py|scripts/summarize-android-tests.py) checks+=('python3 -I scripts/test-summarize-android-tests.py') ;;
        esac
        [[ -f "$path" ]] && checks+=("python3 -I -c 'import ast, sys; ast.parse(open(sys.argv[1]).read())' $path")
        ;;
      ci-only) skipped+=("$path: only CI runs workflows") ;;
      android-test) skipped+=("$path: instrumented tests run on a device, not here nor in CI") ;;
    esac
  done <<<"$kinds"
  [[ "$files" == *app/libs/*.aar* ]] && checks+=('ci_checks_vad')

  # Checks outside Gradle, each once.
  mapfile -t checks < <(printf '%s\n' "${checks[@]}" | awk 'NF && !seen[$0]++')
  for check in "${checks[@]}"; do
    case "$check" in
      node*) command -v node >/dev/null || { skipped+=("$check: no node here"); continue; } ;;
      *npm*) command -v npm >/dev/null || { skipped+=("$check: no npm here"); continue; } ;;
    esac
    note "Check: $check"
    if [[ "$check" == ci_checks_vad ]]; then vad_checksum || status=1; else eval "$check" || status=1; fi
  done

  mapfile -t patterns < <(printf '%s\n' "${patterns[@]}" | awk 'NF && !seen[$0]++')
  if [[ -n "$run_jvm" ]]; then
    note "Build files changed: the JVM tests.${patterns[*]:+ Robolectric tests among ${patterns[*]} run in CI.}"
    gradle_args=(-PinstoTests=jvm)
    pending="the JVM tests"
  elif [[ ${#patterns[@]} -gt 0 ]]; then
    note "Tests related to the change: ${patterns[*]}"
    note "(Chosen by file name: a match does not guarantee coverage, and CI runs the whole gate.)"
    for pattern in "${patterns[@]}"; do gradle_args+=(--tests "$pattern"); done
    # A changed production file may have no test of its own: instoLenientFilter makes that not an error.
    gradle_args+=(-PinstoLenientFilter)
    pending="the tests ${patterns[*]}"
  elif [[ -n "$android" ]]; then
    # Compiles main and test sources, resources and the Manifest, without running a test.
    gradle_args=(--tests insto.changed.CompileOnly -PinstoLenientFilter)
    pending="compiling the app"
  fi
  if [[ -n "$lint" ]]; then
    note "Android resources, Manifest, configuration or dependencies changed: compiling and lintDebug."
    gradle_args+=(--continue :app:lintDebug)
    pending+=" and lintDebug"
  fi

  if [[ ${#gradle_args[@]} -gt 0 ]]; then
    run_gradle_keep :app:testDebugUnitTest "${gradle_args[@]}" || status=$?
    if [[ $status -eq 0 && -n "$last_log" ]]; then
      if [[ -n "$run_jvm" || ${#patterns[@]} -gt 0 ]]; then report_tests "$last_log"
      else note "scripts/test.sh: compiled; no tests were selected for this change."; fi
    fi
    rm -f "$last_log" "$gradle_started"
  elif [[ ${#checks[@]} -eq 0 ]]; then
    note "No changes against origin/main that affect the Android build: nothing to compile or test."
  fi
  for check in "${skipped[@]}"; do note "Not checked here: $check."; done
  return "$status"
}

# run_gradle, keeping the log of a successful run for report_tests.
run_gradle_keep() {
  local status=0
  keep_log=1 run_gradle "$@" || status=$?
  return "$status"
}

vad_checksum() {
  local expected
  expected=$(grep -oE 'SHA-256: `[0-9a-f]{64}`' app/libs/README.md | grep -oE '[0-9a-f]{64}')
  echo "$expected  app/libs/android-vad-webrtc-2.0.10.aar" | sha256sum --check --strict
}

# The fast checks of the workflow's `checks` job.
ci_checks() {
  vad_checksum
  python3 -I scripts/test-summarize-android-tests.py
  bash scripts/test-test-sh.sh
  bash scripts/test-bootstrap-dev.sh
  bash scripts/test-release-gate.sh
  node scripts/test-bitacora-gs.js
  (cd relay/insto-webpush-relay && npm test)
}

case "$mode" in
  all) pending="the whole unit-test suite"; verified_tests all ;;
  ci|blocking)
    if [[ "$mode" == ci ]]; then ci_checks; fi
    pending="the blocking gate (logic tests, assembleDebug, lintDebug)"
    verified_tests blocking --continue :app:assembleDebug :app:lintDebug
    ;;
  advisory)
    pending="the advisory tests"
    coverage=()
    if [[ "${GITHUB_REF:-}" == refs/heads/main && "${GITHUB_EVENT_NAME:-}" == workflow_dispatch ]]; then
      coverage=(-PinstoCoverage :app:createDebugUnitTestCoverageReport)
    fi
    verified_tests advisory --continue "${coverage[@]}"
    ;;
  jvm) pending="the JVM tests"; verified_tests jvm ;;
  isolated) pending="the isolated run"; GRADLE_ARGS="${GRADLE_ARGS:-} -I scripts/gradle/isolate-test-classes.init.gradle.kts --no-configuration-cache" verified_tests all ;;
  robolectric) pending="the Robolectric tests"; verified_tests robolectric ;;
  core) python3 scripts/test-phone-core.py ;;
  gradle) shift; run_gradle "$@" ;;
  changed) changed_mode ;;
  *)
    args=()
    for pattern in "$@"; do args+=(--tests "$( [[ "$pattern" == *'*'* || "$pattern" == *.* ]] && echo "$pattern" || echo "*.$pattern")"); done
    pending="the tests $*"
    verified_tests selected "${args[@]}"
    ;;
esac
