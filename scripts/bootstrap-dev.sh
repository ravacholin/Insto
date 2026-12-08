#!/usr/bin/env bash
# Prepares a development or cloud environment once, so later runs of scripts/test.sh download nothing.
#
#   scripts/bootstrap-dev.sh                Java 21, the Gradle distribution, the Android SDK packages, the debug key,
#                                           and every plugin and dependency that compiling and the JVM tests resolve
#   scripts/bootstrap-dev.sh --robolectric  the same, plus the Robolectric Android images the tests use
#   scripts/bootstrap-dev.sh --check        only says whether the environment is warm (exit 0) or cold (exit 1)
#   scripts/bootstrap-dev.sh --force        prepares again even if nothing changed
#
# Idempotent: when the environment is warm (same build scripts, catalog and wrapper as last time, see
# scripts/dev-env.sh) it touches nothing and downloads nothing. It ends with an offline run that proves the
# preparation. Repositories follow scripts/test.sh exactly (INSTO_MAVEN_MIRROR, cloud sessions), because Gradle runs
# through it. The record lives in $GRADLE_USER_HOME/insto-bootstrap. Not meant for session-start hooks.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/dev-env.sh

robolectric= force= check=
for arg in "$@"; do
  case "$arg" in
    --robolectric) robolectric=1 ;;
    --force) force=1 ;;
    --check) check=1 ;;
    -h|--help) awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"; exit 0 ;;
    *) echo "Unknown option $arg (see --help)." >&2; exit 2 ;;
  esac
done

started=$SECONDS
step() { printf '[bootstrap %3ss] %s\n' "$((SECONDS - started))" "$*" >&2; }
die() { echo "bootstrap: $*" >&2; exit 1; }
# A pure JVM test run offline at the end: it needs the whole compile and test classpath, and no Robolectric image.
probe_test=${INSTO_BOOTSTRAP_PROBE:-'*.VoiceLevelTest'}

# Preparing needs the network: a GRADLE_ARGS=--offline meant for the sessions (an environment variable that the setup
# also sees) does not apply here. Step 7 runs offline on purpose.
GRADLE_ARGS=$(sed 's/\(^\| \)--offline\( \|$\)/ /g' <<<"${GRADLE_ARGS:-}")
export GRADLE_ARGS
insto_use_default_sdk
policy=$(insto_repo_policy)
stamp=$(insto_stamp_file)

# Robolectric: each SDK level the tests ask for (@Config(sdk = [...]); none means targetSdk) is one Android image,
# fetched at test time into the local Maven repository. One test class per level fetches it.
robolectric_levels() {
  { grep -rhoE 'sdk ?= ?\[[0-9, ]+\]' app/src/test | grep -oE '[0-9]+'; sed -n 's/^ *targetSdk = //p' app/build.gradle.kts; } |
    sort -un
}
# The blocking classes (criticalAndroidTestClasses) first: they must pass anyway.
robolectric_class_for() {
  local file
  file=$({ sed -n '/criticalAndroidTestClasses = setOf(/,/)/s#.*"\(.*\)".*#app/src/test/java/\1.kt#p' app/build.gradle.kts
    grep -rl RobolectricTestRunner app/src/test | LC_ALL=C sort; } |
    xargs grep -lE "sdk ?= ?\[([0-9, ]*[^0-9])?$1([^0-9][0-9, ]*)?\]" 2>/dev/null | head -n 1)
  [[ -n "$file" ]] && echo "*.$(basename "$file" .kt)"
}
robolectric_line() { echo "robolectric=$(robolectric_levels | paste -sd , -)"; }

# Warm already: nothing to download.
cold=$(insto_cold_reason "$policy")
if [[ -z "$cold" && -n "$robolectric" ]] && ! grep -qx "$(robolectric_line)" "$stamp"; then
  cold="the Robolectric images were not prepared"
fi
if [[ -n "$check" ]]; then
  if [[ -n "$cold" ]]; then echo "Cold: $cold." >&2; exit 1; fi
  echo "Warm: prepared for these build scripts with the $policy repositories ($stamp)." >&2
  exit 0
fi
if [[ -z "$cold" && -z "$force" ]]; then
  step "Already warm (repositories: $policy): nothing to do. --force prepares again."
  exit 0
fi
[[ -n "$cold" ]] && step "Cold: $cold."

# 1. Java 21, which the build and AGP need. Installing a JDK is the platform's job (image, package manager).
java_bin=java
[[ -n "${JAVA_HOME:-}" ]] && java_bin="$JAVA_HOME/bin/java"
command -v "$java_bin" >/dev/null || die "no Java found. Install a JDK 21 and put it on PATH or in JAVA_HOME."
java_version=$("$java_bin" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)
[[ "$java_version" == 21 ]] || die "Java ${java_version:-?} found; Insto builds with Java 21 (PATH or JAVA_HOME)."
step "Java $java_version."

# 2. The Gradle distribution, through the wrapper itself (it checks distributionSha256Sum), only when it is missing.
if insto_dist_ready; then
  step "Gradle distribution $(insto_dist_name) already in $(insto_gradle_home)/wrapper/dists."
else
  step "Downloading $(insto_dist_name) (services.gradle.org, redirected to github.com)."
  ./gradlew --version >/dev/null
fi

# 3. The Android SDK packages, with the SDK's own sdkmanager.
mapfile -t missing < <(insto_sdk_missing)
if [[ ${#missing[@]} -gt 0 ]]; then
  sdk=$(insto_sdk_dir)
  sdkmanager=$(command -v sdkmanager || true)
  for candidate in "$sdk"/cmdline-tools/latest/bin/sdkmanager "$sdk"/cmdline-tools/*/bin/sdkmanager; do
    [[ -z "$sdkmanager" && -x "$candidate" ]] && sdkmanager=$candidate
  done
  [[ -n "$sdkmanager" ]] || die "the Android SDK in $sdk lacks ${missing[*]} and has no sdkmanager. Install the \
Android command-line tools there (or point local.properties / ANDROID_HOME at an SDK), then run this again."
  step "Installing ${missing[*]} into $sdk."
  "$sdkmanager" --sdk_root="$sdk" "${missing[@]}" >/dev/null ||
    die "sdkmanager failed; accept the licenses with $sdkmanager --licenses if it asks for them."
  mapfile -t missing < <(insto_sdk_missing)
  [[ ${#missing[@]} -eq 0 ]] || die "still missing after sdkmanager: ${missing[*]}."
else
  step "Android SDK $(insto_sdk_dir) has $insto_sdk_platform and build-tools $insto_sdk_build_tools."
fi

# 4. The debug key.
insto_ensure_debug_keystore

# 5. Plugins and dependencies: the test task with a filter that matches nothing compiles main and test sources and
# resolves the whole test runtime classpath, without running a test or touching Robolectric's images.
step "Resolving plugins and dependencies and compiling (repositories: $policy)."
scripts/test.sh gradle :app:testDebugUnitTest -PinstoTests=jvm --tests 'insto.bootstrap.NothingMatches' -PinstoLenientFilter

# 6. Robolectric images, only on request: one class per SDK level the tests use.
robolectric_args=()
if [[ -n "$robolectric" ]]; then
  mapfile -t classes < <(for level in $(robolectric_levels); do
    robolectric_class_for "$level" || step "No test class pins SDK $level: the first test that uses it fetches it."
  done | awk '!seen[$0]++')
  for class in "${classes[@]}"; do robolectric_args+=(--tests "$class"); done
  step "Fetching the Robolectric images for SDK $(robolectric_levels | paste -sd ' ' -): ${robolectric_args[*]}."
  scripts/test.sh gradle :app:testDebugUnitTest -PinstoTests=robolectric "${robolectric_args[@]}"
fi

# 7. Proof: the same work offline. Gradle fails here if anything is missing from the caches.
step "Verifying offline: $probe_test${robolectric:+ and the Robolectric classes}."
scripts/test.sh gradle --offline :app:testDebugUnitTest --tests "$probe_test" "${robolectric_args[@]}" \
  -PinstoLenientFilter --rerun

# The Robolectric line of an earlier --robolectric run stays only while the build and repositories are the same.
mkdir -p "$(dirname "$stamp")"
build=$(insto_build_hash)
{
  echo "build=$build"
  echo "repos=$policy"
  if [[ -n "$robolectric" ]]; then robolectric_line
  elif grep -qx "build=$build" "$stamp" 2>/dev/null && grep -qx "repos=$policy" "$stamp"; then
    grep '^robolectric=' "$stamp" || true
  fi
} >"$stamp.tmp"
mv "$stamp.tmp" "$stamp"
step "Warm: recorded in $stamp."
