#!/usr/bin/env bash
# Tests for scripts/bootstrap-dev.sh, without network, Android SDK or Gradle: java, keytool, gradlew and sdkmanager
# are doubles that log their calls (gradlew --version "downloads" the distribution, sdkmanager "installs" packages).
# Run: bash scripts/test-bootstrap-dev.sh
set -euo pipefail
src=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0
n=0

fail() { echo "FAIL: $*" >&2; failures=$((failures + 1)); }
expect_eq() { [[ "$2" == "$3" ]] || fail "$1: expected '$3', got '$2'"; }
calls() { [[ -f "$repo/$1.log" ]] && wc -l <"$repo/$1.log" | tr -d ' ' || echo 0; }
called() { grep -c -e "$2" "$repo/$1.log" 2>/dev/null || true; }

# A copy of the repository's scripts and build files with the doubles and a complete SDK in $repo/sdk.
new_repo() {
  repo="$work/repo$((++n))"
  mkdir -p "$repo/scripts" "$repo/bin" "$repo/gradle/wrapper" "$repo/app/src/test/java/com/example"
  cp "$src/scripts/test.sh" "$src/scripts/dev-env.sh" "$src/scripts/bootstrap-dev.sh" "$repo/scripts/"
  cp "$src/scripts/summarize-android-tests.py" "$src/scripts/android_test_inventory.py" "$repo/scripts/"
  cp "$src/gradle/wrapper/gradle-wrapper.properties" "$repo/gradle/wrapper/"
  printf '[versions]\nokhttp = "4.12.0"\n' >"$repo/gradle/libs.versions.toml"
  echo '  targetSdk = 36' >"$repo/app/build.gradle.kts"
  echo 'blocking com/example/CriticalFlowTest' >"$repo/app/src/test/test-tiers.txt"
  printf 'package com.example\nclass ProbeTest {\n  @Test fun ok() {}\n}\n' >"$repo/app/src/test/java/com/example/ProbeTest.kt"
  printf 'package com.example\n@RunWith(RobolectricTestRunner::class)\n@Config(sdk = [28])\nclass CriticalFlowTest {\n  @Test fun check() {}\n}\n' \
    >"$repo/app/src/test/java/com/example/CriticalFlowTest.kt"
  printf '@RunWith(RobolectricTestRunner::class)\n@Config(sdk = [35, 36])\nclass OtherTest\n' \
    >"$repo/app/src/test/java/com/example/OtherTest.kt"
  cat >"$repo/gradlew" <<EOF
#!/usr/bin/env bash
echo "\$*" >>"$repo/gradlew.log"
if [[ " \$* " == *" --version "* ]]; then
  mkdir -p "\$GRADLE_USER_HOME/wrapper/dists/gradle-9.3.1-bin/x"; touch "\$GRADLE_USER_HOME/wrapper/dists/gradle-9.3.1-bin/x/gradle-9.3.1-bin.zip.ok"
fi
if [[ " \$* " == *" -PinstoTests=jvm "* ]]; then
  echo '> Task :app:testDebugUnitTest'
  mkdir -p app/build/test-results/testDebugUnitTest
  echo '<testsuite name="com.example.ProbeTest" tests="1" failures="0" skipped="0" errors="0"><testcase classname="com.example.ProbeTest" name="ok"/></testsuite>' >app/build/test-results/testDebugUnitTest/TEST-probe.xml
fi
exit "\${FAKE_GRADLE_EXIT:-0}"
EOF
  printf '#!/usr/bin/env bash\necho "openjdk version \\"${FAKE_JAVA:-21}.0.9\\" 2025-10-21" >&2\n' >"$repo/bin/java"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/keytool.log"\ntouch debug.keystore\n' "$repo" >"$repo/bin/keytool"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/curl.log"\nprintf 200\n' "$repo" >"$repo/bin/curl"
  mkdir -p "$repo/sdk/cmdline-tools/latest/bin" "$repo/sdk/platforms/android-36.1" "$repo/sdk/build-tools/36.0.0"
  touch "$repo/sdk/platforms/android-36.1/android.jar"
  install -m 755 /dev/null "$repo/sdk/build-tools/36.0.0/aapt2"
  cat >"$repo/sdk/cmdline-tools/latest/bin/sdkmanager" <<EOF
#!/usr/bin/env bash
echo "\$*" >>"$repo/sdkmanager.log"
for package in "\$@"; do
  case "\$package" in
    platforms\;*) mkdir -p "$repo/sdk/platforms/\${package#*;}"; touch "$repo/sdk/platforms/\${package#*;}/android.jar" ;;
    build-tools\;*) mkdir -p "$repo/sdk/build-tools/\${package#*;}"; install -m 755 /dev/null "$repo/sdk/build-tools/\${package#*;}/aapt2" ;;
  esac
done
EOF
  chmod +x "$repo/gradlew" "$repo/bin/"* "$repo/sdk/cmdline-tools/latest/bin/sdkmanager"
  (cd "$repo" && git init -q && printf '.gradle\n*.log\nbin\nsdk\ngradle-home\ndebug.keystore\n' >.gitignore &&
    git add -A && git -c user.name=t -c user.email=t@t commit -qm init)
}

# Runs a script in the copy with a clean environment plus the given VAR=value pairs, then its arguments.
run() {
  local env_args=()
  while [[ $# -gt 0 && "$1" == *=* ]]; do env_args+=("$1"); shift; done
  set +e
  output=$(cd "$repo" && env -u CLAUDE_CODE_REMOTE -u GRADLE_ARGS -u ANDROID_SDK_ROOT -u JAVA_HOME INSTO_MAVEN_MIRROR=1 \
    ANDROID_HOME="$repo/sdk" GRADLE_USER_HOME="$repo/gradle-home" PATH="$repo/bin:$PATH" "${env_args[@]}" \
    bash "$@" 2>&1)
  status=$?
  set -e
}
bootstrap() { run "$@" scripts/bootstrap-dev.sh; }
bootstrap_with() { local args=("$@"); run scripts/bootstrap-dev.sh "${args[@]}"; }
reset_logs() { rm -f "$repo"/*.log; }

# 1. Cold: downloads the distribution once, prepares through test.sh with the mirror, ends offline, records it.
new_repo; bootstrap
expect_eq 'cold: exit' "$status" 0
expect_eq 'cold: distribution download' "$(called gradlew '--version')" 1
expect_eq 'cold: prepare' "$(sed -n 2p "$repo/gradlew.log")" \
  '-I scripts/gradle/central-mirror.init.gradle.kts :app:testDebugUnitTest -PinstoTests=jvm --tests insto.bootstrap.NothingMatches -PinstoLenientFilter'
expect_eq 'cold: offline proof' "$(sed -n 3p "$repo/gradlew.log")" \
  '-I scripts/gradle/central-mirror.init.gradle.kts --offline :app:testDebugUnitTest --tests *.VoiceLevelTest -PinstoLenientFilter --rerun'
expect_eq 'cold: no Robolectric unless asked' "$(called gradlew 'instoTests=robolectric')" 0
expect_eq 'cold: sdkmanager calls' "$(calls sdkmanager)" 0
expect_eq 'cold: key' "$(calls keytool)" 1
grep -qx 'repos=mirror' "$repo/gradle-home/insto-bootstrap" || fail 'cold: no record'

# 2. Twice: the second run downloads and runs nothing, and test.sh sees the environment as warm.
reset_logs; bootstrap
expect_eq 'second run: exit' "$status" 0
expect_eq 'second run: gradlew calls' "$(calls gradlew)" 0
expect_eq 'second run: sdkmanager calls' "$(calls sdkmanager)" 0
[[ "$output" == *'Already warm'* ]] || fail "second run: $output"
bootstrap_with --check
expect_eq 'check warm: exit' "$status" 0
run 'GRADLE_ARGS=--offline' scripts/test.sh jvm
expect_eq 'warm test.sh offline: exit' "$status" 0
[[ "$output" != *cold* ]] || fail "warm test.sh: $output"

# 3. A dependency bump makes it cold: --check says so without downloading; the bootstrap prepares again.
echo 'gson = "2.14.0"' >>"$repo/gradle/libs.versions.toml"; reset_logs
bootstrap_with --check
expect_eq 'dependency change: check exit' "$status" 1
[[ "$output" == *'dependencies or build scripts changed'* ]] || fail "dependency change: $output"
expect_eq 'dependency change: check runs nothing' "$(calls gradlew)" 0
bootstrap
expect_eq 'dependency change: prepared again' "$(called gradlew 'NothingMatches')" 1
expect_eq 'dependency change: distribution kept' "$(called gradlew '--version')" 0

# 4. Distribution missing (another GRADLE_USER_HOME, or a new Gradle version): only it is downloaded again.
rm -rf "$repo/gradle-home/wrapper"; reset_logs; bootstrap
expect_eq 'distribution missing: download' "$(called gradlew '--version')" 1

# 5. A partially installed SDK: sdkmanager installs only the missing package.
rm -r "$repo/sdk/build-tools/36.0.0"; reset_logs; bootstrap
expect_eq 'partial SDK: exit' "$status" 0
expect_eq 'partial SDK: sdkmanager' "$(cat "$repo/sdkmanager.log")" "--sdk_root=$repo/sdk build-tools;36.0.0"
# Without sdkmanager it stops before Gradle, naming what is missing.
rm -r "$repo/sdk/platforms/android-36.1" "$repo/sdk/cmdline-tools"; reset_logs; bootstrap
expect_eq 'no sdkmanager: exit' "$status" 1
[[ "$output" == *'lacks platforms;android-36.1'* ]] || fail "no sdkmanager: $output"
expect_eq 'no sdkmanager: gradlew calls' "$(calls gradlew)" 0

# 6. Wrong Java: stops before downloading anything.
new_repo; bootstrap FAKE_JAVA=17
expect_eq 'java 17: exit' "$status" 1
[[ "$output" == *'Java 17 found'* ]] || fail "java 17: $output"
expect_eq 'java 17: gradlew calls' "$(calls gradlew)" 0

# 7. --robolectric: one class per SDK level the tests use, the blocking class first; an earlier habitual
# preparation counts as cold for it, and its record survives a later habitual run.
new_repo; bootstrap; reset_logs; bootstrap_with --robolectric
expect_eq 'robolectric: exit' "$status" 0
expect_eq 'robolectric: fetch' "$(grep 'instoTests=robolectric' "$repo/gradlew.log")" \
  '-I scripts/gradle/central-mirror.init.gradle.kts :app:testDebugUnitTest -PinstoTests=robolectric --tests *.CriticalFlowTest --tests *.OtherTest'
grep -qx 'robolectric=28,35,36' "$repo/gradle-home/insto-bootstrap" || fail 'robolectric: not recorded'
reset_logs; bootstrap_with --robolectric
expect_eq 'robolectric twice: gradlew calls' "$(calls gradlew)" 0
reset_logs; bootstrap_with --force
grep -qx 'robolectric=28,35,36' "$repo/gradle-home/insto-bootstrap" || fail 'robolectric: record lost by --force'

# 8. GRADLE_ARGS=--offline meant for sessions (Codex sets variables for the setup too) does not reach the preparation.
new_repo; bootstrap 'GRADLE_ARGS=--offline --stacktrace'
expect_eq 'offline variable: prepare' "$(sed -n 2p "$repo/gradlew.log")" \
  '--stacktrace -I scripts/gradle/central-mirror.init.gradle.kts :app:testDebugUnitTest -PinstoTests=jvm --tests insto.bootstrap.NothingMatches -PinstoLenientFilter'

# 9. A failed Gradle run records nothing, so the next run tries again.
new_repo; bootstrap FAKE_GRADLE_EXIT=1
expect_eq 'gradle failure: exit' "$status" 1
[[ ! -e "$repo/gradle-home/insto-bootstrap" ]] || fail 'gradle failure: recorded'

if [[ $failures -gt 0 ]]; then echo "scripts/bootstrap-dev.sh: $failures failed checks." >&2; exit 1; fi
echo 'scripts/bootstrap-dev.sh: all checks passed.'
