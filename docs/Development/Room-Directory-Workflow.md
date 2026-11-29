# Forge Room Directory API workflow

[Versión en español](Room-Directory-Workflow.es.md)

## What the directory does

Forge hosts the game on the host's device. If the host chooses to publish, Forge sends a listing to the configured directory. Forge Lobby handles the request in Cloudflare Pages and stores the listing and its expiry in D1. The website and the Forge client read the listings. When a player joins, Forge connects directly to the host's advertised address and port. Publishing and connecting to the game are independent operations.

The host confirms that their player name, address and port will be shared. If the directory is unavailable, they can continue hosting and share the address another way. A listing also gives no guarantee that the advertised address is reachable from another device.

## Using a directory in Forge

On desktop or mobile, choose **Find games in a room directory** from the online lobby or **List game** from the host addresses dialog. Enter the HTTPS base URL (for example, `https://directory.example.org`) or the complete `https://directory.example.org/api/v1/rooms` endpoint. The URL must omit embedded credentials, query parameters, fragments and literal equals signs. An installation starts with an empty setting. Forge remembers each confirmed URL on that device. Confirming an empty field clears it. Cancel leaves the previous URL in place.

The host can edit the suggested description. Players can review a listing’s details before joining. A host confirms that its player name, game address and port will be shared before Forge publishes. Selecting another directory affects subsequent browse and publish operations. An existing listing keeps using the directory that issued its token until hosting ends or the listing expires.

## Method index

For native clients use `https://forge-lobby.pages.dev/api/v1/rooms` or the corresponding endpoint on a compatible directory. Use HTTPS and JSON encoded in UTF-8. Send `Accept: application/json` and include `Content-Type: application/json` for POST and both PATCH operations. Forge Lobby’s native mutations expect no `Origin` header.

| Operation | Request | Input | Auth | Success |
| --- | --- | --- | --- | --- |
| [List rooms](#operation-1) | `GET /api/v1/rooms` | None | — | `200` `{"rooms":[Room,...]}` |
| [Publish a room](#operation-2) | `POST /api/v1/rooms` | Announcement | — | `201` `{"id":"…","token":"…"}` |
| [Read an owned room](#operation-3) | `GET /api/v1/rooms?id=<id>` | Query `id` | Bearer | `200` `{"room":Room}` |
| [Update a room](#operation-4) | `PATCH /api/v1/rooms?id=<id>` | Query `id` and full announcement with `status` | Bearer | `200` `{"saved":true}` |
| [Refresh an owned room](#operation-5) | `PATCH /api/v1/rooms?id=<id>` | Query `id` and `{"keepAlive":true}` | Bearer | `200` `{"active":true}` |
| [Close a room](#operation-6) | `DELETE /api/v1/rooms?id=<id>` | Query `id` | Bearer | `200` `{"closed":true}` |
| [Suggest a connection address](#operation-7) | `GET /api/connection` | None | — | `200` `{"address":"192.0.2.10"}` |

## Room ID and management token

The ID is public. After POST, put it in the query parameter `id` on owned-room requests. URL-encode it when composing the query. The token is secret and belongs in the `Authorization: Bearer <token>` header. Save both values with the directory URL, especially if your client can switch directories. Never store the token in a public listing or include it in a URL, screenshot or log. Forge Lobby produces lowercase UUIDs and 64-character lowercase hexadecimal tokens. Treat both values as opaque when writing a client for other directories.

## Announcement input

This table applies to POST and the full PATCH. For heartbeat PATCH, the JSON is just `{"keepAlive":true}`.

| Field | JSON type | POST / PATCH | Meaning and constraints |
| --- | --- | --- | --- |
| `name` | `string` | optional / required | Host player name, up to 120 characters. Create default: `Sala sin nombre`. |
| `format` | `string` | required / required | Exact Forge format, up to 240 characters, non-blank and without tabs or line breaks. Example: `Pioneer` or `Commander + Planechase`. |
| `language` | `string` | required / required | One of `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán`, `Otro`. |
| `capacity` | `integer` | required / required | Total seats, 2–16 in Forge Lobby. |
| `players` | `integer` | optional / optional | Occupied seats including the host, 1–`capacity`. Defaults to 1 on POST. Omission on PATCH keeps the previous value. |
| `address` | `string` | required / required | Hostname, IPv4 or IPv6 literal, up to 253 characters. Provide the address alone, without brackets, scheme, port or path. |
| `port` | `integer` | optional / required | Forge TCP port, 1–65535. Create default: 36743. |
| `version` | `string` | optional / required | Forge version, up to 80 characters. Create default: `Sin indicar`. |
| `description` | `string` | optional / required | Additional information, up to 240 characters. Create default: empty string. |
| `publicAddressAccepted` | `boolean` | required / — | Must be `true` on POST, after the host confirms publication. |
| `status` | `string` | — / required | POST assigns `open`. Full PATCH accepts `open`, `full` or `started`. |

## Room output

GET returns these fields in each Room object. The token is returned only by native POST.

| Field | JSON type | Meaning |
| --- | --- | --- |
| `id` | `string` | Public listing identifier. |
| `name` | `string` | Host player name, up to 120 characters. |
| `format` | `string` | Exact Forge format, up to 240 characters, non-blank and without tabs or line breaks. Example: `Pioneer` or `Commander + Planechase`. |
| `language` | `string` | One of `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán`, `Otro`. |
| `capacity` | `integer` | Total seats, 2–16 in Forge Lobby. |
| `players` | `integer` | Occupied seats including the host, 1–`capacity`. |
| `address` | `string` | Hostname, IPv4 or IPv6 literal, up to 253 characters. Provide the address alone, without brackets, scheme, port or path. |
| `port` | `integer` | Forge TCP port, 1–65535. |
| `version` | `string` | Forge version, up to 80 characters. |
| `description` | `string` | Additional information, up to 240 characters. |
| `status` | `string` | `open`, `full` or `started`. |
| `availableSlots` | `integer` | Free seats, calculated as `capacity - players`. |
| `updatedAt` | `string` | Server timestamp in ISO 8601 UTC. |

## Requests and responses

Run write examples against your own test instance. Set `TEST_BASE` to its base URL, `ROOMS_URL="$TEST_BASE/api/v1/rooms"` and create the JSON files shown below. The example addresses are reserved for documentation.

<a name="operation-1"></a>

### 1. List rooms

`GET /api/v1/rooms`. No token. Returns up to 100 active rooms ordered by most recent update. An empty result is `{"rooms":[]}`. There is no pagination or server-side format filter. The Forge room picker shows active listings and enables joining only when `status == "open"` and `availableSlots > 0`. The Room output table describes each field.

```sh
curl -fsS "$ROOMS_URL"
```

**HTTP 200**

```json
{"rooms":[
    {
      "id":"c872faf4-1ce0-4e91-9d3d-ff9de0934262",
      "name":"Viti", "format":"Pioneer", "language":"Español",
      "capacity":4, "players":1, "availableSlots":3,
      "address":"192.0.2.10", "port":36743, "version":"2.0.17-SNAPSHOT",
      "description":"", "status":"open", "updatedAt":"2026-11-29T12:00:00.000Z"
    }
]}
```

<a name="operation-2"></a>

### 2. Publish a room

`POST /api/v1/rooms`. No token. Creates a new listing with status `open`. Send the announcement fields from the input table. Keep the returned ID and token together with the directory URL. A second POST creates a second listing.

Save as `room.json`.

```json
{
  "name":"Viti", "format":"Pioneer", "language":"Español",
  "capacity":4, "players":1, "address":"192.0.2.10", "port":36743,
  "version":"2.0.17-SNAPSHOT", "description":"", "publicAddressAccepted":true
}
```

```sh
curl -fsS "$ROOMS_URL" -H 'Content-Type: application/json' --data-binary @room.json -o response.json
```

**HTTP 201**

```json
{"id":"c872faf4-1ce0-4e91-9d3d-ff9de0934262","token":"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"}
```

Use the values from your actual response. This token is an example. Set `ROOM_URL` once and reuse it for operations 3–6.

```sh
ROOM_ID=$(jq -er '.id' response.json)
ROOM_TOKEN=$(jq -er '.token' response.json)
ROOM_URL="$ROOMS_URL?id=$ROOM_ID"
```

The commands extract the ID and token using `jq`. For a client implementation, parse the POST response as JSON and store both strings. Forge Lobby UUIDs are already URL-safe. For a generic directory, URL-encode the ID using your HTTP library.

<a name="operation-3"></a>

### 3. Read an owned room

`GET /api/v1/rooms?id=<id>`. Bearer token required. Returns the current Room object, including the server timestamp and free seats. A valid token for a different room receives `404`.

```sh
curl -fsS "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN"
```

**HTTP 200**

```json
{"room":
    {
      "id":"c872faf4-1ce0-4e91-9d3d-ff9de0934262",
      "name":"Viti", "format":"Pioneer", "language":"Español",
      "capacity":4, "players":1, "availableSlots":3,
      "address":"192.0.2.10", "port":36743, "version":"2.0.17-SNAPSHOT",
      "description":"", "status":"open", "updatedAt":"2026-11-29T12:00:00.000Z"
    }
}
```

<a name="operation-4"></a>

### 4. Update a room

`PATCH /api/v1/rooms?id=<id>`. Bearer token required. Send the full announcement, with `status` set to `open`, `full` or `started`. Only `players` can be omitted. Omission preserves its current value, which must fit within the new capacity. A successful update refreshes expiry.

Save as `room-update.json`. The second player reduces `availableSlots` from 3 to 2.

```json
{
  "name":"Viti", "format":"Pioneer", "language":"Español",
  "capacity":4, "players":2, "address":"192.0.2.10", "port":36743,
  "version":"2.0.17-SNAPSHOT", "description":"", "status":"open"
}
```

```sh
curl -fsS -X PATCH "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' --data-binary @room-update.json
```

**HTTP 200**

```json
{"saved":true}
```

<a name="operation-5"></a>

### 5. Refresh an owned room

`PATCH /api/v1/rooms?id=<id>`. Bearer token required. Refreshes expiry without changing the announcement fields. If the room was refreshed less than 60 seconds ago, Forge Lobby can return `active: true` without writing a new timestamp. The Forge client normally uses the full update.

```sh
curl -fsS -X PATCH "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' -d '{"keepAlive":true}'
```

**HTTP 200**

```json
{"active":true}
```

<a name="operation-6"></a>

### 6. Close a room

`DELETE /api/v1/rooms?id=<id>`. Bearer token required. Removes the listing immediately from the active set. A later DELETE or PATCH for that ID can return `404`. Publish again to obtain a new ID and token.

```sh
curl -fsS -X DELETE "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN"
```

**HTTP 200**

```json
{"closed":true}
```

<a name="operation-7"></a>

### 7. Suggest a connection address

`GET /api/connection`. No token. The Forge Lobby website uses this optional helper to suggest the caller’s observed IP. The value is a string or `null`. It conveys no information about whether the game port is reachable.

```sh
curl -fsS "$TEST_BASE/api/connection"
```

**HTTP 200**

```json
{"address":"192.0.2.10"}
```

## Timing and room lifecycle

Forge sends a full PATCH when format, capacity, player count or status changes, and about every 60 seconds while hosting. Forge Lobby expires waiting or full rooms after 30 minutes without activity and started rooms after 10 minutes. Closing the host triggers DELETE. A restarted client that has lost its token must publish again or let the old listing expire. The management token stays with the directory that issued it, even if the user changes the configured URL.

## Troubleshooting

| Response or symptom | What to check |
| --- | --- |
| `400` | Check the UUID query parameter, JSON fields, seat counts and publication consent. The query must contain exactly one `id` for room operations. |
| `401` | The native ownership header is missing or malformed. Send `Authorization: Bearer <token>` from that room’s creation response. |
| `403` | A native write included `Origin`, a web write used another origin, or Forge Lobby could not identify the publisher’s connection. |
| `404` | The room was closed, expired, does not exist, or the token belongs to another room. |
| `405` | Use a method in the response’s `Allow` header. |
| `413` | The JSON body exceeds the Forge Lobby limit of 4 KiB. |
| `415` | Send `Content-Type: application/json` for POST and PATCH. |
| `429` | Wait for the `Retry-After` interval if provided. Avoid retrying a POST blindly if the response was lost, since it can create a duplicate listing. |
| `503` or timeout | The directory may be temporarily unavailable. A game that is already hosted continues to use Forge's direct connection. |
| A room is visible but joining fails | Check the advertised address and port, whether the client can reach them, and the Forge versions on both devices. |

Forge Lobby errors use `{"error":"message"}`. Branch on the HTTP status, since the message is display text. The service limits requests per IP and allows up to ten new listings per IP per hour. The public listing can be cached briefly.

## Browser routes and compatible servers

The Forge Lobby website uses same-origin `/api/rooms`. Browser writes send the matching `Origin` header. POST returns `{"id":"…"}` and a secure ownership cookie, which the browser sends for later management calls. An active browser list returns `{"enabled":true,"rooms":[...],"ownedIds":[...]}`. With no directory database configured it returns `{"enabled":false}`. On browser POST, include `name`, `version`, `description` and `port` explicitly. Owned GET, PATCH and DELETE have the same success bodies as the native route. Integrations outside the website use the versioned native route. The password-protected administration panel is internal. To implement an alternative directory, see the setup instructions below and use the method index to identify the supported requests. The reference server implements the core Forge calls (list, publish, full update and close). Owned GET, heartbeat PATCH and the connection helper are Forge Lobby extensions.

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
