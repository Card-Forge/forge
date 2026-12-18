# Public lobby API

A public lobby is an HTTPS service that lists games hosted in Forge. Forge publishes the host's game, updates it while hosting and closes it when hosting stops. Players who browse see the open games, and joining one connects directly to the host. The API calls each listed game a room. The player-facing steps are in [Network Play](../Network-Play.md#public-lobbies).

## Set up a lobby

1. Run the example server, [`forge-gui/tools/public_lobby.py`](https://github.com/Card-Forge/forge/blob/master/forge-gui/tools/public_lobby.py), or any service that implements the API below. The example keeps rooms in memory, expires them after five minutes and runs as one process, so it suits a trusted group.

   ```sh
   python3 -m venv .venv
   . .venv/bin/activate
   python -m pip install 'Flask>=3.1,<4' 'waitress>=3,<4'
   cd forge-gui/tools
   waitress-serve --listen=127.0.0.1:8080 public_lobby:app
   ```

2. Serve it over HTTPS, because Forge accepts only HTTPS lobby URLs. Use a certificate that Forge devices trust. For example, with Caddy as a reverse proxy:

   ```caddyfile
   lobby.example.org {
       reverse_proxy 127.0.0.1:8080
   }
   ```

3. Give players the base URL, here `https://lobby.example.org`. Hosts enter it when they publish a game, and other players enter it when they browse.

For public use, add rate limits and shared storage.

## API

Forge appends `/api/v1/rooms` to the lobby's base URL. All bodies are UTF-8 JSON.

### Publish

```
POST https://lobby.example.org/api/v1/rooms
Content-Type: application/json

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

`201 Created`

```json
{ "id": "6f1c…", "token": "a3b9…" }
```

The `id` and `token` are opaque. The token authorizes updates and closing.

### Update

Forge sends the full room with a `status` shortly after the lobby changes, and once a minute while hosting. Each update should extend the room's lifetime. The lobby decides when an idle room expires, which removes rooms whose host lost connection.

```
PUT https://lobby.example.org/api/v1/rooms?id=6f1c…
Authorization: Bearer a3b9…
Content-Type: application/json

{ "client": "forge", ...same fields..., "players": 3, "status": "open" }
```

`200 OK`

```json
{ "saved": true }
```

### Close

```
DELETE https://lobby.example.org/api/v1/rooms?id=6f1c…
Authorization: Bearer a3b9…
```

`200 OK`

```json
{ "closed": true }
```

### List

```
GET https://lobby.example.org/api/v1/rooms?client=forge
```

`200 OK`

```json
{
  "rooms": [
    {
      "id": "6f1c…",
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

Forge offers **Join** for a room whose `status` is `open` and whose `availableSlots` is above 0. It skips rooms whose `client` names a different client. `id`, `client` and `updatedAt` are optional in this response.

### Hosted games (optional proposal)

Forge does not use this extension yet. The [hosted-games proposal](https://github.com/Card-Forge/forge/pull/13115#issuecomment-7293884435) lets a lobby create a game on a server that a Forge client can join.

In the proposed browser flow, a lobby advertises support by adding a top-level `"lobby": { "name": "Example Lobby", "createUrl": "https://lobby.example.org/forge" }` to its [List](#list) response. The name is optional. The client opens the HTTPS `createUrl` with an opaque URL-safe code in the `forgeRequest` query parameter so the player can set up the game there. It then polls `GET /api/v1/rooms/hosted?request=<code>`.

- `202` with `{ "status": "pending" }` while the game starts.
- `200` with `{ "status": "ready", "name": "…", "address": "…", "port": 36751 }` once it accepts players. The address and port follow the room-listing rules.
- `404` if no game is associated with that code.

The client flow will be reviewed separately. Lobbies can implement the room directory API below without implementing hosted games.

### Field values

- `format` is a lowercase identifier, with variants joined by `+`, such as `commander+planechase`.
- `language` is `en`, `es`, `pt`, `fr`, `de`, `it`, `ja`, `ko`, `ru`, `zh`, or `und` for unspecified.
- `address` is a hostname or IP address, with no brackets, scheme, path or port.
- `status` is `open`, `full` or `started`. A new room is `open`.
- `publicAddressAccepted` is `true` once the host confirms sharing their name, address and port.

Use any suitable HTTP status for errors. Forge rejects responses over 512 KB and does not follow redirects.
