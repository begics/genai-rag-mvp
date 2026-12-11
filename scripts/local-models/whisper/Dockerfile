# syntax=docker/dockerfile:1
FROM python:3.13-slim-bookworm@sha256:f0fa218d5b06f9b9235024fa061cde2cb141f726de52134471053d2d9b5324a3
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
