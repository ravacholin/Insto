# Shared by scripts/test.sh and scripts/bootstrap-dev.sh (sourced from the repository root, never run): where the
# Android SDK and Gradle live, which repositories resolve Maven Central, and whether the environment is warm, so that
# preparing an environment and using it decide all of this the same way.

insto_sdk_platform=android-36.1  # compileSdk 36.1 in app/build.gradle.kts
insto_sdk_build_tools=36.0.0     # AGP 9.1's default build tools; the workflow installs the same two packages

insto_gradle_home() { echo "${GRADLE_USER_HOME:-$HOME/.gradle}"; }
# The preparation record: next to the caches it describes, so it survives a fresh clone of the repository.
insto_stamp_file() { echo "$(insto_gradle_home)/insto-bootstrap"; }

# The wrapper's distribution, e.g. gradle-9.3.1-bin, and whether it is unpacked (the wrapper writes <name>.zip.ok last).
insto_dist_name() { sed -n 's#^distributionUrl=.*/\(gradle-[^/]*\)\.zip$#\1#p' gradle/wrapper/gradle-wrapper.properties; }
insto_dist_ready() {
  local name
  name=$(insto_dist_name)
  compgen -G "$(insto_gradle_home)/wrapper/dists/$name/*/$name.zip.ok" >/dev/null
}

# The SDK Gradle uses: local.properties first, then ANDROID_HOME, ANDROID_SDK_ROOT, and the cloud image's SDK.
insto_sdk_dir() {
  local dir=
  [[ -f local.properties ]] && dir=$(sed -n 's/^sdk\.dir=//p' local.properties | tail -n 1)
  echo "${dir:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/root/android-sdk}}}"
}
insto_use_default_sdk() {
  if [[ ! -f local.properties && -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && -d /root/android-sdk/platforms ]]; then
    export ANDROID_HOME=/root/android-sdk
  fi
}
# The sdkmanager packages the build needs and the SDK lacks, one per line.
insto_sdk_missing() {
  local sdk
  sdk=$(insto_sdk_dir)
  [[ -f "$sdk/platforms/$insto_sdk_platform/android.jar" ]] || echo "platforms;$insto_sdk_platform"
  [[ -x "$sdk/build-tools/$insto_sdk_build_tools/aapt2" ]] || echo "build-tools;$insto_sdk_build_tools"
}

# The same ephemeral debug signing key the workflow creates (gitignored).
insto_ensure_debug_keystore() {
  [[ -f debug.keystore ]] && return
  keytool -genkeypair -noprompt -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey \
    -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
}

# Maven Central answers 403/429 to cloud sessions and some proxies, and a 429 fails the build instead of falling
# through to another repository. Mirror mode resolves Central through Google's mirror of it (and Robolectric's
# Android jars too). The choice must stay the same between runs: Gradle keeps metadata per repository, so switching
# repositories resolves everything again. A 200 for one POM does not prove the whole resolution works either, which
# is why cloud sessions never check.
insto_policy_file=.gradle/insto-maven-repos
insto_repo_policy() {
  case "${INSTO_MAVEN_MIRROR:-}" in
    1) echo mirror; return ;;
    0) echo central; return ;;
  esac
  if [[ -n "${CLAUDE_CODE_REMOTE:-}" ]]; then echo mirror; return; fi
  if [[ -f "$insto_policy_file" ]]; then
    local saved
    saved=$(<"$insto_policy_file")
    if [[ "$saved" == mirror || "$saved" == central ]]; then echo "$saved"; return; fi
  fi
  # Offline: no request at all, and nothing saved (the next online run decides).
  if [[ " ${GRADLE_ARGS:-} " == *" --offline "* ]]; then echo central; return; fi
  local status policy=central
  status=$(curl -s -o /dev/null -m 10 -w '%{http_code}' https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom || true)
  [[ "$status" == 200 ]] || policy=mirror
  mkdir -p "$(dirname "$insto_policy_file")"
  echo "$policy" > "$insto_policy_file"
  echo "Maven Central answered ${status:-nothing}: using $policy (saved in $insto_policy_file)." >&2
  echo "$policy"
}

# What decides which artifacts the build needs: the version catalog, the wrapper and every build script.
insto_build_hash() {
  git ls-files --cached --others --exclude-standard -- '*.gradle.kts' gradle/libs.versions.toml \
    gradle/wrapper/gradle-wrapper.properties | LC_ALL=C sort -u | xargs -r sha256sum | sha256sum | cut -c1-16
}

# Empty when the environment is warm for the given repository policy; otherwise why it is cold.
insto_cold_reason() {
  local policy=$1 stamp missing
  stamp=$(insto_stamp_file)
  insto_dist_ready || { echo "the Gradle distribution $(insto_dist_name) is not downloaded"; return; }
  missing=$(insto_sdk_missing | paste -sd ' ' -)
  [[ -z "$missing" ]] || { echo "the Android SDK in $(insto_sdk_dir) lacks $missing"; return; }
  [[ -f "$stamp" ]] || { echo "scripts/bootstrap-dev.sh never ran with this GRADLE_USER_HOME"; return; }
  grep -qx "build=$(insto_build_hash)" "$stamp" || { echo "dependencies or build scripts changed since the last preparation"; return; }
  grep -qx "repos=$policy" "$stamp" || { echo "the last preparation resolved through other repositories than $policy"; return; }
}
