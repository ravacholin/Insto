#!/usr/bin/env bash
# Tests for scripts/test.sh, without network, Android SDK or Gradle: curl, keytool and gradlew are doubles that log
# their calls in a temporary copy of the repository. Run: bash scripts/test-test-sh.sh
set -euo pipefail
src=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0
n=0

fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }
expect_eq() { [[ "$2" == "$3" ]] || fail "$1: expected '$3', got '$2'"; }
calls() { [[ -f "$repo/$1.log" ]] && wc -l <"$repo/$1.log" | tr -d ' ' || echo 0; }

# A fresh copy of the repository with test.sh and the doubles; origin/main is the first commit.
new_repo() {
  repo="$work/repo$((++n))"
  mkdir -p "$repo/scripts" "$repo/bin" "$repo/gradle/wrapper"
  cp "$src/scripts/test.sh" "$src/scripts/dev-env.sh" "$repo/scripts/"
  echo 'print("core ok")' >"$repo/scripts/test-phone-core.py"
  echo 'distributionUrl=https\://services.gradle.org/distributions/gradle-9.3.1-bin.zip' \
    >"$repo/gradle/wrapper/gradle-wrapper.properties"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/gradlew.log"\nexit "${FAKE_GRADLE_EXIT:-0}"\n' "$repo" >"$repo/gradlew"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/curl.log"\nprintf %%s "${FAKE_CURL_STATUS:-200}"\n' "$repo" >"$repo/bin/curl"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/keytool.log"\ntouch debug.keystore\n' "$repo" >"$repo/bin/keytool"
  chmod +x "$repo/gradlew" "$repo/bin/curl" "$repo/bin/keytool"
  (cd "$repo" && git init -q && echo '.gradle' >.gitignore && echo '*.log' >>.gitignore && echo bin >>.gitignore &&
    git add -A && git -c user.name=t -c user.email=t@t commit -qm init && git update-ref refs/remotes/origin/main HEAD)
}

# A warm environment for the given repository policy: the distribution unpacked, an SDK and a matching record.
warm() {
  local guh="$repo/gradle-home"
  mkdir -p "$guh/wrapper/dists/gradle-9.3.1-bin/x" "$repo/sdk/platforms/android-36.1" "$repo/sdk/build-tools/36.0.0"
  touch "$guh/wrapper/dists/gradle-9.3.1-bin/x/gradle-9.3.1-bin.zip.ok" "$repo/sdk/platforms/android-36.1/android.jar"
  install -m 755 /dev/null "$repo/sdk/build-tools/36.0.0/aapt2"
  (cd "$repo" && source scripts/dev-env.sh && printf 'build=%s\nrepos=%s\n' "$(insto_build_hash)" "$1" >"$guh/insto-bootstrap")
}

# Runs scripts/test.sh in the copy with a clean environment plus the given VAR=value pairs, then the arguments.
run() {
  local env_args=()
  while [[ $# -gt 0 && "$1" == *=* ]]; do env_args+=("$1"); shift; done
  set +e
  output=$(cd "$repo" && env -u CLAUDE_CODE_REMOTE -u INSTO_MAVEN_MIRROR -u GRADLE_ARGS -u ANDROID_SDK_ROOT \
    ANDROID_HOME="$repo/sdk" GRADLE_USER_HOME="$repo/gradle-home" PATH="$repo/bin:$PATH" "${env_args[@]}" \
    bash scripts/test.sh "$@" 2>&1)
  status=$?
  set -e
}
gradle_args() { tail -n 1 "$repo/gradlew.log" 2>/dev/null || true; }
mirror_flag='-I scripts/gradle/central-mirror.init.gradle.kts'

# 1. Explicit mirror: no request to Central.
new_repo; run INSTO_MAVEN_MIRROR=1 jvm
expect_eq 'explicit mirror: exit' "$status" 0
expect_eq 'explicit mirror: curl calls' "$(calls curl)" 0
expect_eq 'explicit mirror: gradle args' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest -PinstoTests=jvm"

# 2. Cloud session: the mirror, with no check.
new_repo; run CLAUDE_CODE_REMOTE=true jvm
expect_eq 'cloud: curl calls' "$(calls curl)" 0
expect_eq 'cloud: gradle args' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest -PinstoTests=jvm"

# 3. An explicit decision wins over the cloud default.
new_repo; run CLAUDE_CODE_REMOTE=true INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'explicit central: curl calls' "$(calls curl)" 0
expect_eq 'explicit central: gradle args' "$(gradle_args)" ':app:testDebugUnitTest -PinstoTests=jvm'

# 4. Offline: no diagnostic request and nothing saved.
new_repo; warm central; run 'GRADLE_ARGS=--offline' jvm
expect_eq 'offline: curl calls' "$(calls curl)" 0
expect_eq 'offline: gradle args' "$(gradle_args)" '--offline :app:testDebugUnitTest -PinstoTests=jvm'
[[ ! -e "$repo/.gradle/insto-maven-repos" ]] || fail 'offline: saved a repository decision'

# 5. --help: no SDK, key, network or Gradle.
new_repo; run --help
expect_eq '--help: exit' "$status" 0
[[ "$output" == *'Single entry point'* ]] || fail "--help: no usage in output: $output"
expect_eq '--help: keytool calls' "$(calls keytool)" 0
expect_eq '--help: curl calls' "$(calls curl)" 0
expect_eq '--help: gradlew calls' "$(calls gradlew)" 0

# 6. core does not use Gradle: no key, no network.
new_repo; run core
expect_eq 'core: exit' "$status" 0
expect_eq 'core: keytool calls' "$(calls keytool)" 0
expect_eq 'core: curl calls' "$(calls curl)" 0

# 7. Elsewhere Central is checked once, and the decision is saved and reused.
new_repo; run FAKE_CURL_STATUS=429 jvm; run FAKE_CURL_STATUS=200 jvm
expect_eq 'checked once: curl calls' "$(calls curl)" 1
expect_eq 'checked once: saved' "$(cat "$repo/.gradle/insto-maven-repos")" mirror
expect_eq 'checked once: reused' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest -PinstoTests=jvm"
new_repo; run FAKE_CURL_STATUS=200 jvm
expect_eq 'central answers: gradle args' "$(gradle_args)" ':app:testDebugUnitTest -PinstoTests=jvm'
expect_eq 'central answers: saved' "$(cat "$repo/.gradle/insto-maven-repos")" central
expect_eq 'central answers: key created once' "$(calls keytool)" 1

# 8. GRADLE_ARGS and the current commands keep their Gradle invocation; Gradle's exit code is the script's.
new_repo; warm central
run INSTO_MAVEN_MIRROR=0 'GRADLE_ARGS=--offline --stacktrace' InstinctDoorbellFlowTest '*Gemini*' com.example.FooTest
expect_eq 'patterns' "$(gradle_args)" \
  '--offline --stacktrace :app:testDebugUnitTest --tests *.InstinctDoorbellFlowTest --tests *Gemini* --tests com.example.FooTest'
for set in all advisory robolectric; do
  run INSTO_MAVEN_MIRROR=0 "$set"
  want=':app:testDebugUnitTest'; [[ "$set" == all ]] || want+=" -PinstoTests=$set"
  expect_eq "$set" "$(gradle_args)" "$want"
done
run INSTO_MAVEN_MIRROR=0 isolated
expect_eq 'isolated' "$(gradle_args)" \
  '-I scripts/gradle/isolate-test-classes.init.gradle.kts --no-configuration-cache :app:testDebugUnitTest --rerun'
run INSTO_MAVEN_MIRROR=0 FAKE_GRADLE_EXIT=3 jvm
expect_eq 'gradle failure: exit' "$status" 3
run INSTO_MAVEN_MIRROR=0 'GRADLE_ARGS=--offline' FAKE_GRADLE_EXIT=1 Foo
expect_eq 'gradle failure with GRADLE_ARGS: exit' "$status" 1

# 9. changed: documentation only runs nothing; Kotlin runs its tests; build files alone run the JVM tests.
new_repo; echo doc >"$repo/NOTES.md"; run INSTO_MAVEN_MIRROR=0
expect_eq 'docs only: exit' "$status" 0
expect_eq 'docs only: gradlew calls' "$(calls gradlew)" 0
expect_eq 'docs only: keytool calls' "$(calls keytool)" 0
mkdir -p "$repo/app/src/main/java/com/example"; echo 'class Foo' >"$repo/app/src/main/java/com/example/Foo.kt"
run INSTO_MAVEN_MIRROR=0 changed
expect_eq 'kotlin change' "$(gradle_args)" ':app:testDebugUnitTest --tests *.Foo*Test -PinstoLenientFilter'
new_repo; echo '// x' >"$repo/build.gradle.kts"; run INSTO_MAVEN_MIRROR=0 changed
expect_eq 'build change' "$(gradle_args)" ':app:testDebugUnitTest -PinstoTests=jvm'

# 10. Warm environment: no warning. Cold: a warning that suggests the bootstrap, and Gradle still runs online.
new_repo; warm mirror; run INSTO_MAVEN_MIRROR=1 jvm
[[ "$output" != *cold* ]] || fail "warm: warned: $output"
new_repo; run INSTO_MAVEN_MIRROR=1 jvm
expect_eq 'cold online: exit' "$status" 0
[[ "$output" == *'gradle-9.3.1-bin is not downloaded'*'scripts/bootstrap-dev.sh'* ]] || fail "cold online: $output"
expect_eq 'cold online: gradlew calls' "$(calls gradlew)" 1

# 11. Cold and --offline: an error before Gradle, naming the cause and the bootstrap.
new_repo; run INSTO_MAVEN_MIRROR=1 'GRADLE_ARGS=--offline' jvm
expect_eq 'cold offline: exit' "$status" 3
expect_eq 'cold offline: gradlew calls' "$(calls gradlew)" 0
[[ "$output" == *'run scripts/bootstrap-dev.sh'* ]] || fail "cold offline: $output"
# Partial SDK, a dependency bump and another repository policy each make a prepared environment cold.
new_repo; warm mirror; rm "$repo/sdk/build-tools/36.0.0/aapt2"; run INSTO_MAVEN_MIRROR=1 'GRADLE_ARGS=--offline' jvm
[[ "$status" == 3 && "$output" == *'lacks build-tools;36.0.0'* ]] || fail "partial SDK: $status $output"
new_repo; warm mirror; mkdir -p "$repo/gradle"; echo 'okhttp = "5.0.0"' >"$repo/gradle/libs.versions.toml"
run INSTO_MAVEN_MIRROR=1 'GRADLE_ARGS=--offline' jvm
[[ "$status" == 3 && "$output" == *'dependencies or build scripts changed'* ]] || fail "dependency change: $output"
new_repo; warm mirror; run INSTO_MAVEN_MIRROR=0 'GRADLE_ARGS=--offline' jvm
[[ "$status" == 3 && "$output" == *'other repositories than central'* ]] || fail "policy change: $output"
# The bootstrap's own Gradle runs are never refused for being cold.
new_repo; run INSTO_MAVEN_MIRROR=1 gradle --offline :app:tasks
expect_eq 'gradle mode' "$(gradle_args)" "$mirror_flag --offline :app:tasks"

if [[ $failures -gt 0 ]]; then echo "scripts/test.sh: $failures failed checks." >&2; exit 1; fi
echo 'scripts/test.sh: all checks passed.'
