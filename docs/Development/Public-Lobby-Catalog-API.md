# Public lobby catalog API

The catalog returns named directory URLs. Selecting an entry fills in its URL, which the player can edit before searching or publishing. Forge calls the selected directory's [room API](Room-Directory-Workflow.md) for room listings. It does not send room data to the catalog to find a directory. Manual URL entry is available if the catalog is empty or unavailable.

## Read operations

The Forge test branch reads the catalog at `https://forge-lobby.pages.dev/api/v1/lobbies`. Requests use HTTPS. Read operations are public and require no credentials.

| Purpose | Request | Success response |
| --- | --- | --- |
| List registered directories | `GET /api/v1/lobbies` | `200`, `{"lobbies":[Lobby,...]}`, sorted by name |
| Get one directory | `GET /api/v1/lobbies?id=<id>` | `200`, `{"lobby":Lobby}` |

A `Lobby` has three string fields. `id` is the catalog entry's UUID, `name` is its display label, and `url` is its HTTPS base URL. An empty catalog returns `{"lobbies":[]}`.

```json
{
  "lobbies": [
    {
      "id": "ced4c092-0830-4d8c-8aae-687342beec87",
      "name": "Forge Lobby",
      "url": "https://forge-lobby.pages.dev"
    }
  ]
}
```

Forge uses the name and URL from the list. The selected URL resolves to `/api/v1/rooms`, relative to that base URL, for subsequent room operations.

## Manage entries

The Forge Lobby catalog service exposes these administrative operations. The Forge game client only performs the list request.

| Purpose | Request | Body | Success response |
| --- | --- | --- | --- |
| Add | `POST /api/v1/lobbies` | `name` and `url` | `201`, `{"lobby":Lobby}` |
| Edit | `PUT /api/v1/lobbies?id=<id>` or `PATCH /api/v1/lobbies?id=<id>` | Both `name` and `url` | `200`, `{"lobby":Lobby}` |
| Delete | `DELETE /api/v1/lobbies?id=<id>` | None | `200`, `{"deleted":true}` |

Admin requests use HTTP Basic authentication over HTTPS, with username `forge` and the service's private panel password. Use `Content-Type: application/json` for POST, PUT and PATCH. The maximum JSON body is 4096 bytes.

- `name` is 1–120 characters after trimming, with no control characters.
- `url` is an HTTPS URL of up to 512 characters. Omit credentials, literal equals signs, queries and fragments. The service normalizes trailing slashes and strips a final `/api/v1/rooms` suffix. The stored URL is unique.
- The server creates the `id` on POST. Use that ID to get, update or delete the registration. Updating or deleting an entry affects future catalog selections.

Examples against a test instance. With `--user forge`, curl prompts for the password. Set `LOBBY_ID` to the ID returned by POST.

```sh
CATALOG_URL='https://catalog.example.org/api/v1/lobbies'
curl -fsS "$CATALOG_URL"
curl -fsS --user forge -H 'Content-Type: application/json' \
  --data '{"name":"Local club","url":"https://directory.example.org"}' "$CATALOG_URL"
curl -fsS "$CATALOG_URL?id=$LOBBY_ID"
curl -fsS --user forge -X PUT -H 'Content-Type: application/json' \
  --data '{"name":"Friday club","url":"https://directory.example.org"}' "$CATALOG_URL?id=$LOBBY_ID"
curl -fsS --user forge -X DELETE "$CATALOG_URL?id=$LOBBY_ID"
```

Errors return `{"error":"message"}`. The service returns `400` for invalid data or an invalid or repeated ID, `401` for missing or invalid credentials, `403` for a foreign browser origin on a write, `404` if the entry does not exist, `405` for an unsupported method, `409` for a duplicate URL, `415` for the wrong content type, and `503` when storage or administration is unavailable.
