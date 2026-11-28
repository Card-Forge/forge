# Forge Room Directory API v1

[Versión en español](Room-Directory-API.es.md) · [Functional workflow and examples](Room-Directory-Workflow.md)

A room directory stores listings. The Forge host opens its normal multiplayer listener, and a joining client connects directly to the advertised address and port. The directory has no role in game traffic, NAT traversal or port forwarding.

## Using a directory in Forge

On desktop or mobile, choose **Find games in a room directory** from the online lobby or **Publish to a room directory** from the host addresses dialog. Enter the HTTPS base URL (for example, `https://directory.example.org`) or the complete `https://directory.example.org/api/v1/rooms` endpoint. The URL must omit embedded credentials, query parameters, fragments and literal equals signs. An installation starts with an empty setting. Forge remembers each confirmed URL on that device. Confirming an empty field clears it. Cancel leaves the previous URL in place.

A host confirms that its player name, game address and port will be shared before Forge publishes. Selecting another directory affects subsequent browse and publish operations. An existing listing keeps using the directory that issued its token until hosting ends or the listing expires.

## HTTP contract

Serve UTF-8 JSON over HTTPS at `/api/v1/rooms` relative to the configured base URL. Serve the endpoint directly without a redirect. Clients send `Accept: application/json` and use `Content-Type: application/json` for request bodies.

| Request | Body | Successful response |
| --- | --- | --- |
| `GET /api/v1/rooms` | None | `200 {"rooms": [...]}`, or `{"rooms":[]}` when empty |
| `POST /api/v1/rooms` | Announcement | `201 {"id":"opaque-room-id","token":"opaque-owner-token"}` |
| `PATCH /api/v1/rooms?id=...` | Full announcement plus `status` | `200` |
| `DELETE /api/v1/rooms?id=...` | None | `200` |

PATCH and DELETE use `Authorization: Bearer <token>`. A token must authorize only the associated room. Generate it unpredictably and never expose it in list responses or logs. IDs and tokens are opaque strings and the client URL-encodes the ID. Use appropriate non-2xx codes for errors, for example 400 for malformed data, 404 for a missing or inaccessible room and 429 for service limits. The client requires the exact successful HTTP statuses in the table.

Example announcement:

```json
{
  "name": "Viti",
  "format": "Commander",
  "language": "Inglés",
  "capacity": 4,
  "players": 1,
  "address": "game.example.org",
  "port": 36743,
  "version": "2.0.17-SNAPSHOT",
  "description": "",
  "publicAddressAccepted": true
}
```

- `capacity` is total configured seats and `players` is occupied seats, including the host. Enforce `1 <= players <= capacity` and a valid TCP port. Forge sends the address as a hostname or an IP literal without brackets or a port. Keep the address as listing data and never connect to it from the directory server.
- `format` is the Forge format name, such as `Pioneer`, optionally followed by lobby variants, such as `Commander + Planechase`. Accept non-empty names up to 240 characters so that custom formats and new formats can be listed. Language values are `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán` and `Otro`.
- POST creates an `open` listing. PATCH sends `open`, `full` or `started`. Forge sends a PATCH when room state changes and refreshes it about every 60 seconds while hosting. Expire stale listings after several missed refreshes and remove them from GET. DELETE removes the listing when Forge stops hosting.
- A public list entry includes `name`, `format`, `language`, `address`, `port`, `version`, `status` and integer `availableSlots` (`capacity - players`). A directory can additionally return `id`, `capacity`, `players`, `description` and `updatedAt`. Forge only offers open listings with available seats. Never include the ownership token or the stored token hash in a list entry.

## Run a directory for your group

This repository includes a [small Python example](examples/room_directory.py). It stores listings in memory, expires them after five minutes, and limits the number of active rooms. Run one process and expect listings to disappear on restart. The example permits browsing and publishing by anyone who can reach it, so place it on a trusted network or behind a VPN for a private group.

From the repository root, on a machine with Python 3:

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install 'Flask>=3.1,<4' 'waitress>=3,<4'
cd docs/Development/examples
waitress-serve --listen=127.0.0.1:8080 room_directory:app
```

Expose it through an HTTPS reverse proxy with a certificate trusted by the Forge devices. For example, point your DNS at the proxy and use this Caddy configuration with your hostname:

```caddyfile
directory.example.org {
    reverse_proxy 127.0.0.1:8080
}
```

Check that `curl -f https://directory.example.org/api/v1/rooms` returns `{"rooms":[]}` on a fresh instance. Configure both Forge devices with that URL's base, publish a room on one, and find it on the other. Change the slot count and check that the listing updates. Stop hosting and check that it disappears. The joining player still needs network access to the Forge host's game port.

For a public installation, add rate limits and abuse controls appropriate to your audience. Use shared storage and atomic ownership checks if running more than one process or instance.
