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
#
# Extra Gradle flags can go in GRADLE_ARGS, e.g. GRADLE_ARGS=--offline scripts/test.sh jvm
# Repositories: INSTO_MAVEN_MIRROR=1 resolves Maven Central through Google's mirror, INSTO_MAVEN_MIRROR=0 through
# Central. Unset: the mirror in cloud sessions (CLAUDE_CODE_REMOTE); elsewhere one check of Central, saved in
# .gradle/insto-maven-repos and reused (delete that file to check again). --offline never checks.
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-changed}
if [[ "$mode" == -h || "$mode" == --help ]]; then
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"
  exit 0
fi

# Maven Central answers 403/429 to cloud sessions and some proxies, and a 429 fails the build instead of falling
# through to another repository. Mirror mode resolves Central through Google's mirror of it (and Robolectric's
# Android jars too). The choice must stay the same between runs: Gradle keeps metadata per repository, so switching
# repositories resolves everything again. A 200 for one POM does not prove the whole resolution works either, which
# is why cloud sessions never check.
policy_file=.gradle/insto-maven-repos
repo_policy() {
  case "${INSTO_MAVEN_MIRROR:-}" in
    1) echo mirror; return ;;
    0) echo central; return ;;
  esac
  if [[ -n "${CLAUDE_CODE_REMOTE:-}" ]]; then echo mirror; return; fi
  if [[ -f "$policy_file" ]]; then
    local saved
    saved=$(<"$policy_file")
    if [[ "$saved" == mirror || "$saved" == central ]]; then echo "$saved"; return; fi
  fi
  # Offline: no request at all, and nothing saved (the next online run decides).
  if [[ " ${GRADLE_ARGS:-} " == *" --offline "* ]]; then echo central; return; fi
  local status policy=central
  status=$(curl -s -o /dev/null -m 10 -w '%{http_code}' https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom || true)
  [[ "$status" == 200 ]] || policy=mirror
  mkdir -p "$(dirname "$policy_file")"
  echo "$policy" > "$policy_file"
  echo "Maven Central answered ${status:-nothing}: using $policy (saved in $policy_file)." >&2
  echo "$policy"
}

# Gradle runs only: the Android SDK, the debug key and the repositories are set up once, on first use.
gradle_flags=()
prepared=
prepare_gradle() {
  [[ -n "$prepared" ]] && return
  prepared=1
  # The Android SDK: local.properties, ANDROID_HOME, or the cloud environment's /root/android-sdk.
  if [[ ! -f local.properties && -z "${ANDROID_HOME:-}" && -d /root/android-sdk/platforms ]]; then
    export ANDROID_HOME=/root/android-sdk
  fi
  # The same ephemeral debug signing key the workflow creates (gitignored).
  if [[ ! -f debug.keystore ]]; then
    keytool -genkeypair -noprompt -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey \
      -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
  fi
  local policy
  policy=$(repo_policy)
  if [[ "$policy" == mirror ]]; then
    echo "Resolving Maven Central through Google's mirror (scripts/gradle/central-mirror.init.gradle.kts)." >&2
    gradle_flags=(-I scripts/gradle/central-mirror.init.gradle.kts)
  fi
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
