# Forge room directory API

A directory publishes listings for games that players host in Forge. After a player selects a game, Forge connects directly to the advertised host and port. Use **Join a Game → Public lobby** to browse and **Publish game** to list a hosted game. Players choose the HTTPS directory URL. Forge remembers a confirmed URL on the device.

## Operations

The URL may be the directory base (such as `https://directory.example.org`) or its full `/api/v1/rooms` endpoint. Omit credentials, query parameters and fragments from the configured URL. The examples use `ROOMS_URL` to refer to that endpoint.

| Purpose | Method and path | Request | Success |
| --- | --- | --- | --- |
| Browse | `GET /api/v1/rooms?client=forge` | No body or token | `200` with `{"rooms":[...]}` |
| Publish | `POST /api/v1/rooms` | Announcement JSON | `201` with `{"id":"…","token":"…"}` |
| Update or refresh | `PUT /api/v1/rooms?id=<id>` | Bearer token and full announcement with `status` | `200` with `{"saved":true}` |
| Close | `DELETE /api/v1/rooms?id=<id>` | Bearer token | `200` with `{"closed":true}` |

Send JSON as UTF-8, with `Content-Type: application/json` on writes. The ID identifies the listing. The token authorizes its updates and removal. Keep the token private and send it as `Authorization: Bearer <token>`. Treat both values as opaque. Keep the issuing URL with the ID and token so a change in preferences only affects future listings.

## Announcement fields

| Field | Type | Meaning |
| --- | --- | --- |
| `client` | string | Forge sends `forge` on publish and update. The value identifies the game client. |
| `name` | string | Host's Forge player name. |
| `format` | string | Forge format identifier, such as `commander` or `commander+planechase`. |
| `language` | string | Language code, such as `en`, `es`, `pt`, `fr`, `de` or `und` for unspecified. |
| `capacity` | integer | Total number of seats. |
| `players` | integer | Occupied seats, including the host. |
| `address` | string | Hostname, IPv4 or IPv6 literal, without brackets, scheme, path or port. |
| `port` | integer | Game connection port, from 1 through 65535. |
| `version` | string | Forge build version. |
| `description` | string | Optional description text. Forge sends an empty string when omitted. |
| `publicAddressAccepted` | boolean | Forge sends `true` after the host confirms sharing their name, address and port. |
| `status` | string | On update, one of `open`, `full` or `started`. The initial listing is open. |

Forge sends a full update after a relevant lobby change and about once per minute while hosting. An update should extend the listing's lifetime. The directory decides the expiry interval. Forge attempts to remove the listing when the server stops. Directory expiry also cleans up listings when a host loses connectivity.

A legacy directory may return `405 Method Not Allowed` for PUT. Forge then sends a full PATCH using display format names such as `Commander` and legacy language values such as `Inglés`. Forge also retries a rejected publication with the legacy values when the initial POST returns `400`. A new directory can implement the PUT path and accept the format and language identifiers above.

## Examples

Save this announcement as `room.json`. The address is reserved for documentation.

```json
{
  "client": "forge",
  "name": "Player One",
  "format": "commander",
  "language": "en",
  "capacity": 4,
  "players": 1,
  "address": "192.0.2.10",
  "port": 36743,
  "version": "2.0.17",
  "description": "Commander with preconstructed decks",
  "publicAddressAccepted": true
}
```

```sh
ROOMS_URL='https://directory.example.org/api/v1/rooms'
curl -fsS "$ROOMS_URL" -H 'Content-Type: application/json' --data-binary @room.json
```

A successful POST returns an ID and token, for example `{"id":"example-id","token":"example-token"}`. For an update, use the original announcement with the current `players`, `capacity`, `format` and a `status` field, and save it as `room-update.json`. Obtain `ROOM_ID` and `ROOM_TOKEN` from the creation response. The examples assume a URL-safe ID. Clients should URL-encode an opaque ID when building the query.

```sh
curl -fsS "$ROOMS_URL?client=forge"
curl -fsS -X PUT "$ROOMS_URL?id=$ROOM_ID" \
  -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' \
  --data-binary @room-update.json
curl -fsS -X DELETE "$ROOMS_URL?id=$ROOM_ID" -H "Authorization: Bearer $ROOM_TOKEN"
```

A list response contains a `rooms` array. Each entry uses the public announcement fields plus `status`, `availableSlots` and, when provided, the server's `updatedAt` timestamp in ISO 8601. `id` may also be included. Keep `port` and `availableSlots` as JSON integers. Forge uses `address` and `port` to connect and enables joining for an open room with available seats.

```json
{
  "rooms": [
    {
      "id": "example-id",
      "client": "forge",
      "name": "Player One",
      "format": "commander",
      "language": "en",
      "capacity": 4,
      "players": 1,
      "availableSlots": 3,
      "address": "192.0.2.10",
      "port": 36743,
      "version": "2.0.17",
      "description": "Commander with preconstructed decks",
      "status": "open",
      "updatedAt": "2026-11-29T16:00:00Z"
    }
  ]
}
```

Return a suitable HTTP status for invalid input, an invalid token, an expired listing or a temporary failure. Keep error bodies small. Forge limits the size of responses.

## Client compatibility and lobby selection

Use the same client identifier in POST, updates, and list entries for a room. The service can filter results by the `client` query parameter. Forge ignores entries explicitly tagged for a different client and accepts untagged entries from older Forge-only directories. The identifier is discovery metadata. Direct game connections still use the host's multiplayer protocol.

Users can also select a directory from the [public lobby catalog](Public-Lobby-Catalog-API.md) when browsing or publishing. They may enter any compatible HTTPS directory URL manually.

## Run a directory for your group

The [Python example](examples/room_directory.py) implements the legacy PATCH path and stores listings in memory. It runs in one process and expires listings after five minutes. Use it with a trusted group. To test it, run:

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install 'Flask>=3.1,<4' 'waitress>=3,<4'
cd docs/Development/examples
waitress-serve --listen=127.0.0.1:8080 room_directory:app
```

Serve the example behind an HTTPS reverse proxy with a certificate trusted by Forge devices. For example, with Caddy:

```caddyfile
directory.example.org {
    reverse_proxy 127.0.0.1:8080
}
```

Configure the same directory URL on two Forge devices. Publish from one, find it on the other, change the occupied seat count and check that it updates. Close hosting and check that the listing disappears. For public deployment, add rate limits and shared persistence as appropriate.
