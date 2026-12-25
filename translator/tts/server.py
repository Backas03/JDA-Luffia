import argparse
import json
import os
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np

SOURCE_RATE = 44100
OUTPUT_RATE = 24000
UP = 80
DOWN = 147
HALF_TAPS = 32
PASSBAND = 0.94
KAISER_BETA = 8.0
MAX_BODY = 64 * 1024
SOCKET_TIMEOUT = 75
VOICES = ("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
LETTERS = dict(zip("ABCDEFGHIJKLMNOPQRSTUVWXYZ", (
    "에이 비 씨 디 이 에프 지 에이치 아이 제이 케이 엘 엠 엔 오 피 큐 알 에스 티 유 브이 더블유 엑스 와이 지").split()))
ACRONYM = re.compile(r"(?<![A-Za-z])[B-DF-HJ-NP-TV-XZ]{2,4}(?![A-Za-z])")
HANGUL = re.compile("[\u1100-\u11ff\u3130-\u318f\uac00-\ud7a3]")
KANA = re.compile("[\u3040-\u30ff\uff66-\uff9f]")
HAN = re.compile("[\u4e00-\u9fff]")
LATIN = re.compile("[A-Za-z]")


def filter_bank():
    offsets = np.arange(1 - HALF_TAPS, HALF_TAPS + 1)
    distance = offsets - np.arange(UP)[:, None] / UP
    cutoff = PASSBAND * OUTPUT_RATE / SOURCE_RATE
    window = np.i0(KAISER_BETA * np.sqrt(np.clip(1 - (distance / HALF_TAPS) ** 2, 0, 1)))
    bank = np.sinc(cutoff * distance) * window
    return (bank / bank.sum(axis=1, keepdims=True)).astype(np.float32)


BANK = filter_bank()


def resample(samples):
    count = len(samples) * UP // DOWN
    out = np.zeros(count, dtype=np.float32)
    if count == 0:
        return out
    padded = np.pad(samples.astype(np.float32), (HALF_TAPS - 1, HALF_TAPS))
    windows = np.lib.stride_tricks.sliding_window_view(padded, 2 * HALF_TAPS)
    for first in range(min(UP, count)):
        part = out[first::UP]
        start = first * DOWN
        part[:] = windows[start // UP::DOWN][:len(part)] @ BANK[start % UP]
    return out


def to_pcm(samples):
    return (np.clip(resample(samples), -1, 1) * 32767).round().astype("<i2").tobytes()


def load_names(path):
    if not path.exists():
        return {}
    return {key.lower(): value for key, value in json.loads(path.read_text(encoding="utf-8")).items()}


class Reader:
    def __init__(self, names):
        self.names = names
        keys = "|".join(re.escape(key) for key in sorted(names, key=len, reverse=True))
        self.pattern = re.compile(rf"(?<![A-Za-z])(?:{keys})(?![A-Za-z])", re.IGNORECASE) if keys else None

    def korean(self, text):
        if self.pattern:
            text = self.pattern.sub(lambda m: self.names.get(m.group().lower(), m.group()), text)
        return ACRONYM.sub(lambda m: "".join(LETTERS[c] for c in m.group()), text)

    def read(self, text):
        if HANGUL.search(text):
            return self.korean(text), "ko"
        if KANA.search(text) or HAN.search(text):
            return text, "ja"
        if not LATIN.search(text):
            return text, "na" if any(c.isalpha() for c in text) else "ko"
        spelled = self.korean(text)
        return (text, "en") if LATIN.search(spelled) else (spelled, "ko")


class Engine:
    def __init__(self, voice, threads, steps, reader):
        from supertonic import TTS

        self.tts = TTS(intra_op_num_threads=threads)
        self.steps = steps
        self.reader = reader
        self.default = voice
        self.styles = {name: self.tts.get_voice_style(name) for name in VOICES}
        self.supported = {}
        self.slots = threading.BoundedSemaphore(2)
        self.speak("준비", voice)

    def speakable(self, char):
        if char not in self.supported:
            self.supported[char] = char.isspace() or self.tts.model.text_processor.validate_text(char)[0]
        return self.supported[char]

    def speak(self, text, voice):
        text, language = self.reader.read(text)
        text = "".join(c if self.speakable(c) else " " for c in text).strip()
        if not any(c.isalnum() for c in text):
            return b""
        style = self.styles.get(voice.upper(), self.styles[self.default])
        with self.slots:
            samples, _ = self.tts(text, style, lang=language, total_steps=self.steps)
        return to_pcm(np.asarray(samples).reshape(-1))


def handler(engine):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = SOCKET_TIMEOUT

        def do_GET(self):
            if self.path == "/health":
                self.reply(200, b'{"status":"ok"}', "application/json")
            else:
                self.fail(404, "not found")

        def do_POST(self):
            length = self.headers.get("Content-Length", "")
            if not length.isdecimal() or int(length) > MAX_BODY:
                self.close_connection = True
                self.fail(413 if length.isdecimal() else 411, f"Content-Length must be 0 to {MAX_BODY}")
                return
            body = self.rfile.read(int(length))
            if self.path != "/v1/audio/speech":
                self.fail(404, "not found")
                return
            try:
                request = json.loads(body)
            except ValueError:
                request = None
            if not isinstance(request, dict) or not isinstance(request.get("input"), str) or not request["input"].strip():
                self.fail(400, "input must be a non-empty string")
                return
            if request.get("response_format", "pcm") != "pcm":
                self.fail(400, "response_format must be pcm")
                return
            started = time.perf_counter()
            try:
                pcm = engine.speak(request["input"], str(request.get("voice") or ""))
            except Exception as error:
                print(f"synthesis failed: {type(error).__name__}", file=sys.stderr, flush=True)
                self.fail(500, "synthesis failed")
                return
            print(f"{len(request['input'])} chars, {len(pcm) / 2 / OUTPUT_RATE:.1f}s audio, "
                  f"{time.perf_counter() - started:.2f}s", flush=True)
            self.reply(200, pcm, "audio/pcm")

        def fail(self, status, message):
            self.reply(status, json.dumps({"error": {"message": message}}).encode(), "application/json")

        def reply(self, status, body, content_type):
            try:
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(body)))
                if self.close_connection:
                    self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(body)
            except ConnectionError:
                self.close_connection = True

        def log_message(self, *args):
            pass

    return Handler


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):
        if not isinstance(sys.exc_info()[1], (ConnectionError, TimeoutError)):
            super().handle_error(request, client_address)


def main():
    here = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8179)
    parser.add_argument("--voice", default="M1", choices=VOICES)
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--steps", type=int, default=8)
    parser.add_argument("--names", type=Path, default=here / "names.json")
    args = parser.parse_args()
    os.environ.setdefault("SUPERTONIC_CACHE_DIR", str(here / "model"))
    engine = Engine(args.voice, args.threads, args.steps, Reader(load_names(args.names)))
    server = Server((args.host, args.port), handler(engine))
    print(f"supertonic {args.voice} on http://{args.host}:{args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
