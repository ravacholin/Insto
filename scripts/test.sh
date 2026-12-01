#!/usr/bin/env bash
# Single entry point for Insto's tests. Pick the smallest set that covers the change:
#
#   scripts/test.sh changed      tests related to the files changed against origin/main (default)
#   scripts/test.sh jvm          plain JVM tests through Gradle, no Robolectric (~1 minute once compiled)
#   scripts/test.sh robolectric  only the Robolectric tests (the slow part)
#   scripts/test.sh all          the whole unit-test suite
#   scripts/test.sh ci           EXACTLY GitHub's blocking gate: checks, logic tests, debug APK and lint. Before every push.
#   scripts/test.sh advisory     the non-blocking tests (Robolectric flows, source-scanning rules); CI only reports them
#   scripts/test.sh isolated     every test class in its own JVM: finds tests that depend on another class's leftovers
#   scripts/test.sh core         Android-free tests without the Android SDK (scripts/test-phone-core.py)
#   scripts/test.sh <Pattern>…   only matching test classes, e.g. InstinctDoorbellFlowTest '*Gemini*'
#
# Extra Gradle flags can go in GRADLE_ARGS, e.g. GRADLE_ARGS=--offline scripts/test.sh jvm
# INSTO_MAVEN_MIRROR=1 forces Google's mirror of Maven Central (it is picked on its own when Central refuses).
set -euo pipefail
cd "$(dirname "$0")/.."

# The Android SDK: local.properties, ANDROID_HOME, or the cloud environment's /root/android-sdk.
if [[ ! -f local.properties && -z "${ANDROID_HOME:-}" && -d /root/android-sdk/platforms ]]; then
  export ANDROID_HOME=/root/android-sdk
fi
# The same ephemeral debug signing key the workflow creates (gitignored).
if [[ ! -f debug.keystore ]]; then
  keytool -genkeypair -noprompt -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey \
    -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi

# Cloud sessions and some proxies get 403/429 from Maven Central, which used to fail every Robolectric test while
# it downloaded its Android jars. Then resolve (and let Robolectric download) through Google's mirror of it.
mirror=()
status=$(curl -s -o /dev/null -m 10 -w '%{http_code}' https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom || true)
# Central rate-limits cloud sessions intermittently (a 200 here can still be a 429 for Gradle): always mirror there.
if [[ "${INSTO_MAVEN_MIRROR:-}" == 1 || -n "${CLAUDE_CODE_REMOTE:-}" || "$status" != 200 ]]; then
  echo "Using Google's mirror of Maven Central (Central answered ${status:-nothing}, or cloud session, or INSTO_MAVEN_MIRROR=1)." >&2
  mirror=(-I scripts/gradle/central-mirror.init.gradle.kts)
fi

gradle() { ./gradlew ${GRADLE_ARGS:-} "${mirror[@]}" :app:testDebugUnitTest "$@"; }

changed_patterns() {
  local base
  base=$(git merge-base HEAD origin/main 2>/dev/null || git rev-parse HEAD~1)
  { git diff --name-only "$base"; git diff --name-only; git ls-files --others --exclude-standard; } |
    sort -u | grep -E '^app/src/(main|test)/java/.*\.kt$' | while read -r path; do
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

mode=${1:-changed}
case "$mode" in
  all) gradle ;;
  ci)
    ci_checks
    # The workflow's blocking `test` job, task for task.
    ./gradlew ${GRADLE_ARGS:-} "${mirror[@]}" --continue -PinstoTests=blocking testDebugUnitTest assembleDebug lintDebug
    python3 scripts/summarize-android-tests.py --require-results 'Blocking Android checks' success /dev/null app/build/test-results/testDebugUnitTest
    echo "scripts/test.sh ci: the blocking gate GitHub runs passed (advisory tests: scripts/test.sh advisory)." >&2
    ;;
  advisory) gradle -PinstoTests=advisory ;;
  jvm) gradle -PinstoTests=jvm ;;
  isolated) GRADLE_ARGS="${GRADLE_ARGS:-} -I scripts/gradle/isolate-test-classes.init.gradle.kts --no-configuration-cache" gradle --rerun ;;
  robolectric) gradle -PinstoTests=robolectric ;;
  core) python3 scripts/test-phone-core.py ;;
  changed)
    mapfile -t patterns < <(changed_patterns)
    if [[ ${#patterns[@]} -eq 0 ]]; then
      echo "No Kotlin changes against origin/main: running the JVM tests." >&2
      gradle -PinstoTests=jvm
    else
      printf 'Tests related to the change: %s\n' "${patterns[*]}" >&2
      args=()
      for pattern in "${patterns[@]}"; do args+=(--tests "$pattern"); done
      # A changed production file may have no test of its own: instoLenientFilter makes that not an error.
      gradle "${args[@]}" -PinstoLenientFilter
    fi
    ;;
  -h|--help) sed -n '2,15p' "$0" ;;
  *)
    args=()
    for pattern in "$@"; do args+=(--tests "$( [[ "$pattern" == *'*'* || "$pattern" == *.* ]] && echo "$pattern" || echo "*.$pattern")"); done
    gradle "${args[@]}"
    ;;
esac
