#!/usr/bin/env python3
"""Tests for the downloads of scripts/test-phone-core.py, with a fake urlopen: no network.
Run: python3 -I scripts/test-phone-core-download.py"""
import importlib.util
import sys
import io
import tempfile
import threading
import unittest
import urllib.error
from email.message import Message
from pathlib import Path

sys.dont_write_bytecode = True  # no __pycache__ in scripts/
spec = importlib.util.spec_from_file_location("phone_core", Path(__file__).resolve().parent / "test-phone-core.py")
core = importlib.util.module_from_spec(spec)
spec.loader.exec_module(core)
ARTIFACT = "org/jetbrains/kotlin/kotlin-compiler-embeddable/2.2.10/kotlin-compiler-embeddable-2.2.10.jar"


def http_error(url, code, retry_after=None):
    headers = Message()
    if retry_after is not None:
        headers["Retry-After"] = str(retry_after)
    return urllib.error.HTTPError(url, code, "fake", headers, io.BytesIO())


class FakeNet:
    """Answers each request with the next of the given outcomes: bytes, an HTTP code, or an exception."""

    def __init__(self, *outcomes):
        self.outcomes, self.calls, self.slept = list(outcomes), [], []

    def urlopen(self, url, timeout=None):
        self.calls.append((url, timeout))
        outcome = self.outcomes.pop(0)
        if isinstance(outcome, bytes):
            return io.BytesIO(outcome)
        if isinstance(outcome, tuple):
            raise http_error(url, *outcome)
        if isinstance(outcome, int):
            raise http_error(url, outcome)
        raise outcome

    def fetch(self):
        return core.fetch(ARTIFACT, urlopen=self.urlopen, sleep=self.slept.append)


class DownloadTest(unittest.TestCase):
    def test_every_request_has_a_timeout(self):
        net = FakeNet(b"jar")
        self.assertEqual(net.fetch(), b"jar")
        self.assertEqual(net.calls[0][1], core.TIMEOUT)

    def test_403_moves_to_the_mirror_without_waiting(self):
        net = FakeNet(403, b"jar")
        self.assertEqual(net.fetch(), b"jar")
        self.assertTrue(net.calls[1][0].startswith(core.MIRRORS[1]))
        self.assertEqual(net.slept, [])

    def test_403_everywhere_fails_with_the_cause(self):
        net = FakeNet(403, 403, 403)
        with self.assertRaisesRegex(RuntimeError, "HTTP 403.*not the code"):
            net.fetch()
        self.assertEqual(len(net.calls), core.ATTEMPTS)

    def test_429_waits_retry_after_within_the_budget(self):
        net = FakeNet((429, 7), b"jar")
        self.assertEqual(net.fetch(), b"jar")
        self.assertEqual(net.slept, [7])

    def test_429_beyond_the_budget_stops_without_waiting(self):
        net = FakeNet((429, core.RECOVERY_BUDGET + 1))
        with self.assertRaisesRegex(RuntimeError, "recovery budget"):
            net.fetch()
        self.assertEqual(net.slept, [])
        self.assertEqual(len(net.calls), 1)

    def test_retries_are_bounded(self):
        net = FakeNet(503, 503, 503, b"never")
        with self.assertRaises(RuntimeError):
            net.fetch()
        self.assertEqual(len(net.calls), core.ATTEMPTS)
        self.assertLessEqual(sum(net.slept), core.RECOVERY_BUDGET)

    def test_a_missing_artifact_is_not_retried(self):
        net = FakeNet(401)
        with self.assertRaises(RuntimeError):
            net.fetch()
        self.assertEqual(len(net.calls), 1)

    def test_network_errors_are_retried_on_the_mirror(self):
        net = FakeNet(urllib.error.URLError("unreachable"), b"jar")
        self.assertEqual(net.fetch(), b"jar")
        self.assertEqual(net.slept, [2])


class CacheTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.saved = core.CACHE
        core.CACHE = Path(self.directory.name)

    def tearDown(self):
        core.CACHE = self.saved
        self.directory.cleanup()

    def test_an_older_compiler_in_the_cache_is_not_reused(self):
        # The cache before: one file per name, whatever its version.
        (core.CACHE / "compiler.jar").write_bytes(b"kotlin 2.1.0")
        old = core.cache_path(ARTIFACT.replace("2.2.10", "2.1.0"))
        old.parent.mkdir(parents=True)
        old.write_bytes(b"kotlin 2.1.0")
        self.assertNotEqual(core.cache_path(ARTIFACT), old)
        self.assertIn("2.2.10", str(core.cache_path(ARTIFACT)))
        self.assertFalse(core.cache_path(ARTIFACT).exists())

    def test_a_failed_write_leaves_no_file(self):
        path = core.cache_path(ARTIFACT)

        def broken(out):
            out.write(b"half")
            raise OSError("disk full")

        with self.assertRaises(OSError):
            core.write_atomically(path, broken)
        self.assertFalse(path.exists())
        self.assertEqual(list(path.parent.iterdir()), [])

    def test_concurrent_writes_publish_a_whole_file(self):
        path = core.cache_path(ARTIFACT)
        contents = [bytes([n]) * 100_000 for n in range(8)]
        threads = [threading.Thread(target=core.write_atomically, args=(path, lambda out, c=c: out.write(c)))
                   for c in contents]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertIn(path.read_bytes(), contents)
        self.assertEqual([p.name for p in path.parent.iterdir()], [path.name])


if __name__ == "__main__":
    unittest.main()
