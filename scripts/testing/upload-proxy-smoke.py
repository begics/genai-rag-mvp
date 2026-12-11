#!/usr/bin/env python3
"""Safely verify the configured upload-size rejection through a running proxy."""

import os
import re
import socket
import ssl
import sys
from pathlib import Path
from urllib.parse import urlsplit


def configured_proxy_limit() -> int:
    config = Path(__file__).resolve().parents[2] / "frontend-service/nginx/default.conf"
    matches = re.findall(r"^\s*client_max_body_size\s+(\d+)([kmg]?)\s*;", config.read_text(), re.MULTILINE | re.IGNORECASE)
    if len(matches) != 1:
        raise RuntimeError(f"Expected one client_max_body_size directive in {config}")
    amount, unit = matches[0]
    return int(amount) * {"": 1, "k": 1024, "m": 1024**2, "g": 1024**3}[unit.lower()]


def read_response(response):
    status_line = response.readline().decode("iso-8859-1").strip()
    match = re.match(r"^HTTP/\d(?:\.\d)?\s+(\d{3})\b", status_line)
    if not match:
        raise RuntimeError(f"Unexpected proxy response: {status_line or '<empty response>'}")
    headers = {}
    while True:
        line = response.readline()
        if line in {b"\r\n", b"\n", b""}:
            break
        name, separator, value = line.decode("iso-8859-1").partition(":")
        if separator:
            headers[name.strip().lower()] = value.strip()
    return status_line, int(match.group(1)), headers


def main() -> int:
    base_url = os.environ.get("RAG_PROXY_BASE_URL")
    if not base_url:
        print("Set RAG_PROXY_BASE_URL to the running deployment's public base URL.", file=sys.stderr)
        return 2

    url = urlsplit(base_url)
    if url.scheme not in {"http", "https"} or not url.hostname:
        print("RAG_PROXY_BASE_URL must be an http(s) URL with a hostname.", file=sys.stderr)
        return 2

    body_limit = configured_proxy_limit()
    content_length = body_limit + 1
    port = url.port or (443 if url.scheme == "https" else 80)
    path = (url.path.rstrip("/") + "/api/uploads/batch") or "/api/uploads/batch"
    authority = url.netloc
    request = (
        f"POST {path} HTTP/1.1\r\n"
        f"Host: {authority}\r\n"
        "Content-Type: multipart/form-data; boundary=upload-proxy-limit-probe\r\n"
        f"Content-Length: {content_length}\r\n"
        "Expect: 100-continue\r\n"
        "Connection: close\r\n\r\n"
    ).encode("ascii")

    try:
        with socket.create_connection((url.hostname, port), timeout=10) as connection:
            connection.settimeout(10)
            if url.scheme == "https":
                context = ssl.create_default_context(cafile=os.environ.get("RAG_PROXY_CA_CERT"))
                connection = context.wrap_socket(connection, server_hostname=url.hostname)
            with connection, connection.makefile("rb") as response:
                connection.sendall(request)
                status_line, status, headers = read_response(response)
                if status == 100:
                    # Send one byte only if the proxy asks; an oversized declared length should
                    # then be rejected without sending or storing a complete multipart body.
                    connection.sendall(b"x")
                    status_line, status, headers = read_response(response)
                if status != 413:
                    raise RuntimeError(f"Expected proxy HTTP 413, got {status_line}")
                if "x-error-id" in headers:
                    raise RuntimeError("The request reached the application; expected rejection at the proxy")
    except (OSError, ssl.SSLError, RuntimeError) as error:
        print(f"Upload proxy smoke check failed: {error}", file=sys.stderr)
        return 1

    print(
        f"Upload proxy returned HTTP 413 for Content-Length {content_length} "
        f"(configured limit {body_limit}); no complete request body was sent."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
