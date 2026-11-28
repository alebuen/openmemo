FROM python:3.12-slim
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
# Bake the English models into the image so the container never downloads at start.
RUN python -c "from faster_whisper import WhisperModel; [WhisperModel(m, device='cpu', compute_type='int8', download_root='/models') for m in ('tiny.en', 'base.en')]"
COPY server.py .
EXPOSE 9000
HEALTHCHECK --interval=30s --timeout=5s CMD curl -fs http://127.0.0.1:9000/health || exit 1
CMD ["uvicorn", "server:app", "--host", "0.0.0.0", "--port", "9000"]
