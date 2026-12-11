# syntax=docker/dockerfile:1
FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY rag-services/ragas-service/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r /app/requirements.txt \
    && mkdir -p /data \
    && chown 10001:10001 /data
COPY scripts/local-models/infomaniak_ragas_eval.py /app/infomaniak_ragas_eval.py
COPY rag-services/ragas-service/src/ragas_service.py /app/ragas_service.py
COPY rag-services/ragas-service/src/submit_ragas_job.py /app/submit_ragas_job.py
VOLUME ["/data"]
USER 10001
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=5 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8080/health', timeout=3)"
ENTRYPOINT ["python", "/app/ragas_service.py"]
