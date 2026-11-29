# Guía funcional de la API del directorio de salas de Forge

[Read in English](Room-Directory-Workflow.md)

## Qué hace el directorio

Forge aloja la partida en el dispositivo del anfitrión. Si el anfitrión elige publicarla, Forge envía un anuncio al directorio configurado. Forge Lobby procesa ese anuncio en Cloudflare Pages y guarda sus datos y su caducidad en D1. La web y la aplicación consultan el listado. Al unirse, Forge se conecta directamente a la dirección y al puerto del anfitrión. La publicación y la conexión a la partida son operaciones independientes.

El anfitrión confirma que comparte su nombre de jugador, la dirección y el puerto. Si el directorio falla, puede seguir alojando y compartir la dirección por otro medio. El listado tampoco confirma que la dirección sea accesible desde otro dispositivo.

## Usar un directorio en Forge

1. En PC o Android, elige **Buscar partidas en un directorio** en el menú de juego en línea. Para anunciar una partida que alojas, elige **Anunciar** en el diálogo de direcciones del servidor.
2. Introduce una URL HTTPS. Sirve la URL base, como `https://forge-lobby.pages.dev`, o el endpoint completo, como `https://forge-lobby.pages.dev/api/v1/rooms`. Usa una URL sin credenciales, parámetros, fragmentos ni signos de igual literales.
3. Confirma la URL. Forge guarda la última que confirmes en ese dispositivo. Si confirmas el campo vacío, borras la URL guardada. Si cancelas, se conserva la anterior.
4. Para publicar, revisa la dirección y el puerto y edita la descripción sugerida si lo necesitas. Para unirte, elige una sala y revisa su ficha. Al confirmar, tu nombre de jugador, la dirección y el puerto pasan a ser visibles para quienes tengan acceso al directorio.

La configuración general empieza vacía. Las builds de prueba del fork muestran `https://forge-lobby.pages.dev` por defecto en una instalación nueva. Puedes confirmarla, cambiarla o borrarla. Si cambias la URL, las búsquedas y publicaciones nuevas usan la nueva dirección. Una sala ya publicada sigue actualizándose en el directorio que emitió su token.

## Índice de métodos

Para clientes nativos, usa `https://forge-lobby.pages.dev/api/v1/rooms` o el endpoint equivalente del directorio elegido. Usa HTTPS y JSON en UTF-8. Envía `Accept: application/json` e incluye `Content-Type: application/json` en POST y en ambos PATCH. Las escrituras nativas en Forge Lobby se hacen sin cabecera `Origin`.

| Operación | Petición | Entrada | Autenticación | Éxito |
| --- | --- | --- | --- | --- |
| [Listar salas](#operation-1) | `GET /api/v1/rooms` | Ninguna | — | `200` `{"rooms":[Room,...]}` |
| [Publicar una sala](#operation-2) | `POST /api/v1/rooms` | Anuncio | — | `201` `{"id":"…","token":"…"}` |
| [Consultar una sala propia](#operation-3) | `GET /api/v1/rooms?id=<id>` | Consulta `id` | Bearer | `200` `{"room":Room}` |
| [Actualizar una sala](#operation-4) | `PATCH /api/v1/rooms?id=<id>` | Consulta `id` y anuncio completo con `status` | Bearer | `200` `{"saved":true}` |
| [Renovar una sala propia](#operation-5) | `PATCH /api/v1/rooms?id=<id>` | Consulta `id` y `{"keepAlive":true}` | Bearer | `200` `{"active":true}` |
| [Cerrar una sala](#operation-6) | `DELETE /api/v1/rooms?id=<id>` | Consulta `id` | Bearer | `200` `{"closed":true}` |
| [Sugerir una dirección de conexión](#operation-7) | `GET /api/connection` | Ninguna | — | `200` `{"address":"192.0.2.10"}` |

## ID de sala y token de gestión

El ID es público. Tras el POST, se envía en el parámetro de consulta `id` en las operaciones de gestión. Codifícalo al construir la URL. El token es secreto y se envía en la cabecera `Authorization: Bearer <token>`. Guarda ambos valores con la URL del directorio, especialmente si el cliente permite cambiar de servidor. Mantén el token fuera de listados públicos, URLs, capturas y registros. Forge Lobby genera UUID en minúsculas y tokens de 64 caracteres hexadecimales en minúsculas. Trata ambos valores como opacos si vas a implementar un cliente para otros directorios.

## Campos de entrada del anuncio

La tabla se aplica a POST y al PATCH completo. Para el PATCH de renovación, basta con `{"keepAlive":true}`.

| Campo | Tipo JSON | POST / PATCH | Significado y restricciones |
| --- | --- | --- | --- |
| `name` | `string` | opcional / obligatorio | Nombre del anfitrión, hasta 120 caracteres. Valor al crear: `Sala sin nombre`. |
| `format` | `string` | obligatorio / obligatorio | Formato exacto de Forge, hasta 240 caracteres, sin tabuladores ni saltos de línea y con contenido. Ejemplos: `Pioneer` o `Commander + Planechase`. |
| `language` | `string` | obligatorio / obligatorio | Uno de `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán`, `Otro`. |
| `capacity` | `integer` | obligatorio / obligatorio | Plazas totales, de 2 a 16 en Forge Lobby. |
| `players` | `integer` | opcional / opcional | Plazas ocupadas, incluido el anfitrión, entre 1 y `capacity`. En POST vale 1 por defecto. En PATCH, si se omite, se conserva el valor anterior. |
| `address` | `string` | obligatorio / obligatorio | Dominio, IPv4 o IPv6 literal, hasta 253 caracteres. Envía la dirección sin corchetes, esquema, puerto ni ruta. |
| `port` | `integer` | opcional / obligatorio | Puerto TCP de Forge, de 1 a 65535. Valor al crear: 36743. |
| `version` | `string` | opcional / obligatorio | Versión de Forge, hasta 80 caracteres. Valor al crear: `Sin indicar`. |
| `description` | `string` | opcional / obligatorio | Información adicional, hasta 240 caracteres. Valor al crear: cadena vacía. |
| `publicAddressAccepted` | `boolean` | obligatorio / — | Debe ser `true` en POST, tras confirmar la publicación con el anfitrión. |
| `status` | `string` | — / obligatorio | POST asigna `open`. PATCH completo acepta `open`, `full` o `started`. |

## Campos de salida de Room

GET devuelve estos campos en cada objeto Room. El token solo se devuelve en el POST nativo.

| Campo | Tipo JSON | Significado |
| --- | --- | --- |
| `id` | `string` | Identificador público del anuncio. |
| `name` | `string` | Nombre del anfitrión, hasta 120 caracteres. |
| `format` | `string` | Formato exacto de Forge, hasta 240 caracteres, sin tabuladores ni saltos de línea y con contenido. Ejemplos: `Pioneer` o `Commander + Planechase`. |
| `language` | `string` | Uno de `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán`, `Otro`. |
| `capacity` | `integer` | Plazas totales, de 2 a 16 en Forge Lobby. |
| `players` | `integer` | Plazas ocupadas, incluido el anfitrión, entre 1 y `capacity`. |
| `address` | `string` | Dominio, IPv4 o IPv6 literal, hasta 253 caracteres. Envía la dirección sin corchetes, esquema, puerto ni ruta. |
| `port` | `integer` | Puerto TCP de Forge, de 1 a 65535. |
| `version` | `string` | Versión de Forge, hasta 80 caracteres. |
| `description` | `string` | Información adicional, hasta 240 caracteres. |
| `status` | `string` | `open`, `full` o `started`. |
| `availableSlots` | `integer` | Plazas libres, calculadas como `capacity - players`. |
| `updatedAt` | `string` | Fecha de actualización del servidor en ISO 8601 UTC. |

## Peticiones y respuestas

Ejecuta los ejemplos de escritura contra tu instancia de pruebas. Asigna a `TEST_BASE` su URL base, define `ROOMS_URL="$TEST_BASE/api/v1/rooms"` y crea los archivos JSON indicados. Las direcciones de ejemplo están reservadas para documentación.

<a name="operation-1"></a>

### 1. Listar salas

`GET /api/v1/rooms`. Sin token. Devuelve hasta 100 salas vigentes, ordenadas por actividad más reciente. Si no hay salas, devuelve `{"rooms":[]}`. La API carece de paginación y filtros por formato. El selector de Forge muestra los anuncios activos y permite unirse solo si `status == "open"` y `availableSlots > 0`. La tabla de salida de Room describe cada campo.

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

### 2. Publicar una sala

`POST /api/v1/rooms`. Sin token. Crea un anuncio nuevo en estado `open`. Envía los campos de la tabla de entrada. Guarda el ID y el token juntos junto a la URL del directorio. Un segundo POST crea otro anuncio.

Guarda esto como `room.json`.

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

Usa los valores que devuelva tu instancia. El token de arriba es ficticio. Define `ROOM_URL` una vez y reutilízala para las operaciones 3 a 6.

```sh
ROOM_ID=$(jq -er '.id' response.json)
ROOM_TOKEN=$(jq -er '.token' response.json)
ROOM_URL="$ROOMS_URL?id=$ROOM_ID"
```

Los comandos extraen el ID y el token con `jq`. En una aplicación, procesa la respuesta del POST como JSON y guarda ambas cadenas. Los UUID de Forge Lobby ya son seguros para incluir en una URL. Para un directorio genérico, codifica el ID con tu biblioteca HTTP.

<a name="operation-3"></a>

### 3. Consultar una sala propia

`GET /api/v1/rooms?id=<id>`. Requiere token Bearer. Devuelve el objeto Room actual, con la fecha del servidor y las plazas libres. Un token válido de otra sala recibe `404`.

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

### 4. Actualizar una sala

`PATCH /api/v1/rooms?id=<id>`. Requiere token Bearer. Envía el anuncio completo con `status` igual a `open`, `full` o `started`. Solo puede omitirse `players`. Si se omite, conserva el valor anterior, que debe caber en la nueva capacidad. Una actualización correcta renueva la vigencia.

Guarda esto como `room-update.json`. El segundo jugador reduce `availableSlots` de 3 a 2.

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

### 5. Renovar una sala propia

`PATCH /api/v1/rooms?id=<id>`. Requiere token Bearer. Renueva la vigencia sin modificar los campos del anuncio. Si la sala se refrescó hace menos de 60 segundos, Forge Lobby puede devolver `active: true` sin cambiar la fecha. El cliente Forge suele usar la actualización completa.

```sh
curl -fsS -X PATCH "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN" -H 'Content-Type: application/json' -d '{"keepAlive":true}'
```

**HTTP 200**

```json
{"active":true}
```

<a name="operation-6"></a>

### 6. Cerrar una sala

`DELETE /api/v1/rooms?id=<id>`. Requiere token Bearer. Retira el anuncio del conjunto de salas activas. Un DELETE o PATCH posterior para ese ID puede devolver `404`. Vuelve a publicar para obtener un ID y un token nuevos.

```sh
curl -fsS -X DELETE "$ROOM_URL" -H "Authorization: Bearer $ROOM_TOKEN"
```

**HTTP 200**

```json
{"closed":true}
```

<a name="operation-7"></a>

### 7. Sugerir una dirección de conexión

`GET /api/connection`. Sin token. La web de Forge Lobby usa esta operación opcional para sugerir la IP que observa del cliente. El valor es una cadena o `null`. La respuesta no indica si es posible entrar en el puerto de la partida.

```sh
curl -fsS "$TEST_BASE/api/connection"
```

**HTTP 200**

```json
{"address":"192.0.2.10"}
```

## Vigencia y ciclo de vida

Forge envía un PATCH completo cuando cambia el formato, las plazas, los jugadores o el estado, y aproximadamente cada 60 segundos mientras aloja. Forge Lobby caduca salas abiertas o llenas tras 30 minutos sin actividad, y las empezadas tras 10 minutos. Al cerrar el anfitrión, Forge envía DELETE. Si el cliente pierde el token tras reiniciar, puede volver a publicar o dejar que expire el anuncio anterior. El token sigue asociado al directorio que lo emitió aunque cambie la URL configurada.

## Si algo falla

| Respuesta o síntoma | Qué comprobar |
| --- | --- |
| `400` | Revisa el UUID, los campos JSON, el número de plazas y el consentimiento. Las operaciones de gestión requieren un único parámetro `id`. |
| `401` | Falta la cabecera de autorización nativa o tiene un formato incorrecto. Usa `Authorization: Bearer <token>` con la respuesta del alta. |
| `403` | Una escritura nativa incluyó `Origin`, una escritura web usó otro origen o Forge Lobby no pudo identificar la conexión del anfitrión. |
| `404` | La sala se cerró, caducó, no existe o el token pertenece a otra sala. |
| `405` | Usa un método de la cabecera de respuesta `Allow`. |
| `413` | El cuerpo JSON supera el límite de 4 KiB de Forge Lobby. |
| `415` | Usa `Content-Type: application/json` en POST y PATCH. |
| `429` | Espera el intervalo de `Retry-After` si aparece. Evita repetir un POST a ciegas si se perdió la respuesta, porque podría duplicar el anuncio. |
| `503` o timeout | El directorio puede estar temporalmente indisponible. La partida ya alojada sigue usando la conexión directa de Forge. |
| La sala se ve, pero no se puede entrar | Comprueba la dirección y el puerto publicados, su accesibilidad desde el cliente y la versión de Forge de ambos jugadores. |

Los errores de Forge Lobby tienen el formato `{"error":"mensaje"}`. Usa el código HTTP para decidir cómo actuar. El texto del error sirve para mostrarlo al usuario. El servicio aplica límites por IP y permite hasta diez anuncios nuevos por IP y hora. El listado público puede estar en caché brevemente.

## Rutas web y servidores compatibles

La web de Forge Lobby usa `/api/rooms` en su mismo origen. Las escrituras desde el navegador envían la cabecera `Origin` correspondiente. POST devuelve `{"id":"…"}` y una cookie segura de gestión, que el navegador envía en operaciones posteriores. El listado web activo devuelve `{"enabled":true,"rooms":[...],"ownedIds":[...]}`. Si falta configurar la base, devuelve `{"enabled":false}`. En el POST web indica expresamente `name`, `version`, `description` y `port`. Las respuestas correctas de GET individual, PATCH y DELETE son iguales a las de la ruta nativa. Las integraciones externas a la web usan la ruta nativa versionada. El panel protegido por contraseña es de uso interno. Para implementar otro directorio, consulta las instrucciones de instalación de abajo y usa el índice para identificar las peticiones compatibles. El ejemplo implementa las operaciones que usa Forge (listar, publicar, actualizar el anuncio completo y cerrar). La consulta individual, la renovación ligera y la sugerencia de IP son extensiones de Forge Lobby.

## Montar un directorio para tu grupo

El repositorio incluye un [servidor de ejemplo en Python](examples/room_directory.py). Guarda las salas en memoria, limita cuántas pueden estar activas y las caduca a los cinco minutos. Ejecútalo en un solo proceso. Si lo reinicias, se perderán los anuncios activos. Cualquier persona con acceso puede consultar y publicar. Para un grupo privado, úsalo en una red de confianza o a través de una VPN.

Desde la raíz del repositorio, en una máquina con Python 3:

```sh
python3 -m venv .venv
. .venv/bin/activate
python -m pip install 'Flask>=3.1,<4' 'waitress>=3,<4'
cd docs/Development/examples
waitress-serve --listen=127.0.0.1:8080 room_directory:app
```

Publícalo mediante un proxy inverso con HTTPS y un certificado en el que confíen los dispositivos. Por ejemplo, apunta tu dominio al servidor y configura Caddy así:

```caddyfile
directorio.example.org {
    reverse_proxy 127.0.0.1:8080
}
```

Comprueba que `curl -f https://directorio.example.org/api/v1/rooms` devuelve `{"rooms":[]}` en una instancia nueva. Configura la misma URL en dos dispositivos, publica desde uno y busca la sala desde el otro. Cambia el número de plazas y comprueba que se actualiza. Al dejar de alojar, el anuncio debería desaparecer. Para unirse, el segundo dispositivo necesita poder llegar al puerto del anfitrión de Forge.

Para un directorio público, aplica límites de peticiones y controles contra abusos. Si ejecutas más de un proceso o instancia, usa almacenamiento compartido y comprobaciones atómicas de que el token pertenece a la sala.
