import contextlib
import http.client
import io
import json
import sys
import threading
import time
import types
import unittest
from unittest import mock

import numpy as np

import server


def tone(rate, hertz, seconds=0.5):
    return np.sin(2 * np.pi * hertz * np.arange(int(rate * seconds)) / rate).astype(np.float32)


class ResampleTest(unittest.TestCase):
    def test_keeps_tones_the_output_can_hold(self):
        for hertz in (100, 1000, 8000):
            out = server.resample(tone(server.SOURCE_RATE, hertz))
            expected = tone(server.OUTPUT_RATE, hertz)[:len(out)]
            self.assertLess(np.abs(out - expected)[200:-200].max(), 0.002, hertz)

    def test_removes_tones_the_output_cannot_hold(self):
        self.assertLess(np.abs(server.resample(tone(server.SOURCE_RATE, 15000)))[200:-200].max(), 0.002)

    def test_handles_short_input(self):
        for length in (0, 1, 2, 63, 200):
            self.assertEqual(len(server.resample(np.ones(length))), length * server.UP // server.DOWN)

    def test_pcm_does_not_wrap_around(self):
        pcm = np.frombuffer(server.to_pcm(np.full(4000, 1.5)), dtype="<i2")
        self.assertEqual(pcm[500:-500].min(), 32767)


class ReaderTest(unittest.TestCase):
    reader = server.Reader({"yoasobi": "요아소비", "le sserafim": "르세라핌", "ado": "아도"})

    def test_names_and_acronyms_in_korean(self):
        self.assertEqual(self.reader.read("YOASOBI의 신곡 DM으로 보내"), ("요아소비의 신곡 디엠으로 보내", "ko"))
        self.assertEqual(self.reader.read("Le Sserafim 노래"), ("르세라핌 노래", "ko"))

    def test_leaves_longer_words_alone(self):
        self.assertEqual(self.reader.read("adobe 켜 WOW GPU"), ("adobe 켜 WOW GPU", "ko"))

    def test_other_languages(self):
        self.assertEqual(self.reader.read("YOASOBI is great"), ("YOASOBI is great", "en"))
        self.assertEqual(self.reader.read("夜に駆ける"), ("夜に駆ける", "ja"))
        self.assertEqual(self.reader.read("YOASOBI"), ("요아소비", "ko"))
        self.assertEqual(self.reader.read("123"), ("123", "ko"))
        self.assertEqual(self.reader.read("ｱﾘｶﾞﾄｳ"), ("ｱﾘｶﾞﾄｳ", "ja"))
        self.assertEqual(self.reader.read("Привет"), ("Привет", "na"))

    def test_letters_that_only_look_like_a_name(self):
        reader = server.Reader({"lisa": "리사", "spotify": "스포티파이"})
        self.assertEqual(reader.read("lısa 노래 ſpotify"), ("lısa 노래 ſpotify", "ko"))

    def test_works_without_names(self):
        self.assertEqual(server.Reader({}).read("PC 켜"), ("피씨 켜", "ko"))


class FakeTts:
    def __init__(self, intra_op_num_threads):
        self.model = self
        self.text_processor = self
        self.calls = []
        self.lock = threading.Lock()
        self.active = 0
        self.peak = 0

    def get_voice_style(self, name):
        return "style " + name

    def validate_text(self, char):
        return char != "ก", []

    def __call__(self, text, style, lang, total_steps):
        with self.lock:
            self.calls.append((text, style, lang, total_steps))
            self.active += 1
            self.peak = max(self.peak, self.active)
        time.sleep(0.02)
        with self.lock:
            self.active -= 1
        if "고장" in text:
            raise ValueError(text)
        return np.full((1, server.SOURCE_RATE), 0.5, dtype=np.float32), np.array([1.0])


class EngineTest(unittest.TestCase):
    def setUp(self):
        with mock.patch.dict(sys.modules, supertonic=types.SimpleNamespace(TTS=FakeTts)):
            self.engine = server.Engine("M1", 4, 8, server.Reader({"ado": "아도"}))
        self.engine.tts.calls.clear()

    def test_unknown_voice_uses_the_default(self):
        self.engine.speak("안녕", "sohee")
        self.engine.speak("안녕", "f2")
        self.assertEqual([call[1] for call in self.engine.tts.calls], ["style M1", "style F2"])

    def test_text_language_and_steps_reach_the_model(self):
        self.engine.speak("Ado 노래", "")
        self.engine.speak("夜に駆ける", "")
        self.assertEqual(self.engine.tts.calls, [("아도 노래", "style M1", "ko", 8), ("夜に駆ける", "style M1", "ja", 8)])

    def test_drops_unsupported_characters(self):
        self.engine.speak("안녕ก", "")
        self.assertEqual(self.engine.tts.calls[0][0], "안녕")
        self.assertEqual(self.engine.speak("กก", ""), b"")
        self.assertEqual(self.engine.speak("?!", ""), b"")
        self.assertEqual(len(self.engine.tts.calls), 1)

    def test_returns_output_rate_pcm(self):
        self.assertEqual(len(self.engine.speak("안녕", "")), server.OUTPUT_RATE * 2)

    def test_runs_two_at_once(self):
        threads = [threading.Thread(target=self.engine.speak, args=("안녕", "")) for _ in range(6)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        self.assertEqual(self.engine.tts.peak, 2)


class FakeEngine:
    def __init__(self):
        self.calls = []

    def speak(self, text, voice):
        self.calls.append((text, voice))
        if text == "고장":
            raise RuntimeError(text)
        return b"\x01\x02" * 10


class HttpTest(unittest.TestCase):
    def setUp(self):
        self.engine = FakeEngine()
        self.server = server.Server(("127.0.0.1", 0), server.handler(self.engine))
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)

    def tearDown(self):
        self.connection.close()
        self.server.shutdown()
        self.server.server_close()

    def post(self, body, path="/v1/audio/speech"):
        self.connection.request("POST", path, body if isinstance(body, bytes) else json.dumps(body))
        response = self.connection.getresponse()
        return response.status, response.read()

    def test_answers_what_the_bot_sends(self):
        status, body = self.post({"input": "안녕", "voice": "sohee", "language": "Korean",
                                  "response_format": "pcm", "max_new_tokens": 60})
        self.assertEqual((status, body), (200, b"\x01\x02" * 10))
        self.assertEqual(self.engine.calls, [("안녕", "sohee")])

    def test_rejects_bad_requests_and_keeps_serving(self):
        self.assertEqual(self.post(b"{")[0], 400)
        self.assertEqual(self.post([])[0], 400)
        self.assertEqual(self.post({"input": " "})[0], 400)
        self.assertEqual(self.post({"input": "안녕", "response_format": "mp3"})[0], 400)
        self.assertEqual(self.post({"input": "안녕"}, "/v1/audio/voices")[0], 404)
        self.assertEqual(self.post({"input": "고장"})[0], 500)
        self.assertEqual(self.post({"input": "안녕"})[0], 200)

    def test_never_logs_the_message(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            self.post({"input": "비밀 이야기"})
            self.post({"input": "고장"})
        self.assertIn("6 chars", output.getvalue())
        self.assertIn("RuntimeError", output.getvalue())
        self.assertNotIn("비밀", output.getvalue())
        self.assertNotIn("고장", output.getvalue())

    def test_rejects_large_bodies(self):
        self.connection.putrequest("POST", "/v1/audio/speech")
        self.connection.putheader("Content-Length", str(server.MAX_BODY + 1))
        self.connection.endheaders()
        response = self.connection.getresponse()
        response.read()
        self.assertEqual(response.status, 413)
        self.assertEqual(response.getheader("Connection"), "close")
        self.assertEqual(self.post({"input": "안녕"})[0], 200)

    def test_health(self):
        self.connection.request("GET", "/health")
        self.assertEqual(self.connection.getresponse().status, 200)


if __name__ == "__main__":
    unittest.main()
