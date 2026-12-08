<div align="center">

# 📡 K-Radar

**Un radar en el móvil para ver dónde están tus amigos.**

Una flecha te dice hacia dónde está cada uno y a qué distancia, esté en tu barrio o en otro país;<br>
y cuando alguno se acerca, te avisa. Todo con tu propio servidor y gastando la menor batería posible.

En desarrollo

**Español** · [English](README.en.md)

</div>

K-Radar es una app Android con su servidor autoalojado. Los móviles emparejados comparten su posición en segundo
plano, pero solo cuando hace falta: si estás lejos de todos, el móvil duerme dentro de una geocerca y no envía nada
hasta que sale de ella. Cuanto más cerca estáis, más se afina, y en los últimos metros usa Bluetooth.

## Qué hace

- **Radar a cualquier distancia.** Eliges uno o varios amigos y ves una flecha por persona con su distancia,
  orientada con la brújula del móvil. Funciona igual de Málaga a Londres que en la misma calle.
- **Aviso de cercanía.** Te avisa cuando alguien entra en un radio (300 m) y no vuelve a avisar de esa persona
  hasta que se haya alejado bastante (1 km).
- **Batería ante todo.** Tres modos según la distancia al amigo más cercano:
  - **Lejos** (más de 1 km) → geocercas dinámicas que calcula el servidor; el móvil duerme.
  - **Cerca** (300 m – 1 km) → una posición por minuto.
  - **Muy cerca** (menos de 300 m) → cada pocos segundos y con Bluetooth.
- **Los últimos metros por Bluetooth.** Cada pareja se anuncia con un ID que cambia cada 10 minutos, así que
  nadie de fuera puede seguir a nadie.
- **Privacidad.** Emparejamiento siempre mutuo (código o QR), modo fantasma para dejar de compartir, pantalla
  de "quién puede verme" y nada de historial: el servidor solo guarda la última posición.

## Requisitos

- Android 10 o superior, con Google Play Services.
- Un VPS propio, encendido 24/7, con HTTPS (Caddy).

## Tecnología

- **App**: Kotlin y Jetpack Compose, con la ubicación y las geocercas de Google Play Services y un servicio en
  primer plano.
- **Servidor**: Python con FastAPI y SQLite, como servicio OpenRC en Alpine detrás de Caddy.
- **Avisos al móvil**: ntfy autoalojado en el mismo VPS.

## Estado

En desarrollo. La especificación completa y las fases están en [K-Radar.md](K-Radar.md).

- **Descargar la app**: [radar.kobayashi82.net/app](https://radar.kobayashi82.net/app/). Después se actualiza sola.
- **Estructura**: `server/` (FastAPI; `server\desplegar.ps1` lo sube al VPS) y `app/` (Android;
  `app\compilar.ps1 -Publicar` compila y publica).
