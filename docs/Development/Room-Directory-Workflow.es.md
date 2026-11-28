# Guía funcional de la API del directorio de salas de Forge

[Read in English](Room-Directory-Workflow.md) · [Contrato e instalación de la API v1](Room-Directory-API.es.md)

## Qué hace el directorio

Forge aloja la partida en el dispositivo del anfitrión. Si el anfitrión elige publicarla, Forge envía un anuncio al directorio configurado. Forge Lobby procesa ese anuncio en Cloudflare Pages y guarda sus datos y su caducidad en D1. La web y la aplicación consultan el listado. Al unirse, Forge se conecta directamente a la dirección y al puerto del anfitrión. La publicación y la conexión a la partida son operaciones independientes.

El anfitrión confirma que comparte su nombre de jugador, la dirección y el puerto. Si el directorio falla, puede seguir alojando y compartir la dirección por otro medio. El listado tampoco confirma que la dirección sea accesible desde otro dispositivo.

## Ciclo de una sala

| Paso | Petición | Qué ocurre |
| --- | --- | --- |
| Publicar | `POST /api/v1/rooms` | El directorio crea un anuncio abierto y devuelve un ID y un token de gestión con HTTP 201. |
| Buscar | `GET /api/v1/rooms` | Devuelve `{"rooms":[...]}` con HTTP 200. Forge ofrece para unirse las salas abiertas con plazas libres. |
| Sincronizar | `PATCH /api/v1/rooms?id=...` | Forge envía el anuncio completo con su estado, usando el token. El directorio devuelve HTTP 200 y renueva su vigencia. |
| Cerrar | `DELETE /api/v1/rooms?id=...` | Al dejar de alojar, Forge retira el anuncio con el mismo token. El directorio devuelve HTTP 200. |
| Caducar | Sin petición del cliente | Si Forge se cierra de golpe o pierde la red, el directorio deja de mostrar el anuncio tras su periodo de vigencia. |

`open` indica que se buscan jugadores. `full` indica que ya no hay plazas libres. `started` indica que la partida está en curso. Forge envía un PATCH cuando cambia el formato, el número de plazas, los jugadores actuales o el estado. También refresca el anuncio aproximadamente cada 60 segundos aunque nada cambie. En Forge Lobby, `open` y `full` caducan tras 30 minutos sin actividad y `started` tras 10 minutos. Otras instancias pueden definir sus propios plazos.

El ID identifica el anuncio. El token autoriza cambios en ese anuncio y viaja en `Authorization: Bearer <token>` al actualizarlo o cerrarlo. Guarda el token fuera de URLs, capturas y registros. Si cambias de directorio en Forge, una sala ya publicada sigue usando el directorio que emitió su token.

## Ejemplo funcional

En los ejemplos, configura `ROOMS_URL` como la URL completa de **tu instancia de pruebas**, incluida la ruta `/api/v1/rooms`. Para consultas de solo lectura, el endpoint de Forge Lobby es `https://forge-lobby.pages.dev/api/v1/rooms`.

### 1. Publicar cuatro plazas de Pioneer

Guarda este JSON como `room.json` y envíalo con `POST` y `Content-Type: application/json`. El valor de `name` es el nombre de jugador que usa el anfitrión en Forge.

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

El directorio devuelve `201 Created` con `{"id":"…","token":"…"}`. Usa esos valores reales en `ROOM_ID` y `ROOM_TOKEN` para los siguientes pasos. La IP del ejemplo está reservada para documentación. Para jugar, usa la dirección real que puedan alcanzar los invitados.

### 2. Consultar y unirse

```sh
curl -fsS "$ROOMS_URL"
```

En `rooms` aparece la sala de **Viti**, con `format: "Pioneer"`, `status: "open"` y `availableSlots: 3`. El token se entrega al publicar. El listado público contiene la información de conexión. Forge utiliza `address` y `port` para iniciar su conexión multijugador habitual.

### 3. Actualizar y retirar

Si entra un invitado, conserva los demás campos de `room.json`, cambia `players` a `2` y añade `"status": "open"`. Guarda ese JSON completo en `room-update.json`. El siguiente listado mostrará dos plazas libres.

```sh
curl -fsS -X PATCH "$ROOMS_URL?id=$ROOM_ID" \
  -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' \
  --data-binary @room-update.json
curl -fsS -X DELETE "$ROOMS_URL?id=$ROOM_ID" -H "Authorization: Bearer $ROOM_TOKEN"
```

Forge Lobby devuelve `{"saved":true}` y `{"closed":true}`, respectivamente. Tras el DELETE, la sala desaparece del listado. Un PATCH tardío no recupera un anuncio caducado. El anfitrión puede volver a publicarlo.

## Si algo falla

| Respuesta o síntoma | Qué comprobar |
| --- | --- |
| `400`, `413` o `415` | Revisa el JSON, el consentimiento, los campos obligatorios y `Content-Type: application/json`. Forge Lobby limita el cuerpo a 4 KiB. |
| `401`, `403` o `404` | Comprueba la URL, el ID y el token asociados. En Forge Lobby, las peticiones nativas de escritura deben omitir la cabecera `Origin`. Un anuncio cerrado o caducado también puede devolver `404`. |
| `429` | Espera el intervalo de `Retry-After` si aparece. Evita repetir un POST a ciegas si se perdió la respuesta, porque podría duplicar el anuncio. |
| `503` o timeout | El directorio puede estar temporalmente indisponible. La partida ya alojada sigue usando la conexión directa de Forge. |
| La sala se ve, pero no se puede entrar | Comprueba la dirección y el puerto publicados, su accesibilidad desde el cliente y la versión de Forge de ambos jugadores. |

Forge Lobby también permite consultar un anuncio propio con `GET /api/v1/rooms?id=...` y renovar su vigencia con un PATCH que solo contiene `{"keepAlive":true}`. Ambas operaciones requieren el token. El cliente de Forge usa el listado público y el PATCH completo, así que una instancia compatible puede implementar el flujo mostrado en esta guía.
