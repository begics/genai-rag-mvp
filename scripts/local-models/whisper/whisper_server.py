#!/usr/bin/env python3
"""Containerized faster-whisper server with the same HTTP contract as mlx_whisper_server.py."""
import hmac
import json
import logging
import os
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from faster_whisper import WhisperModel

MAX_FILE_BYTES = 100 * 1024 * 1024
SUPPORTED_EXTENSIONS = {
    "aac", "flac", "m4a", "mp3", "mp4", "ogg", "opus", "wav", "webm", "wma",
}
API_TOKEN = os.environ.get("RAG_MLX_WHISPER_API_TOKEN", "")
MODEL = os.environ.get("WHISPER_MODEL", "small")
COMPUTE_TYPE = os.environ.get("WHISPER_COMPUTE_TYPE", "int8")
CPU_THREADS = int(os.environ.get("WHISPER_CPU_THREADS", "4"))
LANGUAGE = os.environ.get("RAG_MLX_WHISPER_LANGUAGE", "").strip() or None

_model = None
_model_lock = threading.Lock()


def model():
    global _model
    with _model_lock:
        if _model is None:
            _model = WhisperModel(MODEL, device="cpu", compute_type=COMPUTE_TYPE, cpu_threads=CPU_THREADS)
        return _model


class TranscriptionHandler(BaseHTTPRequestHandler):
    server_version = "LocalWhisper"
    # Per-socket-operation timeout so stalled clients cannot pin handler threads.
    timeout = 60

    def do_GET(self):
        if self.path != "/healthz":
            self.respond(404, {"error": "not found"})
            return
        self.respond(200, {"status": "UP"})

    def do_POST(self):
        if self.path != "/v1/transcriptions":
            self.respond(404, {"error": "not found"})
            return
        supplied = self.headers.get("Authorization", "")
        expected = f"Bearer {API_TOKEN}"
        if not API_TOKEN or not hmac.compare_digest(supplied, expected):
            self.respond(401, {"error": "unauthorized"})
            return
        if self.headers.get_content_type() != "application/octet-stream":
            self.respond(415, {"error": "expected application/octet-stream"})
            return
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            self.respond(411, {"error": "content length required"})
            return
        if length < 1:
            self.respond(400, {"error": "empty audio/video"})
            return
        if length > MAX_FILE_BYTES:
            self.respond(413, {"error": "audio/video exceeds 100 MiB"})
            return
        extension = self.headers.get("X-File-Extension", "").lower().lstrip(".")
        if extension not in SUPPORTED_EXTENSIONS:
            self.respond(400, {"error": "unsupported audio/video format"})
            return

        content = self.rfile.read(length)
        if len(content) != length:
            self.respond(400, {"error": "incomplete audio/video body"})
            return

        started = time.monotonic()
        try:
            with tempfile.NamedTemporaryFile(suffix=f".{extension}") as audio_file:
                audio_file.write(content)
                audio_file.flush()
                segments, _ = model().transcribe(audio_file.name, language=LANGUAGE, task="transcribe")
                transcript = " ".join(segment.text.strip() for segment in segments).strip()
            if not transcript:
                self.respond(422, {"error": "Whisper returned an empty transcript"})
                return
            self.respond(200, {"text": transcript})
            logging.info(
                "Transcription completed: bytes=%d elapsed_seconds=%.1f",
                length,
                time.monotonic() - started,
            )
        except Exception:
            logging.exception("Local Whisper transcription failed")
            self.respond(500, {"error": "local transcription failed"})

    def respond(self, status, payload):
        body = json.dumps(payload, ensure_ascii=True).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format_string, *args):
        logging.info("request status=%s", args[1] if len(args) > 1 else "unknown")


def main():
    if not API_TOKEN:
        raise SystemExit("RAG_MLX_WHISPER_API_TOKEN must be configured")
    host = os.environ.get("WHISPER_HOST", "0.0.0.0")
    port = int(os.environ.get("WHISPER_PORT", "18766"))
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    server = ThreadingHTTPServer((host, port), TranscriptionHandler)
    logging.info("Local Whisper ready; model=%s compute_type=%s", MODEL, COMPUTE_TYPE)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        logging.info("Stopping local Whisper")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
