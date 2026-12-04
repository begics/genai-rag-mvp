# syntax=docker/dockerfile:1
FROM python:3.15-slim-bookworm@sha256:498829c717b1e59fc42f0e7865eafe4e04ca0f70a3769d4ae70ba218df54507c
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY whisper_server.py .
RUN useradd --uid 10001 --create-home whisper && mkdir -p /models && chown whisper /models
USER 10001
ENV HF_HOME=/models
EXPOSE 18766
ENTRYPOINT ["python", "whisper_server.py"]
