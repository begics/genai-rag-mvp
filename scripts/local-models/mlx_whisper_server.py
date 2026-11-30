#!/usr/bin/env python3
import gc
import hmac
import json
import logging
import os
import tempfile
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import mlx.core as mx
import mlx_whisper

MAX_FILE_BYTES = 100 * 1024 * 1024
SUPPORTED_EXTENSIONS = {
    "aac", "flac", "m4a", "mp3", "mp4", "ogg", "opus", "wav", "webm", "wma",
}
API_TOKEN = os.environ.get("RAG_MLX_WHISPER_API_TOKEN", "")
MODEL = os.environ.get(
    "RAG_MLX_WHISPER_MODEL",
    "mlx-community/whisper-large-v3-turbo",
)
LANGUAGE = os.environ.get("RAG_MLX_WHISPER_LANGUAGE", "").strip() or None


class TranscriptionHandler(BaseHTTPRequestHandler):
    server_version = "LocalMLXWhisper"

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
                options = {"path_or_hf_repo": MODEL, "task": "transcribe", "verbose": False}
                if LANGUAGE:
                    options["language"] = LANGUAGE
                result = mlx_whisper.transcribe(audio_file.name, **options)
            transcript = result.get("text", "").strip()
            del result
            if not transcript:
                self.respond(422, {"error": "MLX Whisper returned an empty transcript"})
                return
            self.respond(200, {"text": transcript})
            logging.info(
                "Transcription completed: bytes=%d elapsed_seconds=%.1f",
                length,
                time.monotonic() - started,
            )
        except Exception:
            logging.exception("Local MLX Whisper transcription failed")
            self.respond(500, {"error": "local transcription failed"})
        finally:
            gc.collect()
            mx.clear_cache()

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
    host = os.environ.get("RAG_MLX_WHISPER_HOST", "127.0.0.1")
    port = int(os.environ.get("RAG_MLX_WHISPER_PORT", "18766"))
    if host != "127.0.0.1":
        raise SystemExit("MLX Whisper must bind to loopback only")
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    server = HTTPServer((host, port), TranscriptionHandler)
    logging.info("Local MLX Whisper ready on loopback; model=%s", MODEL)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        logging.info("Stopping local MLX Whisper")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
