# Forge Room Directory API workflow

[Versión en español](Room-Directory-Workflow.es.md) · [API v1 contract and setup](Room-Directory-API.md)

## What the directory does

Forge hosts the game on the host's device. If the host chooses to publish, Forge sends a listing to the configured directory. Forge Lobby handles the request in Cloudflare Pages and stores the listing and its expiry in D1. The website and the Forge client read the listings. When a player joins, Forge connects directly to the host's advertised address and port. Publishing and connecting to the game are independent operations.

The host confirms that their player name, address and port will be shared. If the directory is unavailable, they can continue hosting and share the address another way. A listing also gives no guarantee that the advertised address is reachable from another device.

## Room lifecycle

| Step | Request | What happens |
| --- | --- | --- |
| Publish | `POST /api/v1/rooms` | The directory creates an open listing and returns a room ID and management token with HTTP 201. |
| Browse | `GET /api/v1/rooms` | Returns `{"rooms":[...]}` with HTTP 200. Forge offers open rooms with free seats in its room picker. |
| Synchronize | `PATCH /api/v1/rooms?id=...` | Forge sends the complete announcement and its status, using the token. The directory returns HTTP 200 and renews the listing. |
| Close | `DELETE /api/v1/rooms?id=...` | When hosting stops, Forge removes the listing using the same token. The directory returns HTTP 200. |
| Expire | No client request | If Forge exits unexpectedly or loses connectivity, the directory stops showing the listing after its expiry period. |

`open` means the host is looking for players. `full` means all seats are occupied. `started` means a game is in progress. Forge sends a PATCH when the format, seat count, player count or status changes. It also refreshes the listing about every 60 seconds even when nothing changes. In Forge Lobby, `open` and `full` listings expire after 30 minutes of inactivity and `started` listings after 10 minutes. Other directory instances can set their own expiry periods.

The ID identifies the listing. The token authorizes changes to that listing and is sent in `Authorization: Bearer <token>` when updating or closing it. Keep the token out of URLs, screenshots and logs. If you change directories in Forge, an existing listing continues to use the directory that issued its token.

## Worked example

Set `ROOMS_URL` to the complete endpoint of **your test instance**, including `/api/v1/rooms`. For read-only queries, the Forge Lobby endpoint is `https://forge-lobby.pages.dev/api/v1/rooms`.

### 1. Publish a four-seat Pioneer room

Save this JSON as `room.json` and send it with `POST` and `Content-Type: application/json`. The value of `name` is the host's player name in Forge.

```json
{
  "name": "Viti",
  "format": "Pioneer",
  "language": "Español",
  "capacity": 4,
  "players": 1,
  "address": "192.0.2.10",
  "port": 36743,
  "version": "2.0.17-SNAPSHOT",
  "description": "",
  "publicAddressAccepted": true
}
```

```sh
curl -fsS -X POST "$ROOMS_URL" -H 'Content-Type: application/json' --data-binary @room.json
```

The directory responds with `201 Created` and `{"id":"…","token":"…"}`. Use the actual values in `ROOM_ID` and `ROOM_TOKEN` for the remaining steps. The example IP is reserved for documentation. To play, use an address the other players can reach.

### 2. Browse and join

```sh
curl -fsS "$ROOMS_URL"
```

The `rooms` array includes **Viti**'s listing with `format: "Pioneer"`, `status: "open"` and `availableSlots: 3`. The token is returned when publishing. The public listing contains the connection details. Forge uses `address` and `port` to open its usual multiplayer connection.

### 3. Update and remove

When another player joins, keep the other fields from `room.json`, set `players` to `2` and add `"status": "open"`. Save the complete JSON as `room-update.json`. The next listing will show two free seats.

```sh
curl -fsS -X PATCH "$ROOMS_URL?id=$ROOM_ID" \
  -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' \
  --data-binary @room-update.json
curl -fsS -X DELETE "$ROOMS_URL?id=$ROOM_ID" -H "Authorization: Bearer $ROOM_TOKEN"
```

Forge Lobby returns `{"saved":true}` and `{"closed":true}`, respectively. After DELETE, the room disappears from the listing. A late PATCH cannot restore an expired listing. The host can publish it again.

## Troubleshooting

| Response or symptom | What to check |
| --- | --- |
| `400`, `413` or `415` | Check the JSON, consent, required fields and `Content-Type: application/json`. Forge Lobby limits request bodies to 4 KiB. |
| `401`, `403` or `404` | Check the directory URL, room ID and token. Forge Lobby's native write requests omit the `Origin` header. An expired or closed listing can also return `404`. |
| `429` | Wait for the `Retry-After` interval if provided. Avoid retrying a POST blindly if the response was lost, since it can create a duplicate listing. |
| `503` or timeout | The directory may be temporarily unavailable. A game that is already hosted continues to use Forge's direct connection. |
| A room is visible but joining fails | Check the advertised address and port, whether the client can reach them, and the Forge versions on both devices. |

Forge Lobby also provides `GET /api/v1/rooms?id=...` to read an owned listing and a PATCH with `{"keepAlive":true}` to refresh it. Both require the token. The Forge client uses public listing and full PATCH requests, so compatible directories can implement the workflow shown here.
