#!/usr/bin/env python3
"""Run Android-independent command, context and voice tests with pinned Kotlin/JUnit versions.

Downloads Maven artifacts to the OS cache, never edits the Android build or signing.
Pass JUnit class names to select tests; by default discovers Android-free tests.
"""
import concurrent.futures
import os
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path(os.environ.get("INSTO_TEST_CACHE", Path.home() / ".cache/insto-kotlin"))
ARTIFACTS = {
    "compiler": "org/jetbrains/kotlin/kotlin-compiler-embeddable/2.2.10/kotlin-compiler-embeddable-2.2.10.jar",
    "stdlib": "org/jetbrains/kotlin/kotlin-stdlib/2.2.10/kotlin-stdlib-2.2.10.jar",
    "reflect": "org/jetbrains/kotlin/kotlin-reflect/1.6.10/kotlin-reflect-1.6.10.jar",
    "script": "org/jetbrains/kotlin/kotlin-script-runtime/2.2.10/kotlin-script-runtime-2.2.10.jar",
    "coroutines": "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/kotlinx-coroutines-core-jvm-1.11.0.jar",
    "coroutines-test": "org/jetbrains/kotlinx/kotlinx-coroutines-test-jvm/1.11.0/kotlinx-coroutines-test-jvm-1.11.0.jar",
    "annotations": "org/jetbrains/annotations/13.0/annotations-13.0.jar",
    "okhttp": "com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar",
    "okio": "com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar",
    "json": "org/json/json/20260814/json-20260814.jar",
    "gson": "com/google/code/gson/gson/2.13.2/gson-2.13.2.jar",
    "junit": "junit/junit/4.13.2/junit-4.13.2.jar",
    "hamcrest": "org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar",
}


MIRRORS = ("https://repo.maven.apache.org/maven2/", "https://maven-central.storage-download.googleapis.com/maven2/")
# Bounded: one try per mirror plus one retry of a transient failure, each request with a timeout, and at most
# RECOVERY_BUDGET seconds of waiting in all. A secondary tool: it does not try harder than Gradle.
TIMEOUT = 60
ATTEMPTS = 3
RECOVERY_BUDGET = 120
TRANSIENT = (404, 429, 500, 502, 503, 504)  # a 404 from one mirror is a CDN edge that has not synced yet


def from_gradle_cache(artifact):
    """The same jar already downloaded by Gradle, if any: avoids the network entirely."""
    parts = artifact.split("/")
    group, module, version, file_name = ".".join(parts[:-3]), parts[-3], parts[-2], parts[-1]
    root = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
    return next((path for path in (root / group / module / version).glob("*/" + file_name)), None)


def cache_path(artifact):
    """Named after the coordinates and version (the Maven path), so a jar of another version is never reused."""
    return CACHE / artifact


def write_atomically(path, write):
    """Writes through a temporary file in the same directory and renames it: no partial jar, and concurrent runs
    each publish a whole file."""
    path.parent.mkdir(parents=True, exist_ok=True)
    handle, temporary = tempfile.mkstemp(dir=path.parent, prefix=path.name + ".", suffix=".part")
    try:
        with os.fdopen(handle, "wb") as out:
            write(out)
        os.replace(temporary, path)
    except BaseException:
        Path(temporary).unlink(missing_ok=True)
        raise


def retry_after(error):
    value = error.headers.get("Retry-After") if error.headers else None
    return int(value) if value and value.strip().isdigit() else None


def fetch(artifact, urlopen=urllib.request.urlopen, sleep=time.sleep):
    """The jar's bytes. 403 moves to the other mirror at once; 429 waits Retry-After (or 5 s) if it fits the budget."""
    waited, failures = 0, []
    for attempt in range(ATTEMPTS):
        url = MIRRORS[attempt % len(MIRRORS)] + artifact
        wait = 0
        try:
            with urlopen(url, timeout=TIMEOUT) as response:
                return response.read()
        except urllib.error.HTTPError as error:
            failures.append(f"{url}: HTTP {error.code}")
            if error.code == 403:
                continue  # forbidden: waiting does not help; the other mirror may answer
            if error.code not in TRANSIENT:
                break
            if error.code == 429:
                wait = retry_after(error) or 5
        except (urllib.error.URLError, TimeoutError, OSError) as error:
            failures.append(f"{url}: {getattr(error, 'reason', error)}")
            wait = 2
        if attempt + 1 < ATTEMPTS and wait:
            if waited + wait > RECOVERY_BUDGET:
                failures.append(f"a wait of {wait} s exceeds the recovery budget of {RECOVERY_BUDGET} s")
                break
            sleep(wait)
            waited += wait
    raise RuntimeError(f"could not download {artifact} ({'; '.join(failures)}). "
                       "This is the network, not the code: leave the check to Gradle or CI.")


def download(item):
    _, artifact = item
    path = cache_path(artifact)
    if path.exists():
        return str(path)
    cached = from_gradle_cache(artifact)
    if cached is not None:
        write_atomically(path, lambda out: out.write(cached.read_bytes()))
        return str(path)
    data = fetch(artifact)
    write_atomically(path, lambda out: out.write(data))
    return str(path)


def main():
    CACHE.mkdir(parents=True, exist_ok=True)
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
            jars = list(pool.map(download, ARTIFACTS.items()))
    except RuntimeError as error:
        sys.exit(f"test-phone-core: {error}")
    classpath = os.pathsep.join(jars)
    source = ROOT / "app/src/main/java/com/example/phone"
    # Explicit boundary: pure command/registry policies and file-based routines,
    # without Android executors, preferences/storage or permission adapters.
    names = ["PhoneCommand", "AppShortcut", "PhoneActionResult", "PhoneCommandCodec", "PhoneCommandParser",
             "EverydayCommandParser", "ExtendedCommandParser", "CalendarRequestParser", "CalendarSelection", "CalendarSelectionParser",
             "ClockTime", "CommandDuration", "HybridPhoneRouter", "GeminiDecisionsClient", "GroqIntentVerifier", "StructuredCommandClient",
             "ConversationSession", "WorkflowRunner", "TemporaryModePolicy", "MediaSessionPolicy",
             "GeminiSetupPolicy", "StopwatchUiPolicy", "NativeIntentSpec", "ContactSelection", "ProviderHttp", "ProviderCircuit", "GeminiTransport", "CapabilityCatalog", "InstinctCapabilities", "InstinctPlan", "InstinctStructuredPlan",
             "DecisionsPolicy", "DecisionsCircuitBreaker", "Interpretation", "CommandDraft", "RequestSafetyPolicy", "GeminiCoordinator", "ExternalRouting", "DestinationCues", "DestinationPreferences", "GeminiDiagnostics", "InterpretationTimings", "LocalCounters", "OpenQuestionFilter",
             "LocalIntentRegistry", "LocalIntentPhrases", "ExtendedLocalIntents", "NativeActionParameters",
             "DocumentNamePolicy", "ConfiguredRoutineStore", "PhrasePatterns", "OperationalContext",
             "PhraseCanonicalizer", "LearnedPhraseIndex", "WeatherIntentParser", "AssistantRouting", "SemanticCommandGuard", "InstinctProposals",
             "InstinctReplies", "InstinctRoutines", "InstinctProtocolCatalog",
             "InstinctSchedule", "InstinctUndo", "InstinctLog", "InstinctAutonomy", "InstinctState", "InstinctMailbox",
             "InstinctDoorbell", "InstinctTriggers", "InstinctContextRule", "InstinctPushInbox", "InstinctExecution", "InstinctQuestion", "ActionOutcome", "ActionResultCard",
             "DurableFiles", "InfoAnswer", "CapabilityHealth", "CapabilityHealthProtocol", "CapabilityHealthCommands", "HealthObservations", "HealthCatalogUpdates",
             "HealthMetrics", "HealthEpisodes", "HealthAssessment", "HealthCalls", "HealthJourneys", "HealthReport"]
    sources = [str(source / (name + ".kt")) for name in names if (source / (name + ".kt")).exists()]
    # SMN weather clients: pure JVM (OkHttp, org.json, coroutines), no Android types.
    sources += [str(path) for path in sorted((source / "weather").glob("*.kt"))
                if "import android." not in path.read_text()]
    sources += [str(ROOT / "app/src/main/java/com/example/audio/VoiceSessionPolicy.kt")]
    sources += [str(ROOT / "app/src/main/java/com/example/context/SharedTextContext.kt")]
    sources += [str(ROOT / "app/src/main/java/com/example" / path) for path in (
        "assist/AutoSendGuard.kt", "assist/ShareConfirmationPolicy.kt", "assist/ShareSendAttempt.kt",
        "assist/WhatsAppSelectors.kt", "assist/AutoSendMetrics.kt", "assist/AutoSendHealth.kt",
        "data/AssistantModels.kt", "backup/BackupCrypto.kt", "backup/BackupFormat.kt",
        "backup/ConfigurationBackupManager.kt", "backup/BackupSections.kt", "backup/InstinctBackupSection.kt", "backup/BackupInventory.kt",
        "whatsapp/PhoneNumberUtils.kt", "speech/AudioTranscriber.kt",
        "speech/GroqTranscriber.kt", "speech/TranscriptionConfidence.kt", "speech/VocabularyHints.kt",
        "speech/LocalTranscriber.kt", "speech/FallbackAudioTranscriber.kt", "speech/TranscriptionCircuitBreaker.kt",
        "session/SessionLifecycle.kt", "session/ActionExecutionLedger.kt",
        # «Callar alarma con la voz» (1.25.0): detection, «Detener» choice and keyword matching, without Android.
        "alarmvoice/AlarmVoiceLogic.kt",
        # The panel's phase (display only).
        "ui/AssistPhase.kt")]
    tests = [ROOT / "app/src/test/java/com/example/audio" / name for name in (
        "VoiceSessionPolicyTest.kt", "VoiceCaptureTraceTest.kt")]
    tests += [ROOT / "app/src/test/java/com/example/context/SharedTextContextTest.kt"]
    # Session identity and state machine; the ledger test also uses Android-backed auto-send types (Gradle only).
    tests += [ROOT / "app/src/test/java/com/example/session/SessionLifecycleTest.kt"]
    tests += [ROOT / "app/src/test/java/com/example/alarmvoice/AlarmVoiceLogicTest.kt"]
    tests += [ROOT / "app/src/test/java/com/example/ui/AssistPhaseTest.kt"]
    tests += [ROOT / "app/src/test/java/com/example" / name for name in (
        "AutoSendGuardTest.kt", "ShareConfirmationPolicyTest.kt",
        "speech/GroqTranscriberTest.kt", "speech/VocabularyHintsTest.kt")]
    tests += [ROOT / "app/src/test/java/com/example/assist" / name for name in (
        "WhatsAppSelectorFixtures.kt", "WhatsAppSelectorsTest.kt", "AutoSendMetricsTest.kt")]
    # Shared HTTP test double: replaces the network, keeps the transport policies.
    tests += [ROOT / "app/src/test/java/com/example/phone/FakeHttp.kt"]
    # BackupInventoryTest reads AssistantPreferencesRepository (DataStore): it runs with Gradle.
    tests += [path for path in sorted((ROOT / "app/src/test/java/com/example/backup").glob("*Test.kt"))
              if "AssistantPreferencesRepository" not in path.read_text()]
    tests += [path for path in sorted((ROOT / "app/src/test/java/com/example/phone/weather").glob("*.kt"))
              if "import android." not in path.read_text()]
    for path in sorted((ROOT / "app/src/test/java/com/example/phone").glob("*Test.kt")):
        text = path.read_text()
        # Tests that use Android-backed stores (DataStore) run with Gradle.
        if any(token in text for token in ("import android.", "import androidx.", "org.robolectric", "com.example.testsupport",
                                           "import com.example.data.", "AndroidHealthChecks")):
            continue
        tests.append(path)
    with tempfile.TemporaryDirectory(prefix="insto-core-") as directory:
        classes = str(Path(directory) / "classes")
        # DurableFiles logs with android.util.Log (inside runCatching); a no-op stub keeps it compilable on the JVM.
        stub = Path(directory) / "AndroidLogStub.kt"
        stub.write_text("package android.util\n\nobject Log {\n"
                        "  @JvmStatic fun w(tag: String?, msg: String?, tr: Throwable?): Int = 0\n}\n")
        command = ["java", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                   "-no-stdlib", "-no-reflect", "-jvm-target", "11", "-classpath", classpath,
                   "-d", classes, str(stub)] + sources + [str(path) for path in tests]
        subprocess.run(command, check=True, cwd=ROOT)
        selected = sys.argv[1:] or [".".join(path.relative_to(ROOT / "app/src/test/java").with_suffix("").parts)
                                    for path in tests if path.stem.endswith("Test")]
        resources = str(ROOT / "app/src/test/resources")
        subprocess.run(["java", "-cp", classes + os.pathsep + resources + os.pathsep + classpath,
                        "org.junit.runner.JUnitCore"] + selected, check=True, cwd=ROOT)
    # The Apps Script of the log (docs/instinct-bitacora.gs) with fakes of Google's services, when Node is installed.
    if not sys.argv[1:] and shutil.which("node"):
        subprocess.run(["node", str(ROOT / "scripts/test-bitacora-gs.js")], check=True, cwd=ROOT)


if __name__ == "__main__":
    main()
