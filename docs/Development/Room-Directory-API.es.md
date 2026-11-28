# API v1 del directorio de salas de Forge

[English version](Room-Directory-API.md) · [Flujo funcional y ejemplos](Room-Directory-Workflow.es.md)

El directorio guarda anuncios de partidas. El anfitrión abre el servidor multijugador de Forge y los jugadores se conectan directamente a la dirección y el puerto del anuncio. El directorio únicamente interviene en la publicación y búsqueda de salas.

## Usar un directorio en Forge

1. En PC o Android, elige **Buscar partidas en un directorio** en el menú de juego en línea. Para anunciar una partida que alojas, elige **Publicar en un directorio** en el diálogo de direcciones del servidor.
2. Introduce una URL HTTPS. Sirve la URL base, como `https://forge-lobby.pages.dev`, o el endpoint completo, como `https://forge-lobby.pages.dev/api/v1/rooms`. Usa una URL sin credenciales, parámetros, fragmentos ni signos de igual literales.
3. Confirma la URL. Forge guarda la última que confirmes en ese dispositivo. Si confirmas el campo vacío, borras la URL guardada. Si cancelas, se conserva la anterior.
4. Para publicar, revisa la dirección y el puerto que compartirás. Al confirmar, tu nombre de jugador, la dirección y el puerto pasan a ser visibles para quienes tengan acceso al directorio.

La configuración general empieza vacía. Las builds de prueba del fork muestran `https://forge-lobby.pages.dev` por defecto en una instalación nueva. Puedes confirmarla, cambiarla o borrarla. Si cambias la URL, las búsquedas y publicaciones nuevas usan la nueva dirección. Una sala ya publicada sigue actualizándose en el directorio que emitió su token.

## Contrato HTTP

Sirve JSON UTF-8 por HTTPS en `/api/v1/rooms`, relativo a la URL base, sin redirecciones. Forge envía `Accept: application/json` y usa `Content-Type: application/json` cuando hay cuerpo.

| Petición | Cuerpo | Respuesta correcta |
| --- | --- | --- |
| `GET /api/v1/rooms` | Vacío | `200 {"rooms":[...]}` o `{"rooms":[]}` |
| `POST /api/v1/rooms` | Datos del anuncio | `201 {"id":"id-de-sala","token":"token-de-gestion"}` |
| `PATCH /api/v1/rooms?id=...` | Anuncio completo y `status` | `200` |
| `DELETE /api/v1/rooms?id=...` | Vacío | `200` |

En PATCH y DELETE, el cliente envía `Authorization: Bearer <token>`. Genera un token impredecible que solo sirva para esa sala y exclúyelo de las listas públicas y de los registros. El ID y el token son cadenas opacas. Forge codifica el ID para incluirlo en la URL. Usa códigos de error apropiados, como 400 para datos inválidos, 404 para una sala inexistente o inaccesible y 429 para límites del servicio. Forge espera los códigos de éxito exactos de la tabla.

Ejemplo de anuncio:

```json
{
  "name": "Viti",
  "format": "Commander",
  "language": "Español",
  "capacity": 4,
  "players": 1,
  "address": "partida.example.org",
  "port": 36743,
  "version": "2.0.17-SNAPSHOT",
  "description": "",
  "publicAddressAccepted": true
}
```

- `capacity` es el total de plazas. `players` cuenta las ocupadas, incluido el anfitrión. Valida `1 <= players <= capacity` y que el puerto TCP esté entre 1 y 65535. La dirección es un dominio o una IP sin corchetes ni puerto. El servidor del directorio trata esa dirección como un dato del anuncio.
- `format` es el nombre del formato en Forge, como `Pioneer`. Puede incluir variantes activas, como `Commander + Planechase`. Acepta nombres de hasta 240 caracteres para admitir formatos personalizados y futuros. Los idiomas admitidos son `Español`, `Inglés`, `Portugués`, `Francés`, `Alemán` y `Otro`.
- POST crea una sala en estado `open`. PATCH envía `open`, `full` o `started`. Forge actualiza el anuncio cuando cambia la sala y lo refresca aproximadamente cada 60 segundos. Oculta los anuncios tras varios refrescos perdidos. Al dejar de alojar, Forge envía DELETE.
- Cada entrada de GET incluye `name`, `format`, `language`, `address`, `port`, `version`, `status` y `availableSlots` (`capacity - players`). Puede incluir también `id`, `capacity`, `players`, `description` y `updatedAt`. Forge ofrece las salas abiertas con plazas libres. Excluye tanto el token como su hash de la respuesta pública.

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
