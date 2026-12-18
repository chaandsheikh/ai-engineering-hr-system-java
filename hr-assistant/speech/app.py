"""The speech container: it only turns one recorded clip into text, with faster-whisper on the CPU.

hr-assistant (Java) cannot run faster-whisper, so it sends the clip here, over the internal Docker
network. The audio lives in memory for one request: it is decoded, transcribed and dropped. It is
never written to disk, stored or logged, and this container has no route to the internet.

    POST /transcribe?max_seconds=30   body = the audio bytes
      200 {"text", "duration_s", "decode_ms", "transcribe_ms"}
      4xx/5xx {"code", "message"}      codes: too_long, unsupported_format, transcription_unavailable
"""

import asyncio
import io
import logging
import os
import threading
import time

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
logger = logging.getLogger("speech")
logging.getLogger("faster_whisper").setLevel(logging.WARNING)  # nothing about a clip's content

SAMPLE_RATE = 16_000
UNAVAILABLE = "Voice input is not available right now. Please type your question."
DEFAULT_PROMPT = (
    "Questions about annual leave, sick leave, leave balance, leave requests, "
    "attendance and job details."
)

MODEL_NAME = os.getenv("WHISPER_MODEL", "base.en")
COMPUTE_TYPE = os.getenv("WHISPER_COMPUTE_TYPE", "int8")
CPU_THREADS = int(os.getenv("WHISPER_CPU_THREADS", "2"))
BEAM_SIZE = int(os.getenv("WHISPER_BEAM_SIZE", "1"))
INITIAL_PROMPT = os.getenv("WHISPER_INITIAL_PROMPT", "").strip() or DEFAULT_PROMPT
DOWNLOAD_ROOT = os.getenv("WHISPER_DOWNLOAD_ROOT") or None
PRELOAD = os.getenv("WHISPER_PRELOAD", "true").lower() == "true"


class SpeechError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status, self.code, self.message = status, code, message


_model = None
_load_lock = threading.Lock()
_busy = asyncio.Semaphore(1)  # CPU transcription is heavy: one clip at a time


def load_model() -> None:
    global _model
    with _load_lock:
        if _model is not None:
            return
        from faster_whisper import WhisperModel

        started = time.perf_counter()
        _model = WhisperModel(
            MODEL_NAME,
            device="cpu",
            compute_type=COMPUTE_TYPE,
            cpu_threads=CPU_THREADS,
            download_root=DOWNLOAD_ROOT,
        )
        logger.info("speech model loaded model=%s load_ms=%d", MODEL_NAME, (time.perf_counter() - started) * 1000)


def decode(data: bytes, max_seconds: float):
    """Decode from memory to 16 kHz mono float32. Stops as soon as the clip runs past the limit,
    so a long or crafted file cannot make us decode minutes of audio."""
    import av
    import numpy as np

    limit = int((max_seconds + 0.5) * SAMPLE_RATE)
    chunks, total = [], 0
    try:
        with av.open(io.BytesIO(data), mode="r") as container:
            resampler = av.AudioResampler(format="flt", layout="mono", rate=SAMPLE_RATE)
            for frame in container.decode(audio=0):
                for out in resampler.resample(frame):
                    samples = out.to_ndarray().reshape(-1)
                    chunks.append(samples)
                    total += len(samples)
                if total > limit:
                    raise SpeechError(413, "too_long", f"Please keep it under {max_seconds:g} seconds.")
            for out in resampler.resample(None):
                chunks.append(out.to_ndarray().reshape(-1))
    except SpeechError:
        raise
    except Exception:
        raise SpeechError(415, "unsupported_format", "That recording could not be read. Please try again.") from None
    if not chunks:
        return np.zeros(0, dtype=np.float32)
    return np.concatenate(chunks).astype(np.float32)


def run(data: bytes, max_seconds: float) -> dict:
    """Blocking: decode, check the length, transcribe. Runs in a worker thread."""
    t0 = time.perf_counter()
    audio = decode(data, max_seconds)
    duration = len(audio) / SAMPLE_RATE
    t1 = time.perf_counter()
    if duration > max_seconds + 0.5:
        raise SpeechError(413, "too_long", f"Please keep it under {max_seconds:g} seconds.")
    try:
        load_model()
    except Exception as exc:
        logger.warning("speech model unavailable model=%s error=%s", MODEL_NAME, type(exc).__name__)
        raise SpeechError(503, "transcription_unavailable", UNAVAILABLE) from None
    # English only, VAD on: silence and noise then give no text instead of invented words.
    segments, _info = _model.transcribe(
        audio,
        language="en",
        beam_size=BEAM_SIZE,
        vad_filter=True,
        condition_on_previous_text=False,
        # Domain words only (no answers, no names): helps "leave" over "lead" in noise.
        initial_prompt=INITIAL_PROMPT,
    )
    parts = [s.text.strip() for s in segments if s.no_speech_prob < 0.8]  # lazy: consume it here
    text = " ".join(p for p in parts if p).strip()
    t2 = time.perf_counter()
    return {
        "text": text,
        "duration_s": round(duration, 2),
        "decode_ms": int((t1 - t0) * 1000),
        "transcribe_ms": int((t2 - t1) * 1000),
    }


app = FastAPI(title="speech", docs_url=None, redoc_url=None)


@app.on_event("startup")
async def preload() -> None:
    if PRELOAD:
        # In the background: the service is up while the model loads.
        asyncio.get_running_loop().run_in_executor(None, _safe_load)


def _safe_load() -> None:
    try:
        load_model()
    except Exception as exc:
        logger.warning("speech model unavailable model=%s error=%s", MODEL_NAME, type(exc).__name__)


@app.get("/health")
async def health() -> dict:
    return {"status": "ok", "model_loaded": _model is not None}


@app.post("/transcribe")
async def transcribe(request: Request, max_seconds: float = 30) -> JSONResponse:
    data = await request.body()
    try:
        async with _busy:
            result = await asyncio.to_thread(run, data, max_seconds)
        logger.info(
            "transcribed duration_s=%s decode_ms=%d transcribe_ms=%d",
            result["duration_s"], result["decode_ms"], result["transcribe_ms"],
        )
        return JSONResponse(result)
    except SpeechError as exc:
        return JSONResponse({"code": exc.code, "message": exc.message}, status_code=exc.status)
    finally:
        data = None  # drop the audio as soon as it is transcribed (or refused)
