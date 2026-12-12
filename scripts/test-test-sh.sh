#!/usr/bin/env bash
# Tests for scripts/test.sh, without network, Android SDK or Gradle: curl, keytool, gradlew, sleep, node and npm are
# doubles that log their calls in a temporary copy of the repository. Run: bash scripts/test-test-sh.sh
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
  cp "$src/scripts/test.sh" "$src/scripts/dev-env.sh" "$src/scripts/summarize-android-tests.py" "$repo/scripts/"
  cp "$src/scripts/android_test_inventory.py" "$repo/scripts/"
  mkdir -p "$repo/app/src/test/java"
  touch "$repo/app/src/test/"{test-tiers,advisory-baseline}.txt
  printf 'package c\nclass FooTest {\n  @Test fun t() {}\n}\n' >"$repo/app/src/test/java/FooTest.kt"
  echo 'print("core ok")' >"$repo/scripts/test-phone-core.py"
  echo 'distributionUrl=https\://services.gradle.org/distributions/gradle-9.3.1-bin.zip' \
    >"$repo/gradle/wrapper/gradle-wrapper.properties"
  # gradlew answers its Nth call with replies/N (first line: exit code; the rest: its output), else FAKE_GRADLE_EXIT
  # and FAKE_GRADLE_OUTPUT. FAKE_GRADLE_XML writes one passing test report, as a test that ran.
  cat >"$repo/gradlew" <<GRADLEW
#!/usr/bin/env bash
echo "\$*" >>"$repo/gradlew.log"
reply="$repo/replies/\$(wc -l <"$repo/gradlew.log" | tr -d ' ')"
if [[ -f "\$reply" ]]; then code=\$(head -n 1 "\$reply"); tail -n +2 "\$reply"
else code=\${FAKE_GRADLE_EXIT:-0}; [[ -n "\${FAKE_GRADLE_OUTPUT:-}" ]] && printf '%s\n' "\$FAKE_GRADLE_OUTPUT"; fi
if [[ -n "\${FAKE_GRADLE_XML:-}" || ( " \$* " == *" --rerun "* && "\${FAKE_EMPTY:-}" != 1 ) ]]; then
  echo '> Task :app:testDebugUnitTest'
  mkdir -p app/build/test-results/testDebugUnitTest
  echo '<testsuite name="c.FooTest" tests="1" failures="0" skipped="0" errors="0"><testcase classname="c.FooTest" name="t"/></testsuite>' >app/build/test-results/testDebugUnitTest/TEST-c.xml
fi
exit "\$code"
GRADLEW
  for tool in sleep node npm; do
    printf '#!/usr/bin/env bash\necho "$*" >>"%s/%s.log"\n' "$repo" "$tool" >"$repo/bin/$tool"
    chmod +x "$repo/bin/$tool"
  done
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/curl.log"\nprintf %%s "${FAKE_CURL_STATUS:-200}"\n' "$repo" >"$repo/bin/curl"
  printf '#!/usr/bin/env bash\necho "$*" >>"%s/keytool.log"\ntouch debug.keystore\n' "$repo" >"$repo/bin/keytool"
  chmod +x "$repo/gradlew" "$repo/bin/curl" "$repo/bin/keytool"
  (cd "$repo" && git init -q && printf '%s\n' .gradle '*.log' bin replies gradle-home sdk build debug.keystore >.gitignore &&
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
  output=$(cd "$repo" && env -u GITHUB_STEP_SUMMARY -u GITHUB_EVENT_NAME -u CLAUDE_CODE_REMOTE -u INSTO_MAVEN_MIRROR -u GRADLE_ARGS -u ANDROID_SDK_ROOT -u INSTO_CHANGED_BASE -u INSTO_RECOVERY_BUDGET \
    ANDROID_HOME="$repo/sdk" GRADLE_USER_HOME="$repo/gradle-home" PATH="$repo/bin:$PATH" "${env_args[@]}" \
    bash scripts/test.sh "$@" 2>&1)
  status=$?
  set -e
}
gradle_args() { tail -n 1 "$repo/gradlew.log" 2>/dev/null || true; }
reply() { mkdir -p "$repo/replies"; { echo "$2"; echo "$3"; } >"$repo/replies/$1"; }
expect_out() { [[ "$output" == *"$2"* ]] || fail "$1: no '$2' in: $output"; }
expect_no_out() { [[ "$output" != *"$2"* ]] || fail "$1: unexpected '$2' in: $output"; }
commit() { (cd "$repo" && git add -A && git -c user.name=t -c user.email=t@t commit -qm "${1:-change}"); }
add_file() { mkdir -p "$repo/$(dirname "$1")"; echo "${2:-x}" >"$repo/$1"; }
mirror_flag='-I scripts/gradle/central-mirror.init.gradle.kts'

# 1. Explicit mirror: no request to Central.
new_repo; run INSTO_MAVEN_MIRROR=1 jvm
expect_eq 'explicit mirror: exit' "$status" 0
expect_eq 'explicit mirror: curl calls' "$(calls curl)" 0
expect_eq 'explicit mirror: gradle args' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest --rerun -PinstoTests=jvm"

# 2. Cloud session: the mirror, with no check.
new_repo; run CLAUDE_CODE_REMOTE=true jvm
expect_eq 'cloud: curl calls' "$(calls curl)" 0
expect_eq 'cloud: gradle args' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest --rerun -PinstoTests=jvm"

# 3. An explicit decision wins over the cloud default.
new_repo; run CLAUDE_CODE_REMOTE=true INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'explicit central: curl calls' "$(calls curl)" 0
expect_eq 'explicit central: gradle args' "$(gradle_args)" ':app:testDebugUnitTest --rerun -PinstoTests=jvm'

# 4. Offline: no diagnostic request and nothing saved.
new_repo; warm central; run 'GRADLE_ARGS=--offline' jvm
expect_eq 'offline: curl calls' "$(calls curl)" 0
expect_eq 'offline: gradle args' "$(gradle_args)" '--offline :app:testDebugUnitTest --rerun -PinstoTests=jvm'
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
expect_eq 'checked once: reused' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest --rerun -PinstoTests=jvm"
new_repo; run FAKE_CURL_STATUS=200 jvm
expect_eq 'central answers: gradle args' "$(gradle_args)" ':app:testDebugUnitTest --rerun -PinstoTests=jvm'
expect_eq 'central answers: saved' "$(cat "$repo/.gradle/insto-maven-repos")" central
expect_eq 'central answers: key created once' "$(calls keytool)" 1

# 8. GRADLE_ARGS and the current commands keep their Gradle invocation; Gradle's exit code is the script's.
new_repo; warm central
run INSTO_MAVEN_MIRROR=0 'GRADLE_ARGS=--offline --stacktrace' InstinctDoorbellFlowTest '*Gemini*' com.example.FooTest
expect_eq 'patterns' "$(gradle_args)" \
  '--offline --stacktrace :app:testDebugUnitTest --rerun --tests *.InstinctDoorbellFlowTest --tests *Gemini* --tests com.example.FooTest'
for set in all advisory robolectric; do
  run INSTO_MAVEN_MIRROR=0 "$set"
  want=":app:testDebugUnitTest --rerun -PinstoTests=$set"
  [[ "$set" != advisory ]] || want+=" --continue"
  expect_eq "$set" "$(gradle_args)" "$want"
done
run INSTO_MAVEN_MIRROR=0 isolated
expect_eq 'isolated' "$(gradle_args)" \
  '-I scripts/gradle/isolate-test-classes.init.gradle.kts --no-configuration-cache :app:testDebugUnitTest --rerun -PinstoTests=all'
run INSTO_MAVEN_MIRROR=0 FAKE_GRADLE_EXIT=3 jvm
expect_eq 'gradle failure: exit' "$status" 3
run INSTO_MAVEN_MIRROR=0 'GRADLE_ARGS=--offline' FAKE_GRADLE_EXIT=1 Foo
expect_eq 'gradle failure with GRADLE_ARGS: exit' "$status" 1

new_repo
for suite in blocking advisory jvm robolectric all isolated FooTest; do
  run INSTO_MAVEN_MIRROR=0 FAKE_EMPTY=1 "$suite"
  expect_eq "$suite empty" "$status" 1
  expect_out "$suite empty" "No test results"
done
run INSTO_MAVEN_MIRROR=0 blocking
expect_eq 'blocking with a complete report' "$status" 0
run INSTO_MAVEN_MIRROR=0 advisory
expect_eq 'wrong suite' "$status" 1
expect_out 'wrong suite' 'Unexpected (1)'
touch -d '1 hour ago' "$repo/app/build/test-results/testDebugUnitTest/TEST-c.xml"
run INSTO_MAVEN_MIRROR=0 FAKE_EMPTY=1 blocking
expect_eq 'stale report' "$status" 1
expect_out 'stale report' 'stale report'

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

# 12. changed by kind. Resources and the Manifest compile the app and run lint; they are not harmless.
lint_args=':app:testDebugUnitTest --tests insto.changed.CompileOnly -PinstoLenientFilter --continue :app:lintDebug'
new_repo; add_file app/src/main/res/values/strings.xml '<resources/>'; run INSTO_MAVEN_MIRROR=0
expect_eq 'resources' "$(gradle_args)" "$lint_args"
expect_out 'resources: reported' 'compiled; no tests were selected'
new_repo; add_file app/src/main/AndroidManifest.xml '<manifest/>'; run INSTO_MAVEN_MIRROR=0
expect_eq 'manifest' "$(gradle_args)" "$lint_args"
new_repo; add_file app/src/main/res/values/strings.xml; add_file app/src/main/java/com/example/Foo.kt; run INSTO_MAVEN_MIRROR=0
expect_eq 'kotlin and resources' "$(gradle_args)" \
  ':app:testDebugUnitTest --tests *.Foo*Test -PinstoLenientFilter --continue :app:lintDebug'
new_repo; add_file gradle/libs.versions.toml; run INSTO_MAVEN_MIRROR=0
expect_eq 'dependencies' "$(gradle_args)" ':app:testDebugUnitTest -PinstoTests=jvm --continue :app:lintDebug'
new_repo; add_file docs/instinct-catalog.txt; run INSTO_MAVEN_MIRROR=0
expect_eq 'catalog copy' "$(gradle_args)" \
  ':app:testDebugUnitTest --tests *.InstinctCatalogJsonTest --tests *.InstinctMailboxTest --tests *.InstinctRoutinesTest -PinstoLenientFilter'
# A changed test helper runs the tests that use it.
new_repo; add_file app/src/test/java/com/example/BarTest.kt 'val http = FakeHttp()'; add_file app/src/test/java/com/example/BazTest.kt
commit; git -C "$repo" update-ref refs/remotes/origin/main HEAD
add_file app/src/test/java/com/example/FakeHttp.kt 'class FakeHttp'; run INSTO_MAVEN_MIRROR=0
expect_eq 'test helper' "$(gradle_args)" ':app:testDebugUnitTest --tests *.BarTest -PinstoLenientFilter'
# Scripts, the Apps Script and the relay: their own checks, no Gradle.
new_repo; add_file scripts/tool.sh 'echo hi'; add_file scripts/tool.py 'print(1)'; add_file docs/instinct-bitacora.gs
add_file relay/insto-webpush-relay/src/index.js; add_file .github/workflows/x.yml; run INSTO_MAVEN_MIRROR=0
expect_eq 'scripts: exit' "$status" 0
expect_eq 'scripts: gradlew calls' "$(calls gradlew)" 0
expect_eq 'scripts: node' "$(cat "$repo/node.log")" 'scripts/test-bitacora-gs.js'
expect_eq 'scripts: npm' "$(cat "$repo/npm.log")" 'test'
expect_out 'scripts: bash -n' 'Check: bash -n scripts/tool.sh'
expect_out 'scripts: python parse' 'scripts/tool.py'
expect_out 'scripts: workflow' 'only CI runs workflows'
new_repo; add_file scripts/broken.sh 'if then'; run INSTO_MAVEN_MIRROR=0
expect_eq 'broken script: exit' "$status" 1

# 13. Which tests ran: none matched, fresh reports, up to date, and an old report that is not this run's.
new_repo; add_file app/src/main/java/com/example/Foo.kt; run INSTO_MAVEN_MIRROR=0
expect_out 'no match' 'compiled, but no specific tests ran'
expect_no_out 'no match' 'All passed'
run INSTO_MAVEN_MIRROR=0 FAKE_GRADLE_XML=1
expect_out 'fresh report' 'All passed. 1 tests executed.'
run INSTO_MAVEN_MIRROR=0 FAKE_GRADLE_OUTPUT='> Task :app:testDebugUnitTest UP-TO-DATE'
expect_out 'up to date' 'up to date'
touch -d '1 hour ago' "$repo/app/build/test-results/testDebugUnitTest/TEST-c.xml"; run INSTO_MAVEN_MIRROR=0
expect_out 'old report' 'compiled, but no specific tests ran'

# 14. Which files changed: accumulated commits, renames, deletions, a branch that merged main, no origin/main.
new_repo; add_file app/src/main/java/com/example/Old.kt; commit; git -C "$repo" update-ref refs/remotes/origin/main HEAD
add_file app/src/main/java/com/example/One.kt; commit; add_file app/src/main/java/com/example/Two.kt; commit
git -C "$repo" mv app/src/main/java/com/example/Old.kt app/src/main/java/com/example/New.kt; commit
run INSTO_MAVEN_MIRROR=0
expect_eq 'commits and rename' "$(gradle_args)" \
  ':app:testDebugUnitTest --tests *.New*Test --tests *.Old*Test --tests *.One*Test --tests *.Two*Test -PinstoLenientFilter'
# main moves on and the branch merges it: main's own files are not the branch's change.
git -C "$repo" checkout -q -b side refs/remotes/origin/main; add_file app/src/main/java/com/example/Main.kt; commit
git -C "$repo" update-ref refs/remotes/origin/main HEAD; git -C "$repo" checkout -q -
git -C "$repo" -c user.name=t -c user.email=t@t merge -q --no-edit side
run INSTO_MAVEN_MIRROR=0
expect_no_out 'merged main' 'Main*Test'
# A stale origin/main is named.
for i in $(seq 31); do add_file "notes/n$i.md"; commit; done; git -C "$repo" update-ref refs/remotes/origin/main HEAD~31
run INSTO_MAVEN_MIRROR=0
expect_out 'stale main' 'commits ahead of origin/main'
# Without origin/main: HEAD~1 only, said so; INSTO_CHANGED_BASE covers the whole branch.
git -C "$repo" update-ref -d refs/remotes/origin/main
run INSTO_MAVEN_MIRROR=0
expect_out 'no origin/main' 'comparing with HEAD~1 only'
run INSTO_MAVEN_MIRROR=0 INSTO_CHANGED_BASE="$(git -C "$repo" rev-list --max-parents=0 HEAD)"
expect_out 'explicit base' '*.One*Test'
# A single-commit clone without main: the base is unknown, so the JVM tests run.
new_repo; git -C "$repo" update-ref -d refs/remotes/origin/main; run INSTO_MAVEN_MIRROR=0
expect_eq 'unknown base' "$(gradle_args)" ':app:testDebugUnitTest -PinstoTests=jvm'

# 15. Failures: infrastructure is retried once within the budget; code, memory and unknown never.
too_many="> Could not GET 'https://repo.maven.apache.org/maven2/x/y/1/y-1.pom'. Received status code 429 from server: Too Many Requests"
new_repo; reply 1 1 "$too_many"; reply 2 0 ok; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq '429 recovered: exit' "$status" 0
expect_eq '429 recovered: gradlew calls' "$(calls gradlew)" 2
expect_eq '429 recovered: waited' "$(cat "$repo/sleep.log")" 30
expect_out '429 recovered: host' 'repo.maven.apache.org'
new_repo; reply 1 1 "$too_many"$'\n''Retry-After: 7'; reply 2 0 ok; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq '429 Retry-After: waited' "$(cat "$repo/sleep.log")" 7
new_repo; reply 1 1 "$too_many"$'\n''Retry-After: 600'; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq '429 beyond budget: exit' "$status" 1
expect_eq '429 beyond budget: gradlew calls' "$(calls gradlew)" 1
expect_eq '429 beyond budget: no wait' "$(calls sleep)" 0
expect_out '429 beyond budget: pending' 'Pending: the JVM tests. Leave them to CI'
# The retry fails too: reported once, the retry's exit code; the next run within 10 minutes does not retry again.
new_repo; reply 1 1 "$too_many"; reply 2 5 "$too_many"; run INSTO_MAVEN_MIRROR=0 VoiceLevelTest
expect_eq '429 twice: exit' "$status" 5
expect_eq '429 twice: gradlew calls' "$(calls gradlew)" 2
expect_out '429 twice: blocked' 'blocked by infrastructure'
expect_out '429 twice: pending' 'Pending: the tests VoiceLevelTest'
reply 3 1 "$too_many"; run INSTO_MAVEN_MIRROR=0 VoiceLevelTest
expect_eq 'agent retry: gradlew calls' "$(calls gradlew)" 3
expect_out 'agent retry: said why' 'already retried for this cause'
# 403: no retry, no wait.
new_repo; reply 1 1 "> Could not GET 'https://repo.maven.apache.org/maven2/a.pom'. Received status code 403 from server: Forbidden"
run INSTO_MAVEN_MIRROR=0 jvm
expect_eq '403: exit' "$status" 1
expect_eq '403: gradlew calls' "$(calls gradlew)" 1
expect_eq '403: no wait' "$(calls sleep)" 0
expect_out '403: cause' 'forbidden (HTTP 403)'
# The mirror is down: one retry, then the way back to Central is named, not taken.
mirror_down="> Could not GET 'https://maven-central.storage-download.googleapis.com/maven2/a.pom'. Received status code 503 from server"
new_repo; reply 1 1 "$mirror_down"; reply 2 1 "$mirror_down"; run INSTO_MAVEN_MIRROR=1 jvm
expect_eq 'mirror down: gradlew calls' "$(calls gradlew)" 2
expect_out 'mirror down: hint' 'INSTO_MAVEN_MIRROR=0 uses Maven Central'
expect_eq 'mirror down: still the mirror' "$(gradle_args)" "$mirror_flag :app:testDebugUnitTest --rerun -PinstoTests=jvm"
# Code: a Kotlin error and a failing test (whose own output names a network exception) are not retried.
new_repo; reply 1 1 $'e: file:///app/src/main/java/Foo.kt:3:5 Unresolved reference \'bar\'.\n> Task :app:compileDebugKotlin FAILED\nExecution failed for task \':app:compileDebugKotlin\'.'
run INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'kotlin error: exit' "$status" 1
expect_eq 'kotlin error: gradlew calls' "$(calls gradlew)" 1
expect_out 'kotlin error: code' 'code: Kotlin does not compile'
new_repo; reply 1 1 $'FooTest > fails FAILED\n    java.net.UnknownHostException: api.example.com\nThere were failing tests. See the report.'
run INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'test failure: gradlew calls' "$(calls gradlew)" 1
expect_eq 'test failure: no wait' "$(calls sleep)" 0
expect_out 'test failure: code' 'code: tests failed'
new_repo; reply 1 1 $'Execution failed for task \':app:lintDebug\'.\nLint found 2 errors'; run INSTO_MAVEN_MIRROR=0 jvm
expect_out 'lint: code' 'code: Android lint found errors'
# Memory and unknown failures: reported, not retried, not called network.
new_repo; reply 1 1 'java.lang.OutOfMemoryError: Java heap space'; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'memory: gradlew calls' "$(calls gradlew)" 1
expect_out 'memory: kind' 'memory: out of memory'
new_repo; reply 1 7 'something odd'; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'unknown: exit' "$status" 7
expect_eq 'unknown: gradlew calls' "$(calls gradlew)" 1
expect_out 'unknown: not network' 'not assumed to be the network'
# A dependency that does not exist is not retried; the bootstrap's own Gradle runs are not retried here.
new_repo; reply 1 1 $'Could not resolve all files for configuration\n   > Could not find com.example:nope:9.9.'; run INSTO_MAVEN_MIRROR=0 jvm
expect_eq 'missing dependency: gradlew calls' "$(calls gradlew)" 1
new_repo; reply 1 1 "$too_many"; run INSTO_MAVEN_MIRROR=0 gradle :app:tasks
expect_eq 'gradle mode: gradlew calls' "$(calls gradlew)" 1
expect_out 'gradle mode: reported' 'blocked by infrastructure'

if [[ $failures -gt 0 ]]; then echo "scripts/test.sh: $failures failed checks." >&2; exit 1; fi
echo 'scripts/test.sh: all checks passed.'
