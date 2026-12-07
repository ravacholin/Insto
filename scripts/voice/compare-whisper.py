#!/usr/bin/env python3
"""Compare Groq Whisper configurations on the same recordings, without executing anything they say.

Configurations (docs/VOICE-CAPTURE.md, «Comparar configuraciones de Whisper»):
  A  whisper-large-v3-turbo, no dictionary
  B  whisper-large-v3,       no dictionary
  C  whisper-large-v3-turbo, with dictionary
  D  whisper-large-v3,       with dictionary

Every request uses what the app sends: language=es, temperature=0, response_format=verbose_json,
timestamp_granularities[]=segment and, for C and D, a prompt built like VocabularyHints (a plain list of words,
with the intro sentence, at most 600 characters). Only the standard library is used.

Usage:
  scripts/voice/compare-whisper.py --self-test
  scripts/voice/compare-whisper.py CASES.json --dry-run
  GROQ_API_KEY=... scripts/voice/compare-whisper.py CASES.json [--configs ABCD] [--noise-db -20] [--out report.json]

CASES.json (see scripts/voice/whisper-cases.example.json): a list of
  {"file": "path relative to CASES.json", "expected": "texto correcto", "tags": ["corta", "rioplatense"],
   "terms": ["Shizuku"], "intent": ["poné", "alarma", "7"]}
Use only recordings you made or are allowed to use. «expected» "" marks a silence/noise case: the right answer is
an empty or doubtful transcription. With --noise-db, every 16-bit PCM WAV case is also sent with white noise mixed in
at that level relative to full scale (tag «ruido»). Audio and transcripts are never written anywhere but --out.
"""
import argparse
import io
import json
import math
import os
import random
import struct
import sys
import time
import unicodedata
import urllib.error
import urllib.request
import uuid
import wave

URL = "https://api.groq.com/openai/v1/audio/transcriptions"
MODELS = {"A": ("whisper-large-v3-turbo", False), "B": ("whisper-large-v3", False),
          "C": ("whisper-large-v3-turbo", True), "D": ("whisper-large-v3", True)}
# Groq's speech-to-text page, checked 2026-12-07: USD per audio hour, and the 10 s minimum billed per request.
PRICE_PER_HOUR = {"whisper-large-v3": 0.111, "whisper-large-v3-turbo": 0.04}
MIN_BILLED_SECONDS = 10.0
# The same seeds and fixed names as CustomVocabularyStore.SEEDS and VocabularyHints (app/src/main/java/com/example/speech).
SEEDS = ["Insto", "Instinct", "Omniremote", "Groq", "Gemini", "Shizuku", "Niagara Launcher", "Fidelo", "Expanish",
         "DiarioELE", "Nodo ELE", "Flowbox", "Bravia", "Cosme", "Tita",
         "poné", "sacá", "prendé", "apagá", "subí", "bajá", "abrí", "cerrá", "mandame", "recordame", "avisame"]
FIXED = ["Instinct", "WhatsApp", "Spotify", "YouTube", "linterna", "cronómetro", "temporizador", "alarma", "No molestar"]
NEGATIONS = {"no", "nunca", "ni", "nada", "nadie", "tampoco", "sin", "jamas"}
NUMBER_WORDS = {
    # «un», «una» and «uno» are left out: as articles they would count as numbers in almost every order.
    "cero": 0, "dos": 2, "tres": 3, "cuatro": 4, "cinco": 5, "seis": 6, "siete": 7,
    "ocho": 8, "nueve": 9, "diez": 10, "once": 11, "doce": 12, "trece": 13, "catorce": 14, "quince": 15,
    "dieciseis": 16, "diecisiete": 17, "dieciocho": 18, "diecinueve": 19, "veinte": 20, "veinticinco": 25,
    "treinta": 30, "cuarenta": 40, "cincuenta": 50, "sesenta": 60, "setenta": 70, "ochenta": 80, "noventa": 90,
    "cien": 100, "media": 30, "cuarto": 15,
}


def estimate_tokens(text):
    """Same pessimistic estimate as VocabularyHints.estimateTokens: 2.5 UTF-8 bytes per token."""
    return 0 if not text else math.ceil(len(text.encode("utf-8")) / 2.5)


def build_prompt(dictionary):
    """Like VocabularyHints.build: the intro sentence, the fixed names, then the dictionary; at most 600 characters."""
    intro, out, seen = "Podés escuchar pedidos con estas palabras y nombres. ", "", set()
    for term in FIXED + list(dictionary):
        key = fold(term)
        if not key or key in seen:
            continue
        seen.add(key)
        candidate = term if not out else out + ", " + term
        if len(intro) + len(candidate) > 600:
            break
        out = candidate
    return intro + out if out else ""


def fold(text):
    """Lowercase, no accents, no punctuation: what the accuracy metrics compare."""
    text = unicodedata.normalize("NFD", text.lower())
    text = "".join(c for c in text if unicodedata.category(c) != "Mn")
    return " ".join("".join(c if c.isalnum() or c == "%" else " " for c in text).split())


def words(text):
    return fold(text).split()


def wer(reference, hypothesis):
    ref, hyp = words(reference), words(hypothesis)
    if not ref:
        return 0.0 if not hyp else 1.0
    row = list(range(len(hyp) + 1))
    for i, r in enumerate(ref, 1):
        prev, row[0] = row[0], i
        for j, h in enumerate(hyp, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (r != h))
    return row[-1] / len(ref)


def numbers(text):
    """Numbers said or written: digits (also «7:30», «50 %») and the common number words, as a sorted list."""
    found = []
    for token in words(text.replace(":", " ")):
        digits = token.rstrip("%")
        if digits.isdigit():
            found.append(int(digits))
        elif token in NUMBER_WORDS:
            found.append(NUMBER_WORDS[token])
    return sorted(found)


def negations(text):
    return sum(1 for w in words(text) if w in NEGATIONS)


def contains(text, term):
    return f" {fold(term)} " in f" {fold(text)} "


def doubtful(segments):
    """TranscriptionConfidence: every segment silent-and-unlikely, or repetitive."""
    def bad(s):
        silent = s.get("no_speech_prob", 0) > 0.6 and s.get("avg_logprob", 0) < -1.0
        return silent or s.get("compression_ratio", 0) > 2.4
    return bool(segments) and all(bad(s) for s in segments)


def score(case, text, segments):
    expected = case.get("expected", "")
    result = {"wer": round(wer(expected, text), 3)}
    if not expected.strip():
        result["silence_ok"] = not text.strip() or doubtful(segments)
        return result
    result["negations_ok"] = negations(expected) == negations(text)
    if numbers(expected):
        result["numbers_ok"] = numbers(expected) == numbers(text)
    if case.get("terms"):
        result["terms_ok"] = sum(contains(text, t) for t in case["terms"]) / len(case["terms"])
    if case.get("intent"):
        result["intent_ok"] = all(contains(text, k) or str(k) in [str(n) for n in numbers(text)] for k in case["intent"])
    return result


def with_noise(path, level_db, seed=7):
    """The WAV at [path] with white noise at [level_db] dBFS mixed in, as bytes; None when not 16-bit PCM."""
    with wave.open(path, "rb") as source:
        if source.getsampwidth() != 2:
            return None
        params, frames = source.getparams(), source.readframes(source.getnframes())
    samples = struct.unpack(f"<{len(frames) // 2}h", frames)
    amplitude, rng = 32767 * 10 ** (level_db / 20), random.Random(seed)
    mixed = [max(-32768, min(32767, int(s + rng.gauss(0, amplitude)))) for s in samples]
    out = io.BytesIO()
    with wave.open(out, "wb") as target:
        target.setparams(params)
        target.writeframes(struct.pack(f"<{len(mixed)}h", *mixed))
    return out.getvalue()


def duration_seconds(path, data):
    if path.lower().endswith(".wav"):
        with wave.open(io.BytesIO(data), "rb") as w:
            return w.getnframes() / w.getframerate()
    return None


def transcribe(key, model, prompt, name, data):
    boundary = uuid.uuid4().hex
    fields = [("model", model), ("language", "es"), ("response_format", "verbose_json"),
              ("timestamp_granularities[]", "segment"), ("temperature", "0")]
    if prompt:
        fields.append(("prompt", prompt))
    body = io.BytesIO()
    for field, value in fields:
        body.write(f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"\r\n\r\n{value}\r\n'.encode())
    body.write(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
               f"Content-Type: application/octet-stream\r\n\r\n".encode())
    body.write(data)
    body.write(f"\r\n--{boundary}--\r\n".encode())
    request = urllib.request.Request(URL, data=body.getvalue(), method="POST", headers={
        "Authorization": f"Bearer {key}", "Content-Type": f"multipart/form-data; boundary={boundary}"})
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            answer = json.load(response)
    except urllib.error.HTTPError as error:
        return {"error": f"HTTP {error.code}", "millis": round((time.monotonic() - started) * 1000)}
    except (urllib.error.URLError, TimeoutError) as error:
        return {"error": type(error).__name__, "millis": round((time.monotonic() - started) * 1000)}
    return {"text": answer.get("text", "").strip(), "segments": answer.get("segments") or [],
            "duration": answer.get("duration"), "millis": round((time.monotonic() - started) * 1000)}


def load_cases(path, noise_db):
    base = os.path.dirname(os.path.abspath(path))
    with open(path, encoding="utf-8") as f:
        cases = json.load(f)
    out = []
    for case in cases:
        audio = os.path.join(base, case["file"])
        with open(audio, "rb") as f:
            out.append(dict(case, path=audio, data=f.read()))
        if noise_db is not None and audio.lower().endswith(".wav"):
            noisy = with_noise(audio, noise_db)
            if noisy:
                out.append(dict(case, path=audio, data=noisy, tags=case.get("tags", []) + ["ruido"],
                                file=case["file"] + f" +ruido {noise_db} dB"))
    return out


def summarize(rows):
    summary = {}
    for config in sorted({r["config"] for r in rows}):
        mine = [r for r in rows if r["config"] == config]
        ok = [r for r in mine if "error" not in r]
        def mean(key):
            values = [float(r["score"][key]) for r in ok if key in r["score"]]
            return round(sum(values) / len(values), 3) if values else None
        model = MODELS[config][0]
        billed = sum(max(MIN_BILLED_SECONDS, r.get("seconds") or 0) for r in mine)
        latencies = sorted(r["millis"] for r in ok)
        summary[config] = {
            "model": model, "dictionary": MODELS[config][1], "requests": len(mine), "errors": len(mine) - len(ok),
            "wer": mean("wer"), "negations_ok": mean("negations_ok"), "numbers_ok": mean("numbers_ok"),
            "terms_ok": mean("terms_ok"), "intent_ok": mean("intent_ok"), "silence_ok": mean("silence_ok"),
            "latency_p50_ms": latencies[len(latencies) // 2] if latencies else None,
            "latency_max_ms": latencies[-1] if latencies else None,
            "billed_audio_seconds": round(billed, 1),
            "estimated_usd": round(billed / 3600 * PRICE_PER_HOUR[model], 5),
        }
    return summary


def self_test():
    assert round(wer("Poné una alarma a las siete", "pone una alarma a las 7"), 3) == 0.167
    assert numbers("Poné una alarma a las 7:30") == [7, 30] and numbers("subí al 50 %") == [50]
    assert numbers("a las siete y media") == [7, 30]
    assert negations("No mandes nada") == 2 and negations("mandá algo") == 0
    assert contains("abrí shizuku ya", "Shizuku") and not contains("abrí shizu", "Shizuku")
    assert doubtful([{"no_speech_prob": 0.9, "avg_logprob": -1.5}]) and not doubtful([])
    assert score({"expected": ""}, "", [])["silence_ok"]
    s = score({"expected": "No subas el volumen al 50 %", "terms": [], "intent": ["volumen", "50"]},
              "subí el volumen al 50 %", [])
    assert s["negations_ok"] is False and s["numbers_ok"] is True and s["intent_ok"] is True
    prompt = build_prompt(SEEDS)
    assert prompt.startswith("Podés escuchar pedidos con estas palabras y nombres. Instinct, WhatsApp") and len(prompt) <= 600
    rows = [{"config": "A", "score": {"wer": 0.5}, "millis": 300, "seconds": 2.0},
            {"config": "A", "error": "HTTP 429", "score": {}, "millis": 100, "seconds": 2.0}]
    a = summarize(rows)["A"]
    assert a["requests"] == 2 and a["errors"] == 1 and a["billed_audio_seconds"] == 20.0 and a["wer"] == 0.5
    print("self-test ok")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("cases", nargs="?")
    parser.add_argument("--configs", default="ABCD")
    parser.add_argument("--dictionary", help="text file, one term per line (default: the app's suggested terms)")
    parser.add_argument("--noise-db", type=float)
    parser.add_argument("--dry-run", action="store_true", help="show the plan and the quota it would use; no request")
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--out")
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    if not args.cases:
        parser.error("CASES.json is required")
    configs = [c for c in args.configs.upper() if c in MODELS]
    dictionary = SEEDS
    if args.dictionary:
        with open(args.dictionary, encoding="utf-8") as f:
            dictionary = [line.strip() for line in f if line.strip()]
    prompt = build_prompt(dictionary)
    cases = load_cases(args.cases, args.noise_db)
    seconds = [duration_seconds(c["path"], c["data"]) for c in cases]
    billed = sum(max(MIN_BILLED_SECONDS, s or 0) for s in seconds) * len(configs)
    print(f"{len(cases)} audios × {len(configs)} configuraciones = {len(cases) * len(configs)} pedidos; "
          f"≥ {billed:.0f} s de audio facturado; prompt de {len(prompt)} caracteres (≈{estimate_tokens(prompt)} tokens)")
    if args.dry_run:
        return
    key = os.environ.get("GROQ_API_KEY", "").strip()
    if not key:
        sys.exit("Falta GROQ_API_KEY.")
    rows = []
    for case, secs in zip(cases, seconds):
        for config in configs:
            model, with_dictionary = MODELS[config]
            answer = transcribe(key, model, prompt if with_dictionary else None, os.path.basename(case["path"]), case["data"])
            row = {"config": config, "file": case["file"], "tags": case.get("tags", []), "millis": answer["millis"],
                   "seconds": answer.get("duration") or secs}
            if "error" in answer:
                row.update(error=answer["error"], score={})
            else:
                row.update(text=answer["text"], score=score(case, answer["text"], answer["segments"]))
            rows.append(row)
            print(f"{config} {case['file']}: {row.get('error') or row['text']!r} {row['score']} {row['millis']} ms")
    summary = summarize(rows)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            json.dump({"summary": summary, "rows": rows}, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    main()
