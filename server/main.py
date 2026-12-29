import mimetypes
import os
import re
import shutil
import tempfile
import threading
import time
import uuid
from pathlib import Path
from typing import Dict, List, Optional
from urllib.parse import urlparse

import yt_dlp
from fastapi import FastAPI, HTTPException
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

APP_VERSION = "1.0.0"
FILE_TTL_SECONDS = int(os.getenv("FILE_TTL_SECONDS", "900"))
WORK_ROOT = Path(tempfile.gettempdir()) / "pulso_media_jobs"
WORK_ROOT.mkdir(parents=True, exist_ok=True)

ALLOWED_HOSTS = {
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtu.be",
    "www.youtu.be",
}

app = FastAPI(title="Pulso Media API", version=APP_VERSION)

jobs_lock = threading.Lock()
jobs: Dict[str, dict] = {}


def validate_youtube_url(raw_url: str) -> str:
    url = (raw_url or "").strip()
    parsed = urlparse(url)
    if parsed.scheme not in {"http", "https"}:
        raise HTTPException(status_code=400, detail="Solo se permiten enlaces HTTP/HTTPS de YouTube.")
    host = (parsed.hostname or "").lower()
    if host not in ALLOWED_HOSTS:
        raise HTTPException(status_code=400, detail="El enlace no pertenece a un dominio de YouTube permitido.")
    return url


def is_members_only_error(message: str) -> bool:
    lowered = (message or "").lower()
    markers = (
        "members-only",
        "members only",
        "join this channel",
        "channel's members",
        "sign in to confirm",
        "login_required",
        "private video",
        "payment required",
    )
    return any(marker in lowered for marker in markers)


def format_duration(seconds: Optional[int], is_live: bool = False) -> str:
    if is_live:
        return "EN VIVO"
    if not seconds or seconds <= 0:
        return "--:--"
    h, rem = divmod(int(seconds), 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h > 0 else f"{m}:{s:02d}"


def cleanup_old_jobs() -> None:
    now = time.time()
    stale_ids: List[str] = []
    with jobs_lock:
        for job_id, data in jobs.items():
            if now - data.get("updated_at", now) > FILE_TTL_SECONDS and data.get("status") in {
                "COMPLETED",
                "FAILED",
                "MEMBERS_ONLY",
            }:
                stale_ids.append(job_id)
        for job_id in stale_ids:
            folder = WORK_ROOT / job_id
            if folder.exists():
                shutil.rmtree(folder, ignore_errors=True)
            jobs.pop(job_id, None)


def sanitize_filename(name: str) -> str:
    cleaned = re.sub(r'[\\/:*?"<>|]+', "_", name).strip()
    return (cleaned[:120] or "pulso_media")


class InfoRequest(BaseModel):
    url: str


class CreateJobRequest(BaseModel):
    url: str
    format: str = "VIDEO_HD"
    resolution: Optional[str] = "720p"
    audioBitrateKbps: Optional[int] = Field(default=320, ge=64, le=320)
    includeSubtitles: bool = False
    subtitleLanguage: Optional[str] = "es"
    embedSubtitles: bool = True
    audioTrackId: str = "orig"
    liveCaptureMode: Optional[str] = None


@app.get("/api/health")
def health():
    cleanup_old_jobs()
    return {"status": "ok", "version": APP_VERSION}


@app.post("/api/info")
def get_info(req: InfoRequest):
    cleanup_old_jobs()
    url = validate_youtube_url(req.url)

    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "skip_download": True,
        "extract_flat": "in_playlist",
        "noplaylist": False,
    }

    try:
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = ydl.extract_info(url, download=False)
    except yt_dlp.utils.DownloadError as exc:
        msg = str(exc)
        if is_members_only_error(msg):
            return {
                "url": url,
                "title": "Contenido exclusivo para miembros",
                "channel": "YouTube",
                "thumbnailUrl": None,
                "durationLabel": "--:--",
                "kind": "VIDEO",
                "availability": "MEMBERS_ONLY",
                "membersOnlyReason": "YouTube requiere una cuenta con membresía activa para acceder a este video.",
                "resolutions": ["360p", "480p", "720p", "1080p"],
                "bitrates": [128, 192, 256, 320],
                "audioTracks": [{"id": "orig", "label": "Audio original", "languageCode": "orig", "isOriginal": True}],
                "subtitles": [],
                "playlistEntries": [],
            }
        raise HTTPException(status_code=502, detail=f"No se pudo leer el enlace: {msg[:240]}")

    if info.get("_type") == "playlist":
        entries_raw = info.get("entries") or []
        playlist_entries = []
        for entry in entries_raw[:150]:
            if not entry:
                continue
            entry_id = str(entry.get("id") or uuid.uuid4().hex[:8])
            entry_url = entry.get("url") or f"https://www.youtube.com/watch?v={entry_id}"
            if not entry_url.startswith("http"):
                entry_url = f"https://www.youtube.com/watch?v={entry_url}"
            avail_raw = (entry.get("availability") or "public").lower()
            availability = "MEMBERS_ONLY" if avail_raw in {"subscriber_only", "premium_only", "needs_auth"} else "PUBLIC"
            playlist_entries.append(
                {
                    "id": entry_id,
                    "url": entry_url,
                    "title": entry.get("title") or "Video de la lista",
                    "channel": entry.get("uploader") or entry.get("channel") or "YouTube",
                    "durationLabel": format_duration(entry.get("duration")),
                    "thumbnailUrl": f"https://i.ytimg.com/vi/{entry_id}/hqdefault.jpg" if len(entry_id) == 11 else None,
                    "availability": availability,
                }
            )
        return {
            "url": url,
            "title": info.get("title") or "Lista de reproducción",
            "channel": info.get("uploader") or info.get("channel") or "YouTube",
            "thumbnailUrl": (playlist_entries[0]["thumbnailUrl"] if playlist_entries else None),
            "durationLabel": f"{len(playlist_entries)} ítems",
            "kind": "PLAYLIST",
            "availability": "PUBLIC",
            "resolutions": ["360p", "480p", "720p", "1080p", "1440p", "2160p"],
            "bitrates": [128, 192, 256, 320],
            "audioTracks": [{"id": "orig", "label": "Audio original", "languageCode": "orig", "isOriginal": True}],
            "subtitles": [
                {"languageCode": "es", "label": "Español", "isAutoGenerated": False},
                {"languageCode": "en", "label": "Inglés", "isAutoGenerated": False},
            ],
            "playlistEntries": playlist_entries,
        }

    is_live = bool(info.get("is_live"))
    avail_raw = (info.get("availability") or "public").lower()
    availability = "MEMBERS_ONLY" if avail_raw in {"subscriber_only", "premium_only", "needs_auth"} else "PUBLIC"

    heights = sorted(
        {
            int(f["height"])
            for f in (info.get("formats") or [])
            if f.get("vcodec") != "none" and isinstance(f.get("height"), int) and f["height"] >= 360
        }
    )
    resolutions = [f"{h}p" for h in heights if h in {360, 480, 720, 1080, 1440, 2160}]
    if not resolutions:
        resolutions = ["360p", "480p", "720p", "1080p"]

    audio_tracks = [{"id": "orig", "label": "Audio original", "languageCode": "orig", "isOriginal": True}]
    seen_langs = {"orig"}
    for f in (info.get("formats") or []):
        if f.get("acodec") != "none" and f.get("language"):
            lang = str(f["language"])
            if lang not in seen_langs:
                seen_langs.add(lang)
                audio_tracks.append(
                    {
                        "id": lang,
                        "label": f.get("language_note") or lang.upper(),
                        "languageCode": lang,
                        "isOriginal": False,
                    }
                )

    subtitles = []
    seen_subs = set()
    for lang_code in list((info.get("subtitles") or {}).keys())[:12]:
        seen_subs.add(lang_code)
        subtitles.append({"languageCode": lang_code, "label": lang_code.upper(), "isAutoGenerated": False})
    for lang_code in list((info.get("automatic_captions") or {}).keys())[:8]:
        if lang_code not in seen_subs and lang_code in {"es", "en", "pt", "fr", "de", "it"}:
            subtitles.append({"languageCode": lang_code, "label": f"{lang_code.upper()} (auto)", "isAutoGenerated": True})
    if not subtitles:
        subtitles = [
            {"languageCode": "es", "label": "Español", "isAutoGenerated": True},
            {"languageCode": "en", "label": "Inglés", "isAutoGenerated": True},
        ]

    return {
        "url": url,
        "title": info.get("title") or "Video de YouTube",
        "channel": info.get("uploader") or info.get("channel") or "YouTube",
        "thumbnailUrl": info.get("thumbnail"),
        "durationLabel": format_duration(info.get("duration"), is_live=is_live),
        "kind": "LIVE" if is_live else "VIDEO",
        "availability": availability,
        "membersOnlyReason": (
            "YouTube requiere una cuenta con membresía activa para acceder a este video."
            if availability == "MEMBERS_ONLY"
            else None
        ),
        "resolutions": resolutions,
        "bitrates": [128, 192, 256, 320],
        "audioTracks": audio_tracks[:8],
        "subtitles": subtitles,
        "playlistEntries": [],
    }


def _run_job(job_id: str, req: CreateJobRequest) -> None:
    folder = WORK_ROOT / job_id
    folder.mkdir(parents=True, exist_ok=True)
    is_audio = req.format.upper() == "AUDIO_MP3"
    bitrate = int(req.audioBitrateKbps or 320)

    def update(status: str, progress: int, **extra):
        with jobs_lock:
            if job_id in jobs:
                jobs[job_id]["status"] = status
                jobs[job_id]["progress"] = max(0, min(100, int(progress)))
                jobs[job_id]["updated_at"] = time.time()
                jobs[job_id].update(extra)

    def progress_hook(d: dict):
        status = d.get("status")
        if status == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            downloaded = d.get("downloaded_bytes") or 0
            pct = int((downloaded * 90) / total) if total > 0 else 25
            update("DOWNLOADING", max(5, min(90, pct)))
        elif status == "finished":
            update("CONVERTING", 92)

    output_template = str(folder / "%(title).100s.%(ext)s")
    ydl_opts: dict = {
        "outtmpl": output_template,
        "noplaylist": True,
        "quiet": True,
        "no_warnings": True,
        "progress_hooks": [progress_hook],
        "restrictfilenames": False,
    }

    if req.liveCaptureMode == "DVR":
        ydl_opts["live_from_start"] = True

    if is_audio:
        ydl_opts["format"] = "bestaudio/best"
        ydl_opts["postprocessors"] = [
            {
                "key": "FFmpegExtractAudio",
                "preferredcodec": "mp3",
                "preferredquality": str(bitrate),
            }
        ]
    else:
        height = 720
        if req.resolution:
            digits = "".join(ch for ch in req.resolution if ch.isdigit())
            if digits:
                height = int(digits)
        ydl_opts["format"] = f"bestvideo[height<={height}]+bestaudio/best[height<={height}]/best"
        ydl_opts["merge_output_format"] = "mp4"
        if req.includeSubtitles and req.subtitleLanguage:
            ydl_opts["writesubtitles"] = True
            ydl_opts["writeautomaticsub"] = True
            ydl_opts["subtitleslangs"] = [req.subtitleLanguage]
            if req.embedSubtitles:
                ydl_opts.setdefault("postprocessors", []).append({"key": "FFmpegEmbedSubtitle"})

    try:
        update("DOWNLOADING", 5)
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            ydl.download([req.url])

        produced = [p for p in folder.iterdir() if p.is_file()]
        if not produced:
            update("FAILED", 0, error="No se generó ningún archivo de salida.")
            return

        preferred_ext = ".mp3" if is_audio else ".mp4"
        chosen = next((p for p in produced if p.suffix.lower() == preferred_ext), produced[0])
        safe_name = sanitize_filename(chosen.name)
        mime_type = mimetypes.guess_type(chosen.name)[0] or ("audio/mpeg" if is_audio else "video/mp4")

        update(
            "COMPLETED",
            100,
            fileName=safe_name,
            mimeType=mime_type,
            sizeBytes=chosen.stat().st_size,
            downloadPath=f"/api/files/{job_id}",
            _file_path=str(chosen),
        )
    except yt_dlp.utils.DownloadError as exc:
        msg = str(exc)
        if is_members_only_error(msg):
            update(
                "MEMBERS_ONLY",
                0,
                error="YouTube requiere una membresía activa para descargar este contenido.",
            )
        else:
            update("FAILED", 0, error=msg[:240])
    except Exception as exc:
        update("FAILED", 0, error=str(exc)[:240])


@app.post("/api/jobs")
def create_job(req: CreateJobRequest):
    cleanup_old_jobs()
    clean_url = validate_youtube_url(req.url)
    req.url = clean_url

    job_id = uuid.uuid4().hex
    record = {
        "id": job_id,
        "status": "QUEUED",
        "progress": 0,
        "fileName": None,
        "mimeType": None,
        "sizeBytes": 0,
        "downloadPath": None,
        "error": None,
        "updated_at": time.time(),
    }
    with jobs_lock:
        jobs[job_id] = record

    worker = threading.Thread(target=_run_job, args=(job_id, req), daemon=True)
    worker.start()

    return {k: v for k, v in record.items() if not k.startswith("_") and k != "updated_at"}


@app.get("/api/jobs/{job_id}")
def get_job(job_id: str):
    with jobs_lock:
        record = jobs.get(job_id)
        if not record:
            raise HTTPException(status_code=404, detail="Trabajo no encontrado.")
        return {k: v for k, v in record.items() if not k.startswith("_") and k != "updated_at"}


@app.get("/api/files/{job_id}")
def download_file(job_id: str):
    with jobs_lock:
        record = jobs.get(job_id)
        if not record:
            raise HTTPException(status_code=404, detail="Archivo no encontrado.")
        file_path = record.get("_file_path")
        file_name = record.get("fileName") or f"pulso_{job_id}"
        mime_type = record.get("mimeType") or "application/octet-stream"

    if not file_path or not Path(file_path).exists():
        raise HTTPException(status_code=404, detail="El archivo ya expiró o no está disponible.")

    return FileResponse(path=file_path, media_type=mime_type, filename=file_name)
