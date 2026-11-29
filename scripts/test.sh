#!/usr/bin/env bash
# Single entry point for Insto's tests. Pick the smallest set that covers the change:
#
#   scripts/test.sh changed      tests related to the files changed against origin/main (default)
#   scripts/test.sh jvm          plain JVM tests through Gradle, no Robolectric (~1 minute once compiled)
#   scripts/test.sh robolectric  only the Robolectric tests (the slow part)
#   scripts/test.sh all          the whole suite, as CI runs it
#   scripts/test.sh core         Android-free tests without the Android SDK (scripts/test-phone-core.py)
#   scripts/test.sh <Pattern>…   only matching test classes, e.g. InstinctDoorbellFlowTest '*Gemini*'
#
# Extra Gradle flags can go in GRADLE_ARGS, e.g. GRADLE_ARGS=--offline scripts/test.sh jvm
# INSTO_MAVEN_MIRROR=1 forces Google's mirror of Maven Central (it is picked on its own when Central refuses).
set -euo pipefail
cd "$(dirname "$0")/.."

# Cloud sessions and some proxies get 403/429 from Maven Central, which used to fail every Robolectric test while
# it downloaded its Android jars. Then resolve (and let Robolectric download) through Google's mirror of it.
mirror=()
status=$(curl -s -o /dev/null -m 10 -w '%{http_code}' https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom || true)
if [[ "${INSTO_MAVEN_MIRROR:-}" == 1 || "$status" != 200 ]]; then
  echo "Maven Central answers ${status:-nothing} here (or INSTO_MAVEN_MIRROR=1): using Google's mirror of it." >&2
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

mode=${1:-changed}
case "$mode" in
  all) gradle ;;
  jvm) gradle -PinstoTests=jvm ;;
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
  -h|--help) sed -n '2,12p' "$0" ;;
  *)
    args=()
    for pattern in "$@"; do args+=(--tests "$( [[ "$pattern" == *'*'* || "$pattern" == *.* ]] && echo "$pattern" || echo "*.$pattern")"); done
    gradle "${args[@]}"
    ;;
esac
