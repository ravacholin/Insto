#!/usr/bin/env python3
"""Compare Groq Whisper configurations on the same recordings. It only transcribes: nothing said in a recording is
ever executed, sent or acted upon.

Configurations (docs/VOICE-CAPTURE.md, «Comparar configuraciones de Whisper»), all on the same recordings:
  A  whisper-large-v3-turbo, original vocabulary   (what Insto sends by default, as in 1.46.0)
  B  whisper-large-v3,       original vocabulary
  C  whisper-large-v3-turbo, expanded vocabulary   (the 26 suggestions sent on their own, as #177 did)
  D  whisper-large-v3,       expanded vocabulary

Every request is the one GroqTranscriber sends: model, language=es, response_format=verbose_json, temperature=0,
then the prompt when there is one (no timestamp_granularities, which #177 added and is gone). The prompt is built
exactly like VocabularyHints.build: intro, fixed names, the person's dictionary, routines, places, learned phrases,
apps (and pinned contacts only if listed), at most 600 characters and 224 estimated tokens. The «expanded» prompt
puts the suggestions right after the person's dictionary, where #177 put them. Only the standard library is used.

Music names (1.57.0, docs/SPOTIFY.md «Reconocimiento musical especializado»), with --music, on recordings of Spotify
requests. Seven configurations, the same audio each:
  M1 turbo,    general prompt,          language es   (the first hearing, as Insto sends it)
  M2 large-v3, general prompt,          language es
  M3 turbo,    general prompt + music,  language es   (the music names of 1.57.0 in the general prompt)
  M4 turbo,    music prompt,            language es   (the second hearing, as Insto sends it)
  M5 large-v3, music prompt,            language es
  M6 turbo,    music prompt,            automatic language
  M7 large-v3, music prompt,            automatic language
The music prompt is built like MusicRehearPrompt: «Pedido de música en Spotify. Nombres posibles: », the case's
«references» (real names only, never the misheard form), at most 8 names and 110 estimated tokens. The general prompt
+ music adds the case's «references» as music terms (at most 12 and 180 characters). Scored per answer: the expected
name present (exact, folded), the best similarity of any word window with it, WER, latency and cost. These results
are acoustic evidence; the textual benchmark of the Kotlin tests (MusicRecognitionBenchmarkTest) is not.

Usage:
  scripts/voice/compare-whisper.py --self-test
  scripts/voice/compare-whisper.py CASES.json --dry-run [--vocabulary VOCAB.json]
  GROQ_API_KEY=... scripts/voice/compare-whisper.py CASES.json [--vocabulary VOCAB.json] [--configs ABCD]
      [--noise-db -20] [--out report.json]
  GROQ_API_KEY=... scripts/voice/compare-whisper.py MUSIC.json --music [--configs M1M4M5] [--vocabulary VOCAB.json]
      [--out music-report.json]

MUSIC.json (see scripts/voice/music-cases.example.json): a list of
  {"file": "...", "expected": "Poné Radiohead en Spotify", "name": "Radiohead", "kind": "artist",
   "references": ["Radiohead", "Radio Futura"], "tags": ["inglés"]}

CASES.json (see scripts/voice/whisper-cases.example.json): a list of
  {"file": "path relative to CASES.json", "expected": "texto correcto", "tags": ["corta"],
   "terms": ["Shizuku"], "recipients": ["Cosme"], "intent": ["alarma"]}
VOCAB.json (optional; the phone's own lists, typed or copied by hand): {"custom": [...], "routines": [...],
  "places": [...], "phrases": [...], "apps": [...], "contacts": [...]}. Without it the prompt has only the fixed names.
Use only recordings you made or are allowed to use. «expected» "" marks a silence/noise case: the right answer is
an empty or doubtful transcription. With --noise-db, every 16-bit PCM WAV case is also sent with white noise mixed in
at that level relative to full scale (tag «ruido»). Audio and transcripts are never written anywhere but --out.

What is scored (per answer): WER; negations; quantities (numbers); clock times and days; recipients; opposite actions
(prendé/apagá, subí/bajá, abrí/cerrá, poné/sacá…); relevant omissions and additions; a valid order rejected as empty
or doubtful; a silence accepted. «intent_ok» is true only when every one of those critical checks passes and every
«intent» keyword is present: losing a «no» is never a correct intent. API errors are counted apart and also as a
failure in «intent_ok_all». Passing unit tests is not evidence of better recognition; only real recordings are.
"""
import argparse
import io
import json
import math
import os
import random
import re
import struct
import sys
import time
import unicodedata
import urllib.error
import urllib.request
import uuid
import wave

URL = "https://api.groq.com/openai/v1/audio/transcriptions"
CONFIGS = {"A": ("whisper-large-v3-turbo", False), "B": ("whisper-large-v3", False),
           "C": ("whisper-large-v3-turbo", True), "D": ("whisper-large-v3", True)}
# --music: (model, prompt kind, language). Prompt kinds: general, general+music, music.
MUSIC_CONFIGS = {
    "M1": ("whisper-large-v3-turbo", "general", "es"), "M2": ("whisper-large-v3", "general", "es"),
    "M3": ("whisper-large-v3-turbo", "general+music", "es"), "M4": ("whisper-large-v3-turbo", "music", "es"),
    "M5": ("whisper-large-v3", "music", "es"), "M6": ("whisper-large-v3-turbo", "music", None),
    "M7": ("whisper-large-v3", "music", None),
}
MUSIC_INTRO = "Pedido de música en Spotify. Nombres posibles: "
MUSIC_NAMES = 8
MUSIC_TOKENS = 110
MUSIC_TERMS = 12
MUSIC_CHARS = 180
# Groq's speech-to-text page, checked 2026-12-07: USD per audio hour, and the 10 s minimum billed per request.
PRICE_PER_HOUR = {"whisper-large-v3": 0.111, "whisper-large-v3-turbo": 0.04}
MIN_BILLED_SECONDS = 10.0
# The same lists as CustomVocabularyStore.SEEDS and VocabularyHints (app/src/main/java/com/example/speech).
SEEDS = ["Insto", "Instinct", "Omniremote", "Groq", "Gemini", "Shizuku", "Niagara Launcher", "Fidelo", "Expanish",
         "DiarioELE", "Nodo ELE", "Flowbox", "Bravia", "Cosme", "Tita",
         "poné", "sacá", "prendé", "apagá", "subí", "bajá", "abrí", "cerrá", "mandame", "recordame", "avisame"]
FIXED = ["Instinct", "WhatsApp", "Spotify", "YouTube", "linterna", "cronómetro", "temporizador", "alarma", "No molestar"]
INTRO = "Podés escuchar pedidos con estas palabras y nombres. "
MAX_LENGTH = 600
PROMPT_TOKENS = 224
NEGATIONS = {"no", "nunca", "ni", "nada", "nadie", "tampoco", "sin", "jamas", "ningun", "ninguna", "ninguno"}
NUMBER_WORDS = {
    # «un», «una» and «uno» are left out: as articles they would count as numbers in almost every order.
    "cero": 0, "dos": 2, "tres": 3, "cuatro": 4, "cinco": 5, "seis": 6, "siete": 7,
    "ocho": 8, "nueve": 9, "diez": 10, "once": 11, "doce": 12, "trece": 13, "catorce": 14, "quince": 15,
    "dieciseis": 16, "diecisiete": 17, "dieciocho": 18, "diecinueve": 19, "veinte": 20, "veinticinco": 25,
    "treinta": 30, "cuarenta": 40, "cincuenta": 50, "sesenta": 60, "setenta": 70, "ochenta": 80, "noventa": 90,
    "cien": 100,
}
HOUR_WORDS = {k: v for k, v in NUMBER_WORDS.items() if 0 <= v <= 12}
HOUR_WORDS.update({"una": 1, "un": 1})
DAYS = {"hoy", "manana", "pasado", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo", "noche",
        "tarde", "mediodia", "medianoche"}
STOPWORDS = {"a", "al", "el", "la", "los", "las", "lo", "le", "les", "de", "del", "en", "y", "o", "que", "un", "una",
             "con", "por", "para", "me", "te", "se", "mi", "tu", "su", "es", "este", "esta", "eso", "porfa", "favor"}
# Opposite actions: each family has two sides; folded verb roots (imperative voseo/tú, infinitive) with clitics.
ACTIONS = {
    "encender": (["prende", "encende", "enciende", "activa", "prender", "encender", "activar"],
                 ["apaga", "desactiva", "apagar", "desactivar"]),
    "subir": (["subi", "sube", "aumenta", "subir", "aumentar"], ["baja", "bajar", "reduci", "reduce", "reducir"]),
    "abrir": (["abri", "abre", "abrir"], ["cerra", "cierra", "cerrar"]),
    "poner": (["pone", "agrega", "crea", "programa", "poner", "agregar", "crear", "programar"],
              ["saca", "quita", "borra", "elimina", "cancela", "sacar", "quitar", "borrar", "eliminar", "cancelar"]),
    # «pará» is left out: folded it is «para», the preposition.
    "reproducir": (["reproduci", "reproduce", "reproducir", "segui", "seguir"], ["pausa", "frena", "pausar", "frenar"]),
}
CLITICS = ["", "la", "lo", "las", "los", "le", "les", "me", "nos"]


def fold(text):
    """Lowercase, no accents, no punctuation: what the metrics compare (PhoneCommandParser.normalize, roughly)."""
    text = unicodedata.normalize("NFD", text.lower())
    text = "".join(c for c in text if unicodedata.category(c) != "Mn")
    return " ".join("".join(c if c.isalnum() or c == "%" else " " for c in text).split())


def words(text):
    return fold(text).split()


# VocabularyHints.estimateTokens: Whisper's pre-tokenization chunks, one token per 4.5 UTF-8 bytes, at least one.
_CHUNKS = re.compile(r" ?[^\W\d_]+| ?\d+| ?[^\s\w]+|_+|\s+")


def estimate_tokens(text):
    return sum(max(1, (len(chunk.encode("utf-8")) * 2 + 8) // 9) for chunk in _CHUNKS.findall(text))


_UNSAFE = re.compile(r"[\s\u0000-\u001f\u007f-\u009f­​-‏ -‮⁠-⁤﻿]+")


def build_prompt(custom=(), routines=(), places=(), phrases=(), apps=(), contacts=(), expanded=False):
    """VocabularyHints.build, step by step; [expanded] puts SEEDS after the person's dictionary, as #177 did."""
    terms = list(FIXED) + list(custom) + (list(SEEDS) if expanded else []) + list(routines) + list(places) + \
        list(phrases) + list(apps) + list(contacts)
    prompt, seen = INTRO, set()
    for raw in terms:
        term = _UNSAFE.sub(" ", raw).strip()
        if sum(c.isdigit() for c in term) >= 5:
            continue
        key = fold(term)
        if not key or key in seen:
            continue
        seen.add(key)
        separator = "" if prompt == INTRO else ", "
        if len(term) > MAX_LENGTH - len(prompt) - len(separator):
            break
        if estimate_tokens(prompt + separator + term) > PROMPT_TOKENS:
            break
        prompt += separator + term
    return prompt if len(prompt) > len(INTRO) else None


def music_prompt(references):
    """MusicRehearPrompt.build: the intro and real names in order, without repeats, within 8 names and 110 tokens."""
    prompt, seen, added = MUSIC_INTRO, set(), 0
    for raw in references:
        term = _UNSAFE.sub(" ", raw).strip()[:60]
        key = fold(term)
        if not key or key in seen:
            continue
        nxt = prompt + (", " if added else "") + term
        if estimate_tokens(nxt + ".") > MUSIC_TOKENS:
            break
        seen.add(key)
        prompt, added = nxt, added + 1
        if added == MUSIC_NAMES:
            break
    return prompt + "." if added else None


def music_terms(references):
    """VocabularyHints.musicTerms: at most 12 names and 180 characters."""
    out, seen, chars = [], set(), 0
    for raw in references:
        term = _UNSAFE.sub(" ", raw).strip()
        if not term or fold(term) in seen or chars + len(term) + 2 > MUSIC_CHARS:
            continue
        seen.add(fold(term))
        out.append(term)
        chars += len(term) + 2
        if len(out) == MUSIC_TERMS:
            break
    return out


def general_with_music(vocabulary, references):
    """VocabularyHints.build with the music terms after the person's dictionary, where Insto puts them."""
    vocabulary = dict(vocabulary)
    vocabulary["custom"] = list(vocabulary.get("custom", [])) + music_terms(references)
    return build_prompt(**vocabulary)


def similarity(a, b):
    """A plain ratio (difflib) on folded text: a report number, not Insto's MusicSimilarity."""
    import difflib
    return difflib.SequenceMatcher(None, fold(a), fold(b)).ratio()


def name_score(name, text):
    """The expected name present (folded words) and the best similarity of a window of as many words."""
    target, said = words(name), words(text)
    present = bool(target) and any(said[i:i + len(target)] == target for i in range(len(said) - len(target) + 1))
    n = max(1, len(target))
    windows = [" ".join(said[i:i + n]) for i in range(max(1, len(said) - n + 1))] or [""]
    best = max(similarity(" ".join(target), w) for w in windows) if target else 0.0
    return {"name_ok": present, "name_similarity": round(best, 3)}


def summarize_music(rows):
    summary = {}
    for config in sorted({r["config"] for r in rows}):
        mine = [r for r in rows if r["config"] == config]
        ok = [r for r in mine if "error" not in r]
        model, kind, language = MUSIC_CONFIGS[config]
        billed = sum(max(MIN_BILLED_SECONDS, r.get("seconds") or 0) for r in mine)
        latencies = sorted(r["millis"] for r in ok)

        def mean(key):
            values = [float(r["score"][key]) for r in ok if key in r["score"]]
            return round(sum(values) / len(values), 3) if values else None
        summary[config] = {
            "model": model, "prompt": kind, "language": language or "auto", "requests": len(mine),
            "api_errors": len(mine) - len(ok), "name_ok": mean("name_ok"),
            "name_ok_all": round(sum(1 for r in mine if r["score"].get("name_ok")) / len(mine), 3) if mine else None,
            "name_similarity": mean("name_similarity"), "wer": mean("wer"),
            "latency_p50_ms": latencies[len(latencies) // 2] if latencies else None,
            "latency_max_ms": latencies[-1] if latencies else None,
            "billed_audio_seconds": round(billed, 1),
            "estimated_usd": round(billed / 3600 * PRICE_PER_HOUR[model], 5),
        }
    return summary


def request_fields(model, prompt, language="es"):
    """The form fields, in GroqTranscriber's order (the file goes last). language None: automatic detection."""
    fields = [("model", model)] + ([("language", language)] if language else []) + \
        [("response_format", "verbose_json"), ("temperature", "0")]
    if prompt and prompt.strip():
        fields.append(("prompt", prompt))
    return fields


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


def times(text):
    """Clock times («a las 7:30», «a las siete y media», «8 menos cuarto») as (hour, minute), and day words."""
    tokens = words(re.sub(r"(\d):(\d)", r"\1 hh \2", text))
    found, days = [], set()
    i = 0
    while i < len(tokens):
        token = tokens[i]
        if token in DAYS and not (token == "manana" and i > 0 and tokens[i - 1] in {"la", "de"}):
            days.add(token)
        if token == "las" or token == "la":
            hour_token = tokens[i + 1] if i + 1 < len(tokens) else ""
            hour = int(hour_token) if hour_token.isdigit() and int(hour_token) <= 24 else HOUR_WORDS.get(hour_token)
            if hour is not None:
                minute, j = 0, i + 2
                rest = tokens[j:j + 3]
                if rest[:1] == ["hh"] and len(rest) > 1 and rest[1].isdigit():
                    minute, j = int(rest[1]), j + 2
                elif rest[:2] == ["y", "media"]:
                    minute, j = 30, j + 2
                elif rest[:2] == ["y", "cuarto"]:
                    minute, j = 15, j + 2
                elif rest[:2] == ["menos", "cuarto"]:
                    hour, minute, j = (hour - 1) % 24, 45, j + 2
                elif rest[:1] == ["y"] and len(rest) > 1 and (rest[1].isdigit() or rest[1] in NUMBER_WORDS):
                    minute = int(rest[1]) if rest[1].isdigit() else NUMBER_WORDS[rest[1]]
                    j += 2
                found.append((hour, minute))
                i = j
                continue
        i += 1
    return sorted(found), days


def numbers(text):
    """Quantities said or written, outside clock times: digits («50 %») and number words, as a sorted list."""
    tokens = words(re.sub(r"(\d):(\d)", r"\1 hh \2", text))
    clock = set()
    for i, token in enumerate(tokens):
        if token in {"las", "la"} and i + 1 < len(tokens):
            clock.add(i + 1)
            if i + 3 < len(tokens) and tokens[i + 2] in {"hh", "y", "menos"}:
                clock.add(i + 3)
    found = []
    for i, token in enumerate(tokens):
        if i in clock:
            continue
        digits = token.rstrip("%")
        if digits.isdigit():
            found.append(int(digits))
        elif token in NUMBER_WORDS:
            found.append(NUMBER_WORDS[token])
    return sorted(found)


def negations(text):
    return sum(1 for w in words(text) if w in NEGATIONS)


def actions(text):
    """{family: side} for every action verb said: side 0 or 1 (prender/apagar…); both sides → 2."""
    said = {}
    tokens = set(words(text))
    for family, sides in ACTIONS.items():
        for side, roots in enumerate(sides):
            if any(root + clitic in tokens for root in roots for clitic in CLITICS):
                said[family] = 2 if family in said and said[family] != side else side
    return said


def contains(text, term):
    return f" {fold(term)} " in f" {fold(text)} "


def doubtful(segments):
    """TranscriptionConfidence: every segment silent-and-unlikely, or repetitive; no segment never rejects."""
    def bad(s):
        silent = (s.get("no_speech_prob") is not None and s.get("avg_logprob") is not None
                  and s["no_speech_prob"] > 0.6 and s["avg_logprob"] < -1.0)
        return silent or (s.get("compression_ratio") or 0) > 2.4
    return bool(segments) and all(bad(s) for s in segments)


def relevant(text):
    return {w for w in words(text) if w not in STOPWORDS and not w.isdigit() and w not in NUMBER_WORDS}


def score(case, text, segments):
    """What one answer got right. «intent_ok» needs every critical check, never just the keywords."""
    expected = case.get("expected", "")
    rejected = not text.strip() or doubtful(segments)
    result = {"wer": round(wer(expected, text), 3)}
    if not expected.strip():
        result["silence_ok"] = rejected
        return result
    result["wrongly_rejected"] = rejected
    if rejected:
        result["intent_ok"] = False
        return result
    result["negations_ok"] = negations(expected) == negations(text)
    result["numbers_ok"] = numbers(expected) == numbers(text)
    expected_times, expected_days = times(expected)
    heard_times, heard_days = times(text)
    result["times_ok"] = expected_times == heard_times and expected_days == heard_days
    recipients = case.get("recipients", [])
    result["recipients_ok"] = all(contains(text, r) for r in recipients)
    expected_actions, heard_actions = actions(expected), actions(text)
    result["opposite_action"] = any(f in heard_actions and heard_actions[f] != side
                                    for f, side in expected_actions.items())
    result["actions_ok"] = expected_actions == heard_actions
    if case.get("terms"):
        result["terms_ok"] = sum(contains(text, t) for t in case["terms"]) / len(case["terms"])
    required = list(case.get("intent", [])) + list(case.get("terms", [])) + list(recipients)
    result["omitted"] = [k for k in required if not contains(text, k) and str(k) not in map(str, numbers(text))]
    result["added"] = sorted(relevant(text) - relevant(expected))
    result["intent_ok"] = (result["negations_ok"] and result["numbers_ok"] and result["times_ok"]
                           and result["recipients_ok"] and result["actions_ok"] and not result["omitted"])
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


def transcribe(key, model, prompt, name, data, language="es"):
    boundary = uuid.uuid4().hex
    body = io.BytesIO()
    for field, value in request_fields(model, prompt, language):
        body.write(f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"\r\n\r\n'.encode())
        body.write(value.encode("utf-8") + b"\r\n")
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
    except (urllib.error.URLError, TimeoutError, ValueError) as error:
        return {"error": type(error).__name__, "millis": round((time.monotonic() - started) * 1000)}
    return {"text": (answer.get("text") or "").strip(), "segments": answer.get("segments") or [],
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

        def mean(key, pool=ok):
            values = [float(r["score"][key]) for r in pool if key in r["score"]]
            return round(sum(values) / len(values), 3) if values else None

        orders = [r for r in mine if r.get("has_order")]
        model = CONFIGS[config][0]
        billed = sum(max(MIN_BILLED_SECONDS, r.get("seconds") or 0) for r in mine)
        latencies = sorted(r["millis"] for r in ok)
        summary[config] = {
            "model": model, "expanded_vocabulary": CONFIGS[config][1], "requests": len(mine),
            "api_errors": len(mine) - len(ok),
            "wer": mean("wer"), "intent_ok": mean("intent_ok"),
            # Errors count as failures here: what the person would have lived.
            "intent_ok_all": round(sum(1 for r in orders if r["score"].get("intent_ok")) / len(orders), 3) if orders else None,
            "wrongly_rejected": mean("wrongly_rejected"), "negations_ok": mean("negations_ok"),
            "numbers_ok": mean("numbers_ok"), "times_ok": mean("times_ok"), "recipients_ok": mean("recipients_ok"),
            "opposite_action": mean("opposite_action"), "terms_ok": mean("terms_ok"), "silence_ok": mean("silence_ok"),
            "latency_p50_ms": latencies[len(latencies) // 2] if latencies else None,
            "latency_max_ms": latencies[-1] if latencies else None,
            "billed_audio_seconds": round(billed, 1),
            "estimated_usd": round(billed / 3600 * PRICE_PER_HOUR[model], 5),
        }
    return summary


# The 1.46.0 prompt for a known vocabulary; VocabularyHintsTest checks the Kotlin side builds the same string.
GOLDEN_VOCABULARY = {"custom": ["Jésica"], "routines": ["Salir de casa"], "places": ["Casa", "Trabajo"],
                     "phrases": ["prendé la luz del living"], "apps": ["Calculadora", "Mercado Pago"]}
GOLDEN_PROMPT = ("Podés escuchar pedidos con estas palabras y nombres. Instinct, WhatsApp, Spotify, YouTube, linterna, "
                 "cronómetro, temporizador, alarma, No molestar, Jésica, Salir de casa, Casa, Trabajo, "
                 "prendé la luz del living, Calculadora, Mercado Pago")


def self_test():
    assert build_prompt(**GOLDEN_VOCABULARY) == GOLDEN_PROMPT
    assert build_prompt() == INTRO + ", ".join(FIXED)
    expanded = build_prompt(**GOLDEN_VOCABULARY, expanded=True)
    assert expanded.startswith(INTRO + ", ".join(FIXED) + ", Jésica, Insto, Omniremote") and len(expanded) <= 600
    assert [f for f, _ in request_fields("whisper-large-v3-turbo", "x")] == \
        ["model", "language", "response_format", "temperature", "prompt"]
    assert "prompt" not in dict(request_fields("whisper-large-v3-turbo", "  "))
    assert round(wer("Poné una alarma a las siete", "pone una alarma a las 7"), 3) == 0.167
    assert times("Poné una alarma a las 7:30") == ([(7, 30)], set())
    assert times("a las siete y media") == ([(7, 30)], set())
    assert times("mañana a las 8 menos cuarto") == ([(7, 45)], {"manana"})
    assert numbers("Poné una alarma a las 7:30") == [] and numbers("subí al 50 %") == [50]
    assert numbers("un temporizador de quince minutos") == [15]
    assert negations("No mandes nada") == 2 and negations("mandá algo") == 0
    assert actions("Prendé la luz") == {"encender": 0} and actions("apagala") == {"encender": 1}
    assert contains("abrí shizuku ya", "Shizuku") and not contains("abrí shizu", "Shizuku")
    assert doubtful([{"no_speech_prob": 0.9, "avg_logprob": -1.5}]) and not doubtful([])
    assert not doubtful([{"no_speech_prob": 0.9}])
    assert score({"expected": ""}, "", [])["silence_ok"]
    assert not score({"expected": ""}, "Gracias por ver el video", [{"no_speech_prob": 0.1, "avg_logprob": -0.2}])["silence_ok"]
    # A lost negation is never a correct intent, even with every keyword present.
    lost = score({"expected": "No subas el volumen al 50 %", "intent": ["volumen", "50"]}, "subí el volumen al 50 %", [])
    assert lost["negations_ok"] is False and lost["numbers_ok"] is True and lost["intent_ok"] is False
    assert score({"expected": "Poné un temporizador de 15 minutos", "intent": ["temporizador"]},
                 "Poné un temporizador de 50 minutos", [])["intent_ok"] is False
    assert score({"expected": "Poné una alarma a las 7:30", "intent": ["alarma"]},
                 "Poné una alarma a las 6:30", [])["intent_ok"] is False
    wrong_person = score({"expected": "Mandale a Cosme que llego", "recipients": ["Cosme"]}, "Mandale a Coso que llego", [])
    assert wrong_person["recipients_ok"] is False and wrong_person["intent_ok"] is False
    opposite = score({"expected": "Prendé la linterna", "intent": ["linterna"]}, "Apagá la linterna", [])
    assert opposite["opposite_action"] is True and opposite["intent_ok"] is False
    assert score({"expected": "Abrí Shizuku", "intent": ["Shizuku"]}, "Abrí", [])["omitted"] == ["Shizuku"]
    rejected = score({"expected": "Sacá la alarma", "intent": ["alarma"]}, "Sacá la alarma",
                     [{"no_speech_prob": 0.9, "avg_logprob": -1.5}])
    assert rejected["wrongly_rejected"] is True and rejected["intent_ok"] is False
    good = score({"expected": "Poné una alarma a las 7:30", "intent": ["alarma"]}, "pone una alarma a las siete y media", [])
    assert good["intent_ok"] is True, good
    rows = [{"config": "A", "score": {"wer": 0.5, "intent_ok": True}, "millis": 300, "seconds": 2.0, "has_order": True},
            {"config": "A", "error": "HTTP 429", "score": {}, "millis": 100, "seconds": 2.0, "has_order": True}]
    a = summarize(rows)["A"]
    assert a["requests"] == 2 and a["api_errors"] == 1 and a["billed_audio_seconds"] == 20.0 and a["wer"] == 0.5
    assert a["intent_ok"] == 1.0 and a["intent_ok_all"] == 0.5
    # --music
    assert music_prompt(["Radiohead", "radiohead", "Radio Futura"]) == MUSIC_INTRO + "Radiohead, Radio Futura."
    assert music_prompt([]) is None
    many = music_prompt([f"Nombre de banda bastante largo {i}" for i in range(40)])
    assert estimate_tokens(many) <= MUSIC_TOKENS and many.count(",") < MUSIC_NAMES
    assert len(music_terms([f"Banda {i}" for i in range(40)])) == MUSIC_TERMS
    assert sum(len(t) + 2 for t in music_terms([f"Una banda de nombre largo {i}" for i in range(40)])) <= MUSIC_CHARS
    assert "Radiohead" in general_with_music({}, ["Radiohead"])
    assert [f for f, _ in request_fields("whisper-large-v3", "x", None)] == ["model", "response_format", "temperature", "prompt"]
    assert name_score("Radiohead", "Poné Radiohead en Spotify")["name_ok"]
    miss = name_score("Radiohead", "Poné radio jed en Spotify")
    assert not miss["name_ok"] and 0.5 < miss["name_similarity"] < 1
    assert name_score("Sigur Rós", "poné sigur ros")["name_ok"]
    music_rows = [{"config": "M4", "score": {"name_ok": True, "name_similarity": 1.0, "wer": 0.0}, "millis": 400, "seconds": 2.0},
                  {"config": "M4", "error": "HTTP 429", "score": {}, "millis": 50, "seconds": 2.0}]
    m4 = summarize_music(music_rows)["M4"]
    assert m4["name_ok"] == 1.0 and m4["name_ok_all"] == 0.5 and m4["api_errors"] == 1 and m4["prompt"] == "music"
    print("self-test ok")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("cases", nargs="?")
    parser.add_argument("--configs", default="ABCD")
    parser.add_argument("--vocabulary", help="JSON with custom, routines, places, phrases, apps, contacts")
    parser.add_argument("--noise-db", type=float)
    parser.add_argument("--dry-run", action="store_true", help="show the plan, the prompts and the quota; no request")
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--music", action="store_true", help="music names: the M1–M7 configurations")
    parser.add_argument("--out")
    args = parser.parse_args()
    if args.self_test:
        return self_test()
    if not args.cases:
        parser.error("CASES.json is required")
    if args.music:
        return music_main(args)
    configs = [c for c in args.configs.upper() if c in CONFIGS]
    vocabulary = {}
    if args.vocabulary:
        with open(args.vocabulary, encoding="utf-8") as f:
            vocabulary = {k: v for k, v in json.load(f).items()
                          if k in ("custom", "routines", "places", "phrases", "apps", "contacts")}
    prompts = {False: build_prompt(**vocabulary), True: build_prompt(**vocabulary, expanded=True)}
    cases = load_cases(args.cases, args.noise_db)
    seconds = [duration_seconds(c["path"], c["data"]) for c in cases]
    billed = sum(max(MIN_BILLED_SECONDS, s or 0) for s in seconds) * len(configs)
    print(f"{len(cases)} audios × {len(configs)} configuraciones = {len(cases) * len(configs)} pedidos; "
          f"≥ {billed:.0f} s de audio facturado")
    for expanded, prompt in prompts.items():
        print(f"prompt {'ampliado' if expanded else 'original'}: {len(prompt or '')} caracteres "
              f"(≈{estimate_tokens(prompt or '')} tokens): {prompt!r}")
    if args.dry_run:
        return
    key = os.environ.get("GROQ_API_KEY", "").strip()
    if not key:
        sys.exit("Falta GROQ_API_KEY.")
    rows = []
    for case, secs in zip(cases, seconds):
        for config in configs:
            model, expanded = CONFIGS[config]
            answer = transcribe(key, model, prompts[expanded], os.path.basename(case["path"]), case["data"])
            row = {"config": config, "file": case["file"], "tags": case.get("tags", []), "millis": answer["millis"],
                   "seconds": answer.get("duration") or secs, "has_order": bool(case.get("expected", "").strip())}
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


def music_main(args):
    wanted = re.findall(r"M\d", args.configs.upper()) or list(MUSIC_CONFIGS)
    configs = [c for c in wanted if c in MUSIC_CONFIGS]
    vocabulary = {}
    if args.vocabulary:
        with open(args.vocabulary, encoding="utf-8") as f:
            vocabulary = {k: v for k, v in json.load(f).items()
                          if k in ("custom", "routines", "places", "phrases", "apps", "contacts")}
    cases = load_cases(args.cases, None)
    seconds = [duration_seconds(c["path"], c["data"]) for c in cases]
    billed = sum(max(MIN_BILLED_SECONDS, s or 0) for s in seconds) * len(configs)
    print(f"{len(cases)} audios × {len(configs)} configuraciones = {len(cases) * len(configs)} pedidos; "
          f"≥ {billed:.0f} s de audio facturado")

    def prompt_for(case, kind):
        references = case.get("references", [])
        if kind == "music":
            return music_prompt(references)
        if kind == "general+music":
            return general_with_music(vocabulary, references)
        return build_prompt(**vocabulary)
    if args.dry_run:
        for case in cases[:3]:
            for kind in ("general", "general+music", "music"):
                p = prompt_for(case, kind)
                print(f"{case['file']} {kind}: {len(p or '')} caracteres (≈{estimate_tokens(p or '')} tokens): {p!r}")
        return
    key = os.environ.get("GROQ_API_KEY", "").strip()
    if not key:
        sys.exit("Falta GROQ_API_KEY.")
    rows = []
    for case, secs in zip(cases, seconds):
        for config in configs:
            model, kind, language = MUSIC_CONFIGS[config]
            answer = transcribe(key, model, prompt_for(case, kind), os.path.basename(case["path"]), case["data"], language)
            row = {"config": config, "file": case["file"], "tags": case.get("tags", []), "kind": case.get("kind"),
                   "millis": answer["millis"], "seconds": answer.get("duration") or secs}
            if "error" in answer:
                row.update(error=answer["error"], score={})
            else:
                result = name_score(case.get("name", ""), answer["text"])
                result["wer"] = round(wer(case.get("expected", ""), answer["text"]), 3)
                row.update(text=answer["text"], score=result)
            rows.append(row)
            print(f"{config} {case['file']}: {row.get('error') or row['text']!r} {row['score']} {row['millis']} ms")
    summary = summarize_music(rows)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            json.dump({"summary": summary, "rows": rows}, f, ensure_ascii=False, indent=2)


if __name__ == "__main__":
    main()
