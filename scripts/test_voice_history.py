"""Regression tests for the local Voice history reader. No device is contacted."""
import runpy
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).with_name("voice-history.py")
HISTORY = runpy.run_path(str(SCRIPT))


class VoiceHistoryReaderTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "snapshot.tsv"
        rows = [
            ("a", 1, "WAKE", "route=direct first=6 second=4 threshold=2.5"),
            ("a", 1, "CUE_PLAYED", ""),
            ("a", 1, "VOLUME_QUESTION", ""),
            ("a", 1, "PROMPT_PLAYED", ""),
            ("a", 1, "COMMAND", "type=set_volume"),
            ("a", 1, "RESULT", "status=completed"),
            ("a", 2, "TAP", ""),
            ("a", 2, "UNKNOWN_COMMAND", ""),
            ("b", 1, "WAKE", "route=verified first=0 second=0 threshold=2.5"),
            ("b", 1, "CANCELLED", ""),
            # The text snapshot arrives after the entire metadata journal.
            ("a", 1, "TEXT_COMMAND", "text=미디어 볼륨"),
            ("a", 1, "TEXT_PERCENT", "text=오십으로"),
            ("a", 2, "TEXT_COMMAND", "text=테스트 문장 type=play"),
            ("a", 1, "TEXT_DIRECT", "text=빅스야"),
            ("b", 1, "TEXT_VERIFIED", "text=픽스"),
            ("b", 0, "TEXT_REJECTED", "text=믹스 커피"),
        ]
        data = HISTORY["HEADER"] + "\n"
        for seq, (session, turn, event, detail) in enumerate(rows):
            data += f"2026-12-31T13:00:00Z\t{100 * seq}\t1.1.9\t{session}\t{turn}\t{event}\t{detail}\n"
        self.path.write_text(data + "# end\n", encoding="utf-8")

    def read(self, *args):
        return subprocess.check_output([sys.executable, str(SCRIPT), "--input", str(self.path), *args],
                                       encoding="utf-8")

    def test_private_rows_cannot_enter_the_default_summary(self):
        public = self.read()
        self.assertIn("자동 호출 2건  수동 호출 1건", public)
        self.assertIn("볼륨 재질문 1회  음성 재생 1회", public)
        for text in ("오십으로", "테스트 문장", "type=play", "빅스야", "믹스 커피"):
            self.assertNotIn(text, public)

    def test_private_text_is_joined_by_session_and_turn(self):
        private = self.read("--transcripts")
        self.assertIn("[직접 감지·추정] 빅스야 / 미디어 볼륨 / 오십으로 / set_volume / completed", private)
        self.assertIn("[수동] 터치 / 테스트 문장 type=play / - / - / UNKNOWN_COMMAND", private)
        self.assertIn("[재확인] 픽스 / - / - / - / CANCELLED", private)
        self.assertIn("믹스 커피", private)
        self.assertNotIn("미디어 볼륨", self.read("--transcripts", "--recent", "1"))
        self.assertNotIn("믹스 커피", self.read("--transcripts", "--recent", "0"))

    def test_text_requires_an_explicit_request_to_a_separate_read_only_path(self):
        data = self.path.read_bytes()
        with patch.object(subprocess, "check_output", return_value=data) as read:
            for transcripts, path in ((False, "/history"), (True, "/history-with-text")):
                HISTORY["collect"]("test-only", transcripts=transcripts)
                args = read.call_args.args[0]
                self.assertEqual(args[:-1], ["adb", "-s", "test-only", "exec-out", "content", "read", "--uri"])
                self.assertTrue(args[-1].endswith(path))

    def test_wrapped_and_interrupted_transfers(self):
        data = self.path.read_bytes()
        wrapped = b"sos start ---- !!\n" + data + b"Decrypt success\n"
        self.assertEqual(data, HISTORY["history_payload"](wrapped))
        with self.assertRaises(ValueError):
            HISTORY["summarize"](data[:-6])


if __name__ == "__main__":
    unittest.main()
