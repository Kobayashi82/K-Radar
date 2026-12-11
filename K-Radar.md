# K-Radar — Especificación del proyecto

> Documento para trabajar con Claude Code. Léelo entero antes de empezar.
> Trabaja **por fases**, en orden. No pases a la siguiente fase sin que la anterior
> cumpla sus criterios de aceptación y esté probada. Ante cualquier decisión de diseño
> no cubierta aquí, **pregunta antes** de elegir.

---

## 1. Qué es

App Android + servidor propio para ver a tus amigos emparejados en un **radar**
(dirección y distancia) y recibir un **aviso cuando alguno está cerca**.

- Los móviles emparejados comparten su posición **siempre, en segundo plano**, con
  el mínimo gasto de batería posible.
- Precisión por fases: lejos basta con decenas o cientos de metros; cerca se afina, y en
  los últimos metros se usa Bluetooth.
- **El radar funciona a cualquier distancia**: de Málaga a Londres también muestra
  dirección y distancia. Con 1.500 km de separación, un error de unos kilómetros en la
  última posición no cambia nada, así que lejos se usa la última posición conocida sin
  gastar batería del otro (ver §5.4).
- Aviso de cercanía con **histéresis**: avisa al entrar en un radio y no vuelve a
  avisar de esa persona hasta que se haya alejado bastante.
- Todo autoalojado en mi VPS. Sin servicios de terceros (salvo Google Play Services
  en el móvil para ubicación y geocercas).

### Contexto del entorno

- VPS: Clouding, Alpine Linux, 1 vCore, 2 GB RAM, 10 GB SSD. Caddy como reverse proxy.
  Dominio `kobayashi82.net`, con HSTS e `includeSubDomains`, así que todo debe ir por HTTPS.
- **El VPS debe estar encendido 24/7** para que esto funcione.
- Móvil de pruebas principal: Poco F2 Pro (MIUI / HyperOS, Android). Tiene GMS. **No tiene UWB.**
- Repo en mi Gitea: `gitea.kobayashi82.net/Kobayashi82/K-Radar`.

---

## 2. Arquitectura

```
[App Android] --HTTPS--> [Caddy] --> [API K-Radar (FastAPI + SQLite)]
      ^                                       |
      |                                       v
      +------------ push (ntfy) <------- [ntfy en el VPS]
```

- **Servidor**: Python 3 + FastAPI + SQLite (WAL). Gestor de paquetes: `uv`.
  Se ejecuta como servicio OpenRC en Alpine, detrás de Caddy en `radar.kobayashi82.net`.
  **Sin Authelia** en esta ruta: la app se autentica con su propio token.
- **Push servidor→móvil**: `ntfy` autoalojado en el VPS (topic privado por dispositivo,
  con token de acceso). La app se suscribe vía UnifiedPush o con el cliente ntfy integrado.
  Se usa para "despierta y actualiza" y para los avisos de cercanía.
  - Sin FCM, alguien tiene que mantener una conexión abierta 24/7, y eso gasta batería y
    es lo primero que mata MIUI. Como la app ya tiene un Foreground Service, **la conexión
    con ntfy vive dentro de ese servicio** (cliente integrado, no la app de ntfy aparte),
    con un keepalive largo. Su gasto se mide por separado en la fase 4.
  - Hecho así: ntfy en `127.0.0.1:4025`, publicado en `https://radar.kobayashi82.net/push/` (keepalive de 4 min).
    Todo cerrado (`deny-all`); el servidor publica con su token (solo escribe `kr-*`) y **todos los móviles leen con
    un mismo token** (solo lee `kr-*`), que les da `GET /push`. Cada móvil solo conoce su tema, aleatorio de 24
    caracteres. Mensajes: `wake` (manda tu posición), `radar` (modo `CLOSE` hasta `until`) y `alert`.
  - Al abrir el radar, la app llama a `POST /radar/open` (y cada minuto mientras sigue abierto); el servidor decide a
    quién despertar según §5.4, como mucho un push por amigo y minuto.
- **App**: Kotlin + Jetpack Compose. `minSdk` 29.
  - `FusedLocationProviderClient` para ubicación.
  - `GeofencingClient` para las geocercas dinámicas.
  - Foreground Service de tipo `location` con notificación persistente.
  - Sensor `TYPE_ROTATION_VECTOR` + `GeomagneticField` (declinación) para la brújula.
  - BLE (fase 6) con `BluetoothLeAdvertiser` / `BluetoothLeScanner`.

### Distribución y actualizaciones de la app

- Sin Play Store: el APK se descarga de **`https://radar.kobayashi82.net/app/`** (página, `K-Radar.apk` y
  `version.json`, servidos por Caddy desde `/var/www/k-radar`).
- **La app se actualiza sola**: al abrirse (como mucho cada 6 h, o con «Buscar» en Ajustes) lee `version.json` y,
  si su `code` es mayor que el `versionCode` instalado, ofrece **Actualizar**: descarga el APK y se lo pasa al
  instalador del sistema (`PackageInstaller`); Android pide confirmarlo. Permiso `REQUEST_INSTALL_PACKAGES`.
- La versión está en `app/version.txt` (`1.2.3` → `versionCode` 10203). Publicar: `app\compilar.ps1 -Publicar`.
- **La firma** (`app/keystore/`, fuera de git) se crea la primera vez y va a Vaultwarden: sin ella no se puede
  actualizar la app instalada.

### Despliegue del servidor

- `server\desplegar.ps1` (desde el PC): tests, sube el código a `/opt/k-radar`, `uv sync` y reinicia `k-radar`.
- Lo de alrededor (usuario `kradar`, servicio OpenRC, bloque de Caddy, `/etc/k-radar/k-radar.conf` con el secreto de
  registro, copias) lo pone el `install.sh` de KobaNet con `RADAR=yes` (KobaNet `docs/RADAR.md`).
- El primer usuario se registra con el secreto (`KRADAR_REGISTER_SECRET`) escrito en el campo del código de
  invitación; los demás, con una invitación.

---

## 3. Modelo de datos (servidor)

```
users        (id, name, created_at)
devices      (id, user_id, token_hash, ntfy_topic, created_at, last_seen)
pairs        (user_a, user_b, created_at)            -- pareja directa, simétrico, user_a < user_b
groups       (id, name, owner_id, owner_only, created_at)
group_members(group_id, user_id, joined_at)
pair_keys    (user_a, user_b, ble_key)               -- clave BLE de dos que se ven (se crea al pedirla)
invites      (code, user_id, expires_at, group_id)   -- 5 cifras, un solo uso; group_id NULL = conmigo
transfers    (code, user_id, expires_at)             -- pasar la cuenta a otro móvil (8 letras)
positions    (user_id, lat, lon, accuracy_m, ts)     -- SOLO la última posición
fences       (user_id, lat, lon, radius_m, mode, ts, acc_m, interval_s) -- geocerca/modo de cada usuario
alert_rules  (id, user_id, friend_id, group_id, kind, distance_m, created_at) -- near/far; sin destino = todos
rule_state   (rule_id, about, armed BOOL)            -- histéresis por regla y persona
settings     (user_id, ghost BOOL, ...)
```

- **Quién ve a quién se calcula**: pareja directa o un grupo en común (fase 7). No se guarda como lista de pares.

- **No se guarda historial de posiciones.** Solo la última.
- **Un dispositivo por usuario** en la v1 (por eso `positions` va por `user_id`). Registrar
  un móvil nuevo sustituye al anterior.
- Tokens: aleatorios de 32 bytes, guardados con **SHA-256** (al ser aleatorios y largos,
  argon2 no aporta nada).
- Al dejar de verse (desemparejar, salir de un grupo, que te saquen, borrar el grupo) se borran las reglas de aviso
  sobre esa persona. La clave BLE se queda (no da acceso a nada sin verse).

---

## 4. API

Todas las rutas (menos registro) con `Authorization: Bearer <token>`.

| Método | Ruta | Qué hace |
|---|---|---|
| POST | `/register` | Crea usuario + dispositivo. Devuelve token y topic de ntfy. |
| POST | `/invites` | Código de 5 cifras (15 min, un uso): conmigo, a `group_id` o a `new_group` (lo crea). |
| POST | `/invites/{code}/accept` | Empareja con quien invitó, o entra en su grupo. |
| GET | `/friends` | A quién veo: distancia/rumbo, `last_seen`, `direct`, `groups` en común y `watching` (sus avisos sobre mí). |
| DELETE | `/friends/{id}` | Deshace la pareja directa (por un grupo en común se siguen viendo). |
| GET | `/groups` | Mis grupos con sus miembros. |
| PUT | `/groups/{id}` | Nombre y «solo invita el dueño» (solo el dueño). |
| DELETE | `/groups/{id}` | Borrar el grupo (solo el dueño). |
| DELETE | `/groups/{id}/members/{uid}` | Salir (uno mismo) o sacar a alguien (el dueño). Si sale el dueño, pasa al más antiguo. |
| GET/POST | `/alerts` | Mis reglas de aviso: `kind` near/far, `distance_m` y `friend_id`, `group_id` o nada (todos). |
| DELETE | `/alerts/{id}` | Quitar una regla. |
| GET | `/radar?ids=1,2` | Posiciones actuales de los seleccionados (para la pantalla radar). |
| PUT | `/settings` | Modo fantasma, nombre, etc. |
| POST | `/location` | Envía posición; responde modo, geocerca, intervalo y avisos (§5, fase 7). |
| GET | `/push` | Dónde escuchar los push (ntfy): URL, tema y token de lectura. |
| POST | `/radar/open` | El radar está abierto sobre estos amigos: el servidor los despierta según §5.4. |
| GET | `/ble-keys` | La clave Bluetooth de cada persona que veo (fase 6). |
| POST | `/transfer` | Código de un solo uso para pasar la cuenta a otro móvil: se escribe en el nuevo donde va la invitación; el antiguo deja de funcionar (un dispositivo por usuario, §3). |

- Desde la fase 7, sin QR ni «Compartir»: el código se dice o se escribe. El enlace
  `https://radar.kobayashi82.net/i/<código>` sigue funcionando (abre la app con el código puesto).

- **`/register` no está abierto a cualquiera**: exige un secreto de registro (en la config
  del servidor) o un código de invitación válido.
- **Límite de intentos** en `/register` y `/invites/{code}/accept` (por IP y por token), para
  que no se puedan adivinar códigos por fuerza bruta. Las invitaciones tienen 5 cifras (decisión de la fase 7: app
  para unos pocos; con 10 fallos por IP cada 15 min y 15 min de vida, acertar una al azar es muy improbable); los
  traspasos, 8 caracteres sin ambiguos.

---

## 5. Algoritmo de ahorro de batería (lo importante)

### 5.1 Modos del dispositivo según la distancia al amigo más cercano `d_min`

| `d_min` | Modo | Cómo obtiene posición |
|---|---|---|
| > 500 m | `FENCE` | Duerme. Solo despierta al salir de su geocerca. Prioridad `BALANCED_POWER_ACCURACY`. |
| 300 – 500 m | `NEAR` | Cada ~60 s como mucho, `BALANCED` (sin GPS), y solo si se ha movido 50 m. |
| < 300 m | `CLOSE` | Cada ~10 s como mucho, `BALANCED`, y solo si se ha movido 15 m. Escaneo BLE activo (fase 6). |

GPS (`HIGH_ACCURACY`) solo con el radar abierto (abajo) o cuando el servidor pide una posición buena porque la última
fue mala (`acc` > 50 m). Un móvil quieto en `NEAR`/`CLOSE` no manda nada salvo el latido.

> **Cambio del 10/12/2026 (app 0.9.3).** Antes `NEAR` empezaba a 1 km, `CLOSE` iba siempre con GPS y las geocercas
> guardaban el margen `M = 4 km` (abajo). Con amigos en la misma ciudad (a 2–4 km) nadie cabía en una geocerca y todos
> se quedaban en `NEAR` todo el día, bloqueándose entre sí: en el Poco F2 Pro, K-Radar gastó más que la pantalla
> (~3 %/h, GPS 3,5 h de 6). Además `CLOSE` enviaba cada 5 s en vez de 10. En el simulador (6 amigos por Málaga, 24 h):
> de 80–170 envíos por hora a 5–8, con los mismos avisos.

Además, en cualquier modo: **latido** cada 30 min para `last_seen`. El latido manda
también la última ubicación que ya tenga el sistema (`getLastLocation`, sin encender el
GPS), para que la distancia a los amigos lejanos no se quede muy vieja.

La pantalla de radar abierta puede forzar el modo `CLOSE` en ambos lados (el otro lado se
despierta por push), pero **solo si el amigo está a menos de 1 km** (ver §5.4) y **con un
tiempo máximo de 5 min**, que se renueva mientras la pantalla siga abierta y en primer plano.
Así nadie puede gastar la batería del otro ni seguirle con precisión dejando el radar abierto.

### 5.2 Geocercas dinámicas (modo `FENCE`)

**Regla actual (desde 0.9.3).** Por cada par (A, B), con los bordes `e` del par (`R = 300 m`, donde se rearma el aviso,
y los de sus reglas, fase 7):

```
hueco(A, B) = min_e |d(A, B) - e| - acc_A - acc_B
r_A <= max(hueco / 2, 150 m)
```

Cada uno se queda la mitad del hueco, nunca menos de 150 m. A más de 500 m de todos siempre hay geocerca. Si A se acerca
y a un amigo X en `FENCE` le sobra radio, se le despierta (push) para que encoja; a quien ya está en 150 m no, para que
no se despierten el uno al otro sin fin. Un móvil en `NEAR`/`CLOSE` no cuenta: avisa cuando se mueve. **No hay margen
por latencia**: si Android tarda 2 min en avisar de la salida, el aviso de proximidad puede llegar ese rato tarde (en
coche). Si la posición es peor que 50 m y que el radio que le tocaría, se pide antes una con GPS (una vez por salida).

**Lo que había antes (hasta 0.9.2), por si se quiere volver:**

```
r_A + r_B + acc_A + acc_B + M  <=  d(A, B) - R
```

donde `r` es el radio de la geocerca, `acc` la precisión declarada de la última posición
y `M` el **margen por latencia**.

Mientras el invariante se cumpla y ninguno salga de su geocerca, **A y B no pueden estar a
menos de R**, así que nadie necesita enviar nada.

**Margen por latencia `M`.** Android puede tardar varios minutos en avisar de la salida de
una geocerca (más aún en Doze y en MIUI). En ese tiempo el móvil sigue moviéndose: en coche,
2–3 min son 3–5 km. Por eso `M = v_max · t_lat`, con valores en la config (para empezar,
`v_max = 120 km/h` y `t_lat = 2 min`, es decir, `M = 4 km`). Si la última velocidad
conocida es baja (andando), se puede usar un `M` menor. Los valores reales se ajustan en
la fase 4 midiendo la latencia en el Poco F2 Pro.

**Precisión mala.** Con `BALANCED_POWER_ACCURACY` es normal que `acc` llegue a 100–1000 m
(wifi o antenas). Si con esa `acc` el invariante no deja un radio válido, el servidor no
da geocerca: pide a A una posición `HIGH_ACCURACY` puntual y, si sigue sin caber, lo pasa a
`NEAR`.

Cuando A envía posición:

1. El servidor recalcula `d(A, X)` para cada amigo X.
2. Calcula el radio máximo de A: `r_A = min_X (d(A,X) - R - r_X - acc_A - acc_X - M)`.
3. Acota: `r_A = clamp(r_A, 150 m, r_max)` (las geocercas de Android no son fiables por
   debajo de ~100–150 m), con `r_max = max(5 km, d_min / 20)`. Con amigos muy lejos la
   geocerca puede ser grande (Málaga–Londres: ~75 km), así el móvil casi nunca despierta
   y el error de dirección en el radar se queda en unos 3°.
4. Si para algún X el radio queda por debajo del mínimo, **reparte el margen**: reduce
   también `r_X` y le manda un push a X para que se actualice.
5. Si `d_min < 1 km`, no da geocerca: cambia A al modo `NEAR` o `CLOSE`.
6. Responde a A con `{mode, fence: {lat, lon, radius_m}, interval_s}`.

**Tests obligatorios** para este módulo (puro, sin red): el invariante se mantiene tras
secuencias aleatorias de movimientos de N usuarios simulados, incluido el caso de
`acc` grande y el de usuarios que se mueven a `v_max` durante `t_lat` sin avisar.

### 5.3 Avisos de cercanía con histéresis

- `ENTER = 300 m`, `EXIT = 1000 m`.
- Si `d(A,B) < ENTER` y `alert_state(A,B).armed` → push a A: "B está cerca (~X m)",
  y `armed = false`.
- Si `d(A,B) > EXIT` → `armed = true`.
- Se evalúa en ambas direcciones (A→B y B→A).
- Si B está en modo fantasma, A no recibe aviso ni ve a B en el radar.
- **Solo con posiciones frescas y precisas** de los dos (menos de 30 s y menos de 100 m de error,
  `ALERT_FRESH_S` y `ALERT_MAX_ACC_M`). Si la del otro es vieja o de wifi, se le despierta y decide su informe; si la
  propia es de wifi, decide la siguiente (a menos de 300 m se pasa a `CLOSE`, con GPS). Sin esto el simulador daba
  avisos con los amigos a 800 m de verdad.
- Hasta que haya push (fase 4), cada uno recibe su aviso en la respuesta a su propio `/location`.

### 5.4 Radar a cualquier distancia

El radar muestra dirección (rumbo inicial del círculo máximo) y distancia (haversine) de
cada amigo seleccionado, esté a 50 m o a 1.500 km. Lo que cambia con la distancia es cómo
se consigue la posición del otro:

| Distancia al amigo | Al abrir el radar |
|---|---|
| > 50 km | Se usa la última posición conocida. No se despierta al otro. |
| 1 – 50 km | Push "actualiza" al otro: una sola posición `BALANCED`. |
| < 1 km | Push al otro para pasar a `CLOSE` (con el límite de 5 min de §5.1). |

- Junto a cada amigo se muestra **hace cuánto** es su posición ("hace 12 min") y, si es
  vieja o poco precisa, la flecha se dibuja más tenue o con un abanico de incertidumbre.
- La propia posición sí se refresca al abrir el radar (una lectura `BALANCED`, o
  `HIGH_ACCURACY` si hay algún amigo a menos de 1 km).
- Los umbrales (50 km, 1 km) van en la config.
- Si a alguien solo se le despertó (su última posición estaba lejos), la app vuelve a llamar a `/radar/open` a los
  20 s (hasta 3 veces) y el servidor le pasa a `CLOSE` en cuanto su posición nueva cae a menos de 1 km, sin esperar
  al minuto. El Bluetooth se enciende al empezar el modo radar, sin esperar al envío de la posición, y la búsqueda
  no se reinicia más de 4 veces en 30 s (Android deja de dar resultados, sin avisar, a partir de la 5.ª).
- La notificación distingue «Alguien te tiene en su radar» (push de otro) de «Tienes el radar abierto con alguien
  cerca» (el propio radar).
- Pantalla principal (app 0.9.0): «Radar» o «Lista», cada una a pantalla completa. En la lista se quita a alguien
  del radar o se le vuelve a poner. Se recuerdan el filtro, la vista, el zoom y a quién se ha quitado.

---

## 6. Privacidad (requisitos, no opcionales)

- Emparejamiento **siempre mutuo** (código o QR que el otro acepta).
- **Modo fantasma**: pausa total del envío de posición. El servidor no devuelve nada de ese usuario.
- En la app: pantalla "Quién puede verme" con opción de desemparejar.
- Sin historial de posiciones en el servidor. Los logs no incluyen coordenadas.
- Las claves BLE se derivan por par y nunca salen del servidor salvo a los dos miembros del par.

---

## 7. Fases

### Fase 1 — Servidor base
- FastAPI + SQLite, registro (con secreto o invitación), tokens (SHA-256), invitaciones,
  emparejamiento, `/friends`, límite de intentos (§4).
- Script de despliegue para Alpine (OpenRC) y bloque de Caddyfile. `radar.kobayashi82.net`
  va **fuera de Authelia**: comprobar cómo encaja con el Caddy que monta KobaNet antes de tocarlo.
- **Aceptación**: con `curl` o pytest, dos usuarios se registran, se emparejan y se ven en `/friends`.

### Fase 2 — Lógica de geocercas y avisos (solo servidor)
- Módulo puro de §5.2 y §5.3 con tests.
- `/location` devolviendo modo + geocerca.
- **Simulador**: script que mueve N usuarios falsos por un mapa (p. ej., calles de
  Málaga) y muestra cuántas actualizaciones envía cada uno y cuándo saltan los avisos.
- **Aceptación**: tests del invariante en verde; el simulador muestra pocas
  actualizaciones cuando están lejos y avisos correctos al cruzarse.

### Fase 3 — App: emparejamiento y lista
- Proyecto Kotlin + Compose. Registro, código/QR de invitación, aceptar, lista de amigos.
- **Aceptación**: dos móviles (o móvil + emulador) se emparejan y se ven.

### Fase 4 — App: ubicación en segundo plano
- Foreground Service de ubicación, permisos (`ACCESS_FINE_LOCATION`,
  `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS`).
- Gestión de los modos FENCE/NEAR/CLOSE según la respuesta del servidor.
- Conexión con ntfy dentro del Foreground Service para los pushes de "actualiza" (§2).
- **Medir la latencia real de salida de geocerca** en el Poco F2 Pro (andando y en coche)
  y ajustar `v_max` y `t_lat` (§5.2).
- **Pantalla de onboarding para MIUI/HyperOS**: guiar al usuario para quitar la
  optimización de batería y activar el inicio automático (con intents directos a esos ajustes cuando existan).
- **Aceptación**: con la pantalla apagada durante horas, la app sigue viva y
  `last_seen` se actualiza. Medir el gasto de batería en 24 h (objetivo: menos de 3–4 %),
  y aparte el de la conexión con ntfy.
- Primera prueba real (8/12, app 0.6.0): en `CLOSE`, posición cada ~10 s y casi siempre a ±5–15 m; en `NEAR` con la
  pantalla apagada, Android espacia las de `BALANCED` a 1–4 min (±100 m, wifi/antenas). El servicio aguantó hasta los
  cierres forzados. Salieron dos fallos: errores 500 en el servidor (la conexión de SQLite se abría en un hilo del
  threadpool y se cerraba en otro: `check_same_thread=False`) y envíos repetidos en el mismo segundo al cambiar la
  petición de posiciones (Fused da una al momento). Desde la 0.6.1 la app descarta una periódica si la anterior salió
  hace menos de ¼ del intervalo, y en modo GPS las de más de ±100 m mientras la última buena tenga menos de 3 intervalos.
  Pendiente: latencia de salida de geocerca y gasto de batería en 24 h.

### Fase 5 — Radar y avisos
- Pantalla radar: selección de uno o varios amigos, flecha/punto por persona con
  distancia, orientado según la brújula del móvil (con declinación magnética).
- Rumbo con la fórmula del rumbo inicial (great-circle bearing), distancia con haversine.
- Funciona a cualquier distancia, con la antigüedad de cada posición a la vista (§5.4).
- Notificación de cercanía (§5.3).
- **Aceptación**: caminando por la calle, la flecha apunta al otro y el aviso salta una sola
  vez al acercarse. Con un amigo en otro país, la flecha apunta hacia su ciudad sin despertar
  su móvil.

### Fase 6 — Bluetooth para los últimos metros (opcional en la primera semana)
- Cada móvil anuncia un ID rotatorio: `HMAC-SHA256(ble_key_par, floor(unix_time / 600))`
  truncado a 16 bytes, **usado directamente como service UUID de 128 bits**. Un ID por par.
  (Un UUID propio fijo más 16 bytes de datos no cabe en los 31 bytes de un anuncio BLE normal:
  3 de flags + 18 del UUID ya son 21.)
- Al escanear, se aceptan los IDs de la ventana actual, la anterior y la siguiente, por si los
  relojes de los móviles no coinciden.
- Con varios amigos cerca a la vez se necesitan varios advertising sets; si el móvil no admite
  tantos, se van rotando.
- Solo se escanea en modo `CLOSE`.
- Distancia aproximada por RSSI (suavizado con media móvil o filtro de Kalman), mostrada como "muy cerca / cerca / a unos metros".
- Dirección: modo "buscar" en el que giras el móvil y ves la intensidad.
- **Aceptación**: a menos de ~30 m, el radar pasa a mostrar la cercanía BLE de forma estable.
- Hecho así (app 0.5.0): la ventana es `floor(unix / 600)` como 8 bytes big-endian (vector de prueba en
  `app/src/test/.../BleIdsTest.kt`); las claves las da `GET /ble-keys` (solo las de los pares propios, sin los que
  están en modo fantasma). El Bluetooth se enciende en `CLOSE` o con un radar abierto con alguien a menos de 1 km;
  búsqueda rápida mientras está abierta la pantalla del radar o la de «Buscar». RSSI con un filtro de Kalman;
  etiquetas: ≥ −62 dBm «muy cerca», ≥ −74 «cerca», ≥ −86 «a unos metros». «Buscar» guarda la señal por cada 20° de
  rumbo y apunta al más fuerte (el cuerpo tapa la señal por detrás). Los umbrales se ajustan probándolo.

### Fase 7 — Grupos, invitaciones con código y avisos a medida

**Quién ve a quién.** A ve a B si comparten al menos un grupo o están emparejados directamente (como hasta ahora). No
se guarda como parejas: se calcula. Quien está en dos grupos no hace de puente: los de un grupo no ven a los del otro
ni saben que existe. Al salir de un grupo se deja de ver a esa gente al momento (salvo otro grupo en común o pareja
directa). Geocercas, avisos, radar y pushes solo cuentan a quien se ve. La clave Bluetooth de un par se crea la
primera vez que hace falta (tabla aparte, no en `pairs`).

**Grupos.**
- Cualquiera crea un grupo y queda como su dueño. Nombre libre («Familia», «Trabajo»).
- Por defecto cualquier miembro puede invitar; el dueño puede limitarlo a «solo el dueño», echar a alguien,
  cambiar el nombre o borrar el grupo. Cualquiera puede salir.
- En la app: la lista sale por secciones, una por grupo, y «Sin grupo» con quien no comparte ningún grupo contigo
  (antes «Otros» eran todas las parejas directas, también las que estaban en un grupo: parecía otro «Todos»).
  Alguien que está en dos grupos sale en los dos.

**Invitaciones con un código de 5 dígitos** (sin QR).
- «Invitar» pregunta a qué: «Solo conmigo», uno de mis grupos o «Nuevo grupo» (pide el nombre, lo crea y la
  invitación es a él). Sale un código de 5 dígitos (`48213`) en grande, válido 15 min y de un solo uso. Sin
  compartir ni QR: se dice en voz alta o se manda a mano.
- Quien lo mete (al registrarse o con «Tengo un código») entra directamente. Es una app para unos pocos, sin
  publicar: el riesgo de que alguien acierte un código al azar en 15 min lo cubren los límites de intentos.
- Límites: pocos intentos fallidos por IP y por usuario (como ahora), y al generar se evita repetir uno vigente.
- El traspaso a otro móvil sigue con su código propio, largo.

**Avisos a medida.**
- Reglas por amigo o por grupo entero: «cuando esté a menos de X» (acercarse) o «cuando esté a más de X» (alejarse),
  con X a elegir (200 m, 500 m, 1 km, 2 km, 5 km… o a mano). Varias reglas por amigo.
- Por defecto, cada amigo nuevo trae «a menos de 300 m» (el aviso de §5.3), que se puede quitar.
- Histéresis por regla: acercarse salta al bajar de X y se rearma al pasar de `max(1,5·X, X + 200 m)`; alejarse,
  al revés (se arma al estar por debajo de X·⅔).
- Precisión exigida según la distancia: error de la posición menor que X/5 (y como mínimo lo de §5.3 para X ≤
  300 m); frescura proporcional (`ALERT_FRESH_S` para X ≤ 300 m, unos minutos para varios km).
- Las geocercas (§5.2) dejan de mirar solo `ENTER`: el radio sale de la distancia al borde más cercano de todas las
  reglas (de los dos sentidos) con los amigos, menos el margen de siempre. Comprobarlo con el simulador antes de
  desplegar: no puede saltarse un borde, y el gasto en `FENCE` no debe subir mucho con reglas de varios km.
- Transparencia: en la tarjeta de un amigo, un icono pequeño si tiene avisos sobre ti; al tocarlo, cuáles
  («Ana recibe un aviso cuando estás a menos de 500 m»). Sin notificación.

**Otros ajustes de la app.**
- El aviso «Haz que funcione con la app cerrada» sale al principio o si falta algo imprescindible (ubicación
  siempre, notificaciones); se puede cerrar con «No mostrar más»; lo demás queda en Ajustes.
- En Ajustes, un botón que abre directamente el canal «Funcionando en segundo plano» para ocultar la notificación
  fija sin perder los avisos.

**Radar.**
- Los nombres no se pisan entre ellos ni tapan el centro: se colocan evitando choques (se desplazan a un lado o se
  apilan con una línea fina hasta su punto) y nunca dentro del círculo central.
- Zoom: pellizcar o botones +/− para cambiar el alcance (de unos 50 m a miles de km); «Ajustar» vuelve a encajar a
  todos los elegidos. La escala se ve en los anillos.

- **Aceptación**: dos grupos con un miembro en común no se ven entre ellos (test); un código de 5 dígitos caducado o
  usado no sirve; el simulador muestra avisos a 2 km y 500 m que saltan una vez y sin
  saltarse bordes.
- Hecho así (servidor 0.0.23, app 0.7.0): migración 4 (la regla «cualquiera a menos de 300 m» para todos los que ya
  había). Cada regla tiene dos bordes, el de disparo y el de rearme (cerca: `max(1,5·X, X + 700 m)`, así 300 m → 1 km
  como antes; lejos: `X / 1,5`), y las geocercas de un par miran los dos. Con 2 km, 500 m y «a más de 5 km» para
  todos, el simulador (5 personas por Málaga, 10 h) da los avisos sin perder ninguno, pero el tiempo en `FENCE`
  baja del 13 % al 1 % y los envíos suben un 8 %: con M = 4 km, una regla de varios km deja a los dos en `NEAR`
  mientras estén a menos de unos 4 km de cualquiera de sus bordes. Reglas de kilómetros cuestan batería.
  En la app: lista por grupos (y «Otros»), hoja de cada amigo (por dónde os veis, tus avisos sobre él, los suyos sobre
  ti) y de cada grupo; Ajustes con avisos, grupos y «Notificación fija → Ocultar». Radar con zoom (dos dedos o
  +/−, «Ajustar») y etiquetas colocadas en el primer hueco libre alrededor de su punto.
- App 0.8.0 (servidor: migración 5): la pantalla principal es el radar, con un filtro por grupo («Todos», cada grupo,
  «Otros» o una persona elegida en la lista) y debajo los que salen en él por distancia; arriba, un icono para invitar
  o meter un código, otro para «Personas» y Ajustes. «Personas»: grupos plegables con su número, filas compactas,
  buscador a partir de 7 personas y «Nuevo grupo». A un grupo se puede **añadir a gente que ya ves**
  (`POST /groups/{id}/requests`): le llega «Koba te añade a «Trabajo»» (push y aviso en la app) y no entra hasta
  aceptar, porque le verían desconocidos; si no contesta en una semana (`GROUP_REQUEST_TTL_S`), la petición
  caduca. Como el radar es lo primero que se ve, con la app abierta se piden las
  posiciones como con el radar abierto (§5.4): los que estén a menos de 1 km pasan a `CLOSE` mientras tanto.

### Fase 8 — El GPS del coche como una persona más (y aviso de robo)

El coche lleva un GPS TK-Star 905 (con batería; se despierta al moverse). Su fabricante guarda las posiciones y su web
pide captcha, pero **la app Android no**: habla SOAP con `openapiv3.asmx` (la dirección la da
`http://www.mytkstar.net/getapp.aspx`): `Login` por dispositivo (`LoginType=1`, `LoginAPP=TKSTAR2`, la clave fija de la
app) devuelve `deviceID` y una clave de sesión, y `GetTracking` la última posición (con `GMT=0:00`, en UTC), velocidad,
si es GPS o antenas y la batería. Las credenciales están solo en `/etc/k-radar/k-radar.conf` (`KRADAR_TKSTAR_USER`,
`KRADAR_TKSTAR_PASS`, `KRADAR_TKSTAR_OWNER` = id del dueño).

- **Un usuario sin móvil** (`trackers`, migración 6), emparejado solo con su dueño: sale en su lista y en su radar como
  los demás, con icono y color propios (coche rojo por defecto, «Scénic»). No tiene geovalla, ni reglas de aviso, ni
  clave Bluetooth; no se puede desemparejar ni meter en grupos; nadie lo despierta. El dueño le cambia nombre, icono
  (coche, furgoneta, moto), color y vigilancia con `PUT /trackers/{id}`; `/friends` trae esos datos en `tracker`.
- **Lectura:** un hilo del servidor pide la última posición cada 60 s (20 s mientras vigila). Una posición de antenas se
  enseña con 1 km de precisión y no cuenta para la vigilancia.
- **Vigilancia (aviso de robo):** el coche «se mueve» con una posición GPS a más de 200 m de donde estaba; vuelve a
  estar aparcado tras 15 min sin moverse. Al moverse, se despierta al móvil del dueño y se compara: la posición del
  coche llega 1–2 min tarde, así que el dueño puede ir hasta `300 m + precisión + 1,5 · velocidad · desfase` (velocidad
  mínima 10 m/s) por detrás y estar conduciéndolo. Más lejos: aviso. Si el coche recorre 1 km y el móvil sigue en el
  mismo sitio: aviso (el ladrón que sale de donde está el dueño). Si en 4 min no hay posición del dueño: aviso («no sé
  dónde estás»). Tras 3 km juntos, la vigilancia descansa hasta que vuelva a aparcar. Simulado: conduciendo, nunca
  avisa (1–6 despertares por viaje); robo con el dueño en casa, aviso a los 3 min (6 si el GPS informa cada 2 min).
- **Aviso:** push `{"t":"car"}` a la app del dueño y Telegram con `projectai-telegram` de KobaNet
  (`KRADAR_TELEGRAM_CMD`, con una regla de `doas` para el usuario `kradar`), con el enlace al mapa.
- **App 0.10.0:** el coche se dibuja como su vehículo (coche monovolumen, furgoneta o moto, en su color) en el radar,
  en la lista del radar y en «Personas», donde tiene su propia sección «Vehículo» encima de los grupos. Su ficha: si
  está aparcado o en marcha, de cuándo es la posición, la batería del GPS, «Ver en el mapa», el interruptor «Avisarme
  si se mueve sin mí», el nombre, el icono y el color. No sale en los avisos de cercanía ni al añadir gente a un grupo,
  y no pone el GPS del móvil en rápido aunque esté a menos de 1 km. El aviso llega por un canal propio («Coche») que
  vibra más; tocarlo abre el mapa.
- App 0.10.1 (servidor: migración 7): el coche está **siempre en un grupo de vehículos** del dueño («Vehículos», se
  crea solo y se le puede cambiar el nombre; `groups.vehicles = 1`): nadie entra, sale ni lo borra, y no admite
  invitaciones. Sale primero en «Personas» y tiene su chip en el radar; **«Todos» es solo gente** (el coche sale con su
  grupo o elegido él solo). Se dibuja sin círculo ni halo, solo la silueta. `/friends` trae su posición en `tracker`
  (para «Ver en el mapa»). Y en general: la invitación a un grupo enseña quién está dentro antes de aceptar
  (`member_names` en `/group-requests`).

### Administración

`https://radar.<dominio>/admin` (servidor: `k_radar/admin.py` y `admin.html`), detrás de Authelia: Caddy (KobaNet)
lo pasa por `forward_auth`, que añade `Remote-User`, y K-Radar solo contesta `/admin` con esa cabecera (en el resto del
dominio Caddy la quita). No hay lista de administradores en K-Radar: entra quien deje pasar Authelia. Desde la página:

- **Usuarios**: cuándo entraron, cuándo se les vio, con quién están emparejados y en qué grupos. **Revocar** borra la
  cuenta (de todos los radares, parejas, grupos y avisos; su móvil deja de funcionar; sus grupos pasan al miembro más
  antiguo y sus GPS se van con él) y avisa a quienes le veían para que rehagan sus geovallas. **Nombre**, para
  cambiárselo.
- **Grupos**: sacar a cualquiera o borrar el grupo (no los de vehículos).
- **Códigos de invitación pendientes**: quién los hizo y para qué; anularlos.

---

## 8. Convenciones

- Código y comentarios en inglés; textos de la app en español.
- Commits pequeños por funcionalidad.
- Configuración (URLs, radios, intervalos) en un solo sitio, no repartida por el código.
- Nada de dependencias pesadas en el servidor: tiene que ir holgado en 2 GB de RAM.
- Se puede instalar, modificar y reiniciar en el VPS sin preguntar, pero todo cambio en el VPS
  va también al repo de KobaNet (y a su `install.sh` si hace falta), y la copia de seguridad
  automática del VPS tiene que cubrir lo nuevo (base de datos, config, datos de ntfy).
- Estructura del repo: `server/` (FastAPI), `app/` (Android) y `sim/` (simulador).
- Esta especificación se ajusta durante el desarrollo: si una fase demuestra que algo no
  funciona como se pensó, se cambia aquí antes de seguir.

## 9. Fuera de alcance (por ahora)

- iOS.
- Historial o mapa de recorridos.
- Chat entre usuarios.
- UWB.
