"""Single-process Forge public lobby for a small, trusted playgroup."""

import hashlib
import hmac
import secrets
import threading
import time
from datetime import datetime, timezone

from flask import Flask, abort, jsonify, request
from werkzeug.exceptions import HTTPException

app = Flask(__name__)
app.config["MAX_CONTENT_LENGTH"] = 8192
PATH = "/api/v1/rooms"
TTL = 300
MAX_ROOMS = 100
LANGUAGES = {"en", "es", "pt", "fr", "de", "it", "ja", "ko", "ru", "zh", "und"}
STATUSES = {"open", "full", "started"}
lock = threading.Lock()
rooms = {}


@app.errorhandler(HTTPException)
def error(exc):
    return jsonify(error=exc.description), exc.code


@app.after_request
def prevent_caching(response):
    response.headers["Cache-Control"] = "no-store"
    return response


def announcement():
    body = request.get_json()
    if not isinstance(body, dict) or body.get("publicAddressAccepted") is not True:
        abort(400)
    fields = {}
    for key, limit in {"client": 40, "name": 120, "format": 240, "language": 32, "version": 80,
                       "description": 500, "address": 253}.items():
        value = body.get(key)
        if not isinstance(value, str) or len(value) > limit:
            abort(400)
        fields[key] = value
    if (not fields["client"].strip() or not fields["address"]
            or any(c.isspace() or c in "[]/?#@\\" for c in fields["address"])
            or not fields["format"].strip() or any(c in "\r\n\t" for c in fields["format"])
            or fields["language"] not in LANGUAGES):
        abort(400)
    for key in ("capacity", "players", "port"):
        fields[key] = body.get(key)
        if type(fields[key]) is not int:
            abort(400)
    if not (2 <= fields["capacity"] <= 8 and 1 <= fields["players"] <= fields["capacity"]
            and 1 <= fields["port"] <= 65535):
        abort(400)
    status = body.get("status") if request.method == "PUT" else "open"
    if not isinstance(status, str) or status not in STATUSES:
        abort(400)
    fields["status"] = status
    fields["availableSlots"] = fields["capacity"] - fields["players"]
    fields["updatedAt"] = datetime.now(timezone.utc).isoformat()
    return fields


def digest(token):
    return hashlib.sha256(token.encode("utf-8")).digest()


@app.route(PATH, methods=["GET", "POST", "PUT", "DELETE"])
def rooms_api():
    room_id = request.args.get("id")
    method = request.method
    if (room_id is None) != (method in ("GET", "POST")):
        abort(400)
    fields = announcement() if method in ("POST", "PUT") else None
    with lock:
        now = time.monotonic()
        for expired in [key for key, entry in rooms.items() if entry[2] <= now]:
            del rooms[expired]
        if method == "GET":
            client = request.args.get("client")
            return jsonify(rooms=[entry[0] for entry in rooms.values()
                                  if client is None or entry[0]["client"] == client])
        if method == "POST":
            if len(rooms) >= MAX_ROOMS:
                abort(429)
            room_id = secrets.token_hex(16)
            token = secrets.token_urlsafe(32)
            rooms[room_id] = (dict(fields, id=room_id), digest(token), now + TTL)
            return jsonify(id=room_id, token=token), 201
        entry = rooms.get(room_id)
        scheme, _, token = request.headers.get("Authorization", "").partition(" ")
        if entry is None or scheme.lower() != "bearer" or not hmac.compare_digest(entry[1], digest(token)):
            abort(404)
        if method == "DELETE":
            del rooms[room_id]
            return jsonify(closed=True)
        rooms[room_id] = (dict(fields, id=room_id), entry[1], now + TTL)
        return jsonify(saved=True)
