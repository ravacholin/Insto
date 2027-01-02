"""Independent inventory for Insto's JUnit4 Kotlin sources, including Robolectric SDK variants."""
import os
import re
from pathlib import Path

SUITES = ("all", "jvm", "robolectric", "blocking", "advisory")
# Tests against real providers, each with the variable that asks for it.
LIVE = {
    "com.example.phone.GeminiCorpusTest.liveProviderEvaluationIsExplicitAndDoesNotExecuteCommands": "INSTO_GEMINI_LIVE",
    "com.example.phone.nowcast.RadarRealImagesTest.theRealSiteOnlyWhenItIsAskedFor": "INSTO_RADAR_LIVE",
}
CLASS = re.compile(r"^class (\w+Test)\b", re.M)
TEST = re.compile(r"^\s*@Test\b(?:\([^)]*\))?\s*(?:@Config\(([^)]*)\)\s*)?fun (`[^`]+`|\w+)\(", re.M)
SDK = re.compile(r"\bsdk\s*=\s*\[([\d, ]+)\]")


def cases(path):
    source = path.read_text(encoding="utf-8")
    count = len(re.findall(r"@Test\b", source))
    if not count:
        return
    package = re.search(r"^package ([\w.]+)", source, re.M)[1]
    classes = list(CLASS.finditer(source))
    android = bool(re.search(r"@RunWith\((?:RobolectricTestRunner|AndroidJUnit4)::class\)", source))
    if android and (len(classes) != 1 or classes[0][1] != path.stem):
        raise ValueError(f"{path}: put each Android test class in its own matching file")
    sdk = SDK.search(source[:classes[0].start()]) if classes else None
    for i, cls in enumerate(classes):
        end = classes[i + 1].start() if i + 1 < len(classes) else len(source)
        for test in TEST.finditer(source, cls.end(), end):
            count -= 1
            method = test[2].strip("`")
            name = f"{package}.{cls[1]}"
            levels = SDK.search(test[1] or "") or sdk
            # Robolectric leaves the final SDK unsuffixed.
            if levels:
                for level in levels[1].split(",")[:-1]:
                    yield name, android, f"{method}[{int(level)}]"
            yield name, android, method
    if count:
        raise ValueError(f"{path}: unrecognized @Test declaration, update the inventory")


def inventory(root=Path("app/src/test")):
    overrides = {}
    for line in (root / "test-tiers.txt").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        tier, path = line.split(" ")
        name = path.replace("/", ".")
        if tier not in ("blocking", "advisory") or name in overrides:
            raise ValueError(f"Invalid or duplicate test tier: {line}")
        overrides[name] = tier
    suites = {suite: set() for suite in SUITES}
    classes = set()
    for path in (root / "java").rglob("*.kt"):
        for name, android, method in cases(path):
            classes.add(name)
            case = f"{name}.{method}"
            if case in LIVE and os.getenv(LIVE[case]) != "1":
                continue
            if case in suites["all"]:
                raise ValueError(f"Duplicate test: {case}")
            tier = overrides.get(name, "advisory" if android else "blocking")
            for suite in ("all", "robolectric" if android else "jvm", tier):
                suites[suite].add(case)
    missing = overrides.keys() - classes
    if missing:
        raise ValueError(f"Unknown test classes: {sorted(missing)}")
    return suites


if __name__ == "__main__":
    for suite, tests in inventory().items():
        print(f"{suite}: {len(tests)}")
