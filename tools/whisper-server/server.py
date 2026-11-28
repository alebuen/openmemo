"""OpenAI-compatible speech-to-text server (POST /v1/audio/transcriptions) using faster-whisper on CPU.

OpenMemo's "Custom" speech provider points at this. The model stays loaded; requests run one at a time.
"""
import os
import tempfile
import threading
import time

from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from faster_whisper import WhisperModel

MODEL_NAME = os.environ.get("WHISPER_MODEL", "base.en")
API_KEY = os.environ.get("WHISPER_API_KEY", "")
THREADS = int(os.environ.get("WHISPER_THREADS", "4"))

model = WhisperModel(MODEL_NAME, device="cpu", compute_type="int8", cpu_threads=THREADS,
                     download_root="/models")
lock = threading.Lock()
app = FastAPI()


@app.get("/health")
def health():
    return {"ok": True, "model": MODEL_NAME}


@app.post("/v1/audio/transcriptions")
def transcribe(file: UploadFile = File(...), model_name: str = Form("", alias="model"),
               language: str = Form(""), authorization: str = Header("")):
    if API_KEY and authorization != f"Bearer {API_KEY}":
        raise HTTPException(status_code=401, detail="bad api key")
    with tempfile.NamedTemporaryFile(suffix=os.path.splitext(file.filename or "")[1] or ".wav") as tmp:
        tmp.write(file.file.read())
        tmp.flush()
        started = time.monotonic()
        with lock:
            segments, info = model.transcribe(tmp.name, language=language[:2] or None,
                                              beam_size=1, vad_filter=True)
            text = "".join(s.text for s in segments).strip()
        print(f"transcribed {info.duration:.1f}s audio in {time.monotonic() - started:.2f}s: {text!r}", flush=True)
    return {"text": text}
