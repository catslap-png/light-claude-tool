#!/usr/bin/env python3
"""Audiobook server for the "Audiobooks" Light Phone tool.

Keeps your own DRM-free audiobook files in one folder on your server and lets
the phone download them. A small web page (open the server address in a
browser) uploads and deletes books.

- Every /api/ request needs the secret key ("Authorization: Bearer <key>").
- Uses only Python's standard library. If ffprobe (from ffmpeg) is installed,
  it reads durations and the chapter markers inside .m4b/.m4a/.mp3 files.
- Each book is a folder inside the library folder. A book is either one file
  (an .m4b with chapters inside) or many files (one per chapter).

Run: python3 book_server.py --library /path/to/library --key-file /path/to/key
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
import unicodedata
import urllib.parse
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

AUDIO_EXTENSIONS = {".mp3", ".m4b", ".m4a", ".aac", ".ogg", ".oga", ".opus", ".flac", ".wav"}
MAX_FILE_BYTES = 4 * 1024**3  # 4 GB per file
KEEP_FREE_BYTES = 2 * 1024**3  # refuse uploads that would leave less than 2 GB free
CHUNK = 1024 * 1024
META_NAME = ".book-meta.json"
META_VERSION = 2

_meta_lock = threading.Lock()


# ---------- library ----------

def natural_key(name: str):
    return [int(part) if part.isdigit() else part.lower() for part in re.split(r"(\d+)", name)]


def book_id(folder_name: str) -> str:
    return hashlib.sha256(folder_name.encode("utf-8")).hexdigest()[:16]


def clean_name(name: str, max_len: int = 150) -> str:
    """Makes a safe single path component, or returns "" if nothing is left."""
    name = unicodedata.normalize("NFC", name)
    name = "".join(ch for ch in name if ch.isprintable())
    name = re.sub(r'[\\/:*?"<>|]', " ", name)
    name = re.sub(r"\s+", " ", name).strip().strip(".").strip()
    return name[:max_len].strip()


def audio_files(folder: Path) -> list[Path]:
    files = [
        p for p in folder.iterdir()
        if p.is_file() and p.suffix.lower() in AUDIO_EXTENSIONS and not p.name.startswith(".")
    ]
    return sorted(files, key=lambda p: natural_key(p.name))


def probe(path: Path) -> dict:
    """Duration, tags and chapters from ffprobe, or {} if ffprobe isn't there or fails."""
    if not shutil.which("ffprobe"):
        return {}
    try:
        out = subprocess.run(
            ["ffprobe", "-v", "quiet", "-print_format", "json",
             "-show_format", "-show_chapters", str(path)],
            capture_output=True, timeout=120, check=False,
        )
        return json.loads(out.stdout or b"{}")
    except (OSError, ValueError, subprocess.SubprocessError):
        return {}


def seconds_to_ms(value) -> int:
    try:
        return max(0, int(round(float(value) * 1000)))
    except (TypeError, ValueError):
        return 0


def title_from_filename(name: str) -> str:
    stem = Path(name).stem
    stem = re.sub(r"[_]+", " ", stem)
    return stem.strip() or name


def build_meta(folder: Path, files: list[Path]) -> dict:
    file_entries = []
    chapters = []
    author = ""
    for index, path in enumerate(files):
        info = probe(path)
        fmt = info.get("format", {}) or {}
        tags = {k.lower(): v for k, v in (fmt.get("tags") or {}).items()}
        if not author:
            author = (tags.get("artist") or tags.get("album_artist") or "").strip()
        duration_ms = seconds_to_ms(fmt.get("duration"))
        file_entries.append({
            "name": path.name,
            "bytes": path.stat().st_size,
            "durationMs": duration_ms,
        })
        inner = info.get("chapters") or []
        if len(inner) >= 2:
            for n, ch in enumerate(inner, start=1):
                ch_tags = {k.lower(): v for k, v in (ch.get("tags") or {}).items()}
                chapters.append({
                    "title": (ch_tags.get("title") or "").strip() or f"Chapter {len(chapters) + 1}",
                    "file": index,
                    "startMs": seconds_to_ms(ch.get("start_time")),
                })
        else:
            title = (tags.get("title") or "").strip() if len(files) > 1 else ""
            chapters.append({
                "title": title or (title_from_filename(path.name) if len(files) > 1 else "Whole book"),
                "file": index,
                "startMs": 0,
            })
    return {
        "id": book_id(folder.name),
        "title": folder.name,
        "author": author[:150],
        "files": file_entries,
        "chapters": chapters,
        "totalBytes": sum(f["bytes"] for f in file_entries),
        "durationMs": sum(f["durationMs"] for f in file_entries),
    }


def signature(files: list[Path]) -> list:
    return [[p.name, p.stat().st_size, int(p.stat().st_mtime)] for p in files]


def load_book(folder: Path) -> dict | None:
    files = audio_files(folder)
    if not files:
        return None
    sig = signature(files)
    meta_path = folder / META_NAME
    with _meta_lock:
        try:
            cached = json.loads(meta_path.read_text("utf-8"))
            if cached.get("version") == META_VERSION and cached.get("signature") == sig:
                return cached["book"]
        except (OSError, ValueError, KeyError):
            pass
        book = build_meta(folder, files)
        try:
            tmp = meta_path.with_suffix(".tmp")
            tmp.write_text(json.dumps({"version": META_VERSION, "signature": sig, "book": book}), "utf-8")
            os.replace(tmp, meta_path)
        except OSError:
            pass
        return book


def list_books(library: Path) -> list[dict]:
    books = []
    for folder in sorted(library.iterdir(), key=lambda p: natural_key(p.name)):
        if folder.is_dir() and not folder.name.startswith("."):
            book = load_book(folder)
            if book:
                books.append(book)
    return books


def find_folder(library: Path, wanted_id: str) -> Path | None:
    for folder in library.iterdir():
        if folder.is_dir() and not folder.name.startswith(".") and book_id(folder.name) == wanted_id:
            return folder
    return None


# ---------- web ----------

class Handler(BaseHTTPRequestHandler):
    server_version = "BookServer/1"
    library: Path
    key: str

    def log_message(self, fmt, *args):  # keep logs short; never log the key
        sys.stderr.write("%s %s\n" % (self.command, self.path.split("?")[0][:120]))

    # helpers
    def send_json(self, status: int, payload: dict):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def authorized(self) -> bool:
        header = self.headers.get("Authorization", "")
        given = header[7:].strip() if header.startswith("Bearer ") else ""
        if given and hmac.compare_digest(given.encode(), self.key.encode()):
            return True
        time.sleep(1)  # slow down guessing
        self.send_json(HTTPStatus.UNAUTHORIZED, {"error": "Wrong key."})
        return False

    def route(self):
        parsed = urllib.parse.urlsplit(self.path)
        parts = [urllib.parse.unquote(p) for p in parsed.path.split("/") if p]
        query = urllib.parse.parse_qs(parsed.query)
        return parts, query

    # GET
    def do_GET(self):
        parts, _ = self.route()
        if not parts:
            return self.send_page()
        if parts[0] != "api":
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found."})
        if not self.authorized():
            return
        if parts == ["api", "health"]:
            return self.send_json(HTTPStatus.OK, {"ok": True})
        if parts == ["api", "books"]:
            return self.send_json(HTTPStatus.OK, {"books": list_books(self.library)})
        if len(parts) == 5 and parts[:2] == ["api", "books"] and parts[3] == "files":
            return self.send_book_file(parts[2], parts[4])
        self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found."})

    def send_page(self):
        body = PAGE.encode("utf-8")
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Content-Security-Policy", "default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'")
        self.end_headers()
        self.wfile.write(body)

    def send_book_file(self, wanted_id: str, index_text: str):
        folder = find_folder(self.library, wanted_id)
        if folder is None or not index_text.isdigit():
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "No such book."})
        files = audio_files(folder)
        index = int(index_text)
        if index >= len(files):
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "No such file."})
        path = files[index]
        size = path.stat().st_size
        start, end = 0, size - 1
        status = HTTPStatus.OK
        range_header = self.headers.get("Range", "")
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", range_header.strip())
        if match:
            start = int(match.group(1))
            if match.group(2):
                end = min(int(match.group(2)), size - 1)
            if start >= size or start > end:
                self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                self.send_header("Content-Range", f"bytes */{size}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            status = HTTPStatus.PARTIAL_CONTENT
        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        if status == HTTPStatus.PARTIAL_CONTENT:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        with path.open("rb") as f:
            f.seek(start)
            remaining = length
            while remaining > 0:
                chunk = f.read(min(CHUNK, remaining))
                if not chunk:
                    break
                try:
                    self.wfile.write(chunk)
                except (BrokenPipeError, ConnectionResetError):
                    return
                remaining -= len(chunk)

    # PUT /api/upload?book=<title>&file=<name>   (raw file bytes as the body)
    def do_PUT(self):
        parts, query = self.route()
        if parts != ["api", "upload"]:
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found."})
        if not self.authorized():
            return
        title = clean_name((query.get("book") or [""])[0])
        name = clean_name((query.get("file") or [""])[0])
        if not title or title.startswith("."):
            return self.send_json(HTTPStatus.BAD_REQUEST, {"error": "Give the book a title."})
        if not name or name.startswith(".") or Path(name).suffix.lower() not in AUDIO_EXTENSIONS:
            return self.send_json(HTTPStatus.BAD_REQUEST, {
                "error": "Only audio files can be uploaded: " + ", ".join(sorted(AUDIO_EXTENSIONS))})
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            return self.send_json(HTTPStatus.LENGTH_REQUIRED, {"error": "Missing file size."})
        if length <= 0 or length > MAX_FILE_BYTES:
            return self.send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "File is empty or over 4 GB."})
        if shutil.disk_usage(self.library).free - length < KEEP_FREE_BYTES:
            return self.send_json(HTTPStatus.INSUFFICIENT_STORAGE, {"error": "Not enough space left on the server."})
        folder = self.library / title
        folder.mkdir(exist_ok=True)
        target = folder / name
        partial = folder / ("." + name + ".part")
        received = 0
        try:
            with partial.open("wb") as f:
                while received < length:
                    chunk = self.rfile.read(min(CHUNK, length - received))
                    if not chunk:
                        break
                    f.write(chunk)
                    received += len(chunk)
            if received != length:
                partial.unlink(missing_ok=True)
                return self.send_json(HTTPStatus.BAD_REQUEST, {"error": "Upload was cut off. Try again."})
            os.replace(partial, target)
        except OSError as e:
            partial.unlink(missing_ok=True)
            return self.send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": f"Couldn't save: {e.strerror}"})
        self.send_json(HTTPStatus.OK, {"ok": True, "book": title, "file": name})

    # DELETE /api/books/<id>
    def do_DELETE(self):
        parts, _ = self.route()
        if len(parts) != 3 or parts[:2] != ["api", "books"]:
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "Not found."})
        if not self.authorized():
            return
        folder = find_folder(self.library, parts[2])
        if folder is None:
            return self.send_json(HTTPStatus.NOT_FOUND, {"error": "No such book."})
        if folder.resolve().parent != self.library.resolve():
            return self.send_json(HTTPStatus.BAD_REQUEST, {"error": "Refused."})
        shutil.rmtree(folder)
        self.send_json(HTTPStatus.OK, {"ok": True})


PAGE = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Audiobooks</title>
<style>
 body{font-family:system-ui,sans-serif;max-width:640px;margin:2em auto;padding:0 1em;color:#111;background:#fff}
 h1{font-size:1.4em} h2{font-size:1.1em;margin-top:2em}
 label{display:block;margin:1em 0 .3em;font-weight:600}
 input[type=text],input[type=password]{width:100%;padding:.5em;font-size:1em;box-sizing:border-box}
 button{font-size:1em;padding:.5em 1em;margin-top:1em;cursor:pointer}
 .note{color:#555;font-size:.9em} .err{color:#b00} .ok{color:#070}
 li{margin:.6em 0} li button{margin:0 0 0 .6em;padding:.2em .6em;font-size:.85em}
</style></head><body>
<h1>Audiobooks</h1>
<p class="note">Upload audiobook files you own that have no copy protection (for example MP3 or M4B).
Audible files won't play. Books you upload here show up in the phone tool under "Get books".</p>

<label for="key">Secret key</label>
<input id="key" type="password" autocomplete="off">
<p class="note">Remembered in this browser only.</p>

<h2>Add a book</h2>
<label for="title">Book title</label>
<input id="title" type="text" placeholder="e.g. The Hobbit">
<label for="files">Audio files (one file, or all the chapter files of one book)</label>
<input id="files" type="file" multiple accept=".mp3,.m4b,.m4a,.aac,.ogg,.oga,.opus,.flac,.wav,audio/*">
<button id="upload">Upload</button>
<p id="status" class="note"></p>

<h2>Books on the server</h2>
<button id="refresh">Show books</button>
<ul id="books"></ul>

<script>
const $ = id => document.getElementById(id);
$("key").value = localStorage.getItem("bookKey") || "";
$("key").addEventListener("change", () => localStorage.setItem("bookKey", $("key").value.trim()));
const key = () => $("key").value.trim();
function say(text, cls) { $("status").textContent = text; $("status").className = cls || "note"; }
function size(b) { return b > 1e9 ? (b/1e9).toFixed(2)+" GB" : (b/1e6).toFixed(1)+" MB"; }
function hours(ms) { if (!ms) return ""; const m = Math.round(ms/60000); return " · " + Math.floor(m/60) + "h " + (m%60) + "m"; }

function put(book, file) {
  return new Promise((resolve, reject) => {
    const x = new XMLHttpRequest();
    x.open("PUT", "api/upload?book=" + encodeURIComponent(book) + "&file=" + encodeURIComponent(file.name));
    x.setRequestHeader("Authorization", "Bearer " + key());
    x.upload.onprogress = e => { if (e.lengthComputable) say("Uploading " + file.name + ": " + Math.floor(100*e.loaded/e.total) + "%"); };
    x.onload = () => { let r = {}; try { r = JSON.parse(x.responseText); } catch (e) {}
      x.status === 200 ? resolve() : reject(new Error(r.error || ("Server replied " + x.status))); };
    x.onerror = () => reject(new Error("Connection lost."));
    x.send(file);
  });
}

$("upload").onclick = async () => {
  const title = $("title").value.trim(), files = [...$("files").files];
  if (!key()) return say("Enter the secret key first.", "err");
  if (!title) return say("Enter the book title.", "err");
  if (!files.length) return say("Choose the audio files.", "err");
  localStorage.setItem("bookKey", key());
  $("upload").disabled = true;
  try {
    for (let i = 0; i < files.length; i++) {
      say("Uploading file " + (i+1) + " of " + files.length + "…");
      await put(title, files[i]);
    }
    say("Done: \"" + title + "\" uploaded (" + files.length + " file" + (files.length > 1 ? "s" : "") + ").", "ok");
    $("files").value = ""; $("title").value = "";
    listBooks();
  } catch (e) { say(e.message, "err"); }
  $("upload").disabled = false;
};

async function listBooks() {
  if (!key()) return say("Enter the secret key first.", "err");
  const r = await fetch("api/books", {headers: {Authorization: "Bearer " + key()}});
  const data = await r.json().catch(() => ({}));
  if (!r.ok) return say(data.error || ("Server replied " + r.status), "err");
  const ul = $("books"); ul.textContent = "";
  if (!data.books.length) { ul.textContent = "No books yet."; return; }
  for (const b of data.books) {
    const li = document.createElement("li");
    li.textContent = b.title + " — " + b.chapters.length + " chapters · " + size(b.totalBytes) + hours(b.durationMs);
    const del = document.createElement("button");
    del.textContent = "Delete";
    del.onclick = async () => {
      if (!confirm("Delete \"" + b.title + "\" from the server? Copies already on the phone stay there.")) return;
      const d = await fetch("api/books/" + b.id, {method: "DELETE", headers: {Authorization: "Bearer " + key()}});
      d.ok ? listBooks() : say("Couldn't delete (" + d.status + ").", "err");
    };
    li.appendChild(del); ul.appendChild(li);
  }
}
$("refresh").onclick = listBooks;
</script>
</body></html>
"""


def read_or_make_key(path: Path) -> str:
    if path.exists():
        key = path.read_text("utf-8").strip()
        if len(key) >= 16:
            return key
    alphabet = "abcdefghjkmnpqrstuvwxyz23456789"  # no look-alike characters
    key = "-".join("".join(secrets.choice(alphabet) for _ in range(5)) for _ in range(5))
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(key + "\n")
    return key


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--library", required=True, type=Path)
    parser.add_argument("--key-file", required=True, type=Path)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", default=8790, type=int)
    parser.add_argument("--show-key", action="store_true", help="print the key and exit")
    args = parser.parse_args()

    key = read_or_make_key(args.key_file)
    if args.show_key:
        print(key)
        return
    args.library.mkdir(parents=True, exist_ok=True)
    Handler.library = args.library
    Handler.key = key
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    print(f"Book server on http://{args.host}:{args.port}, library {args.library}", file=sys.stderr)
    server.serve_forever()


if __name__ == "__main__":
    main()
