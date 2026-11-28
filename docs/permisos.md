# Permisos

Qué pide NyxHost al sistema y para qué, exactamente.

- `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` / `FOREGROUND_SERVICE_DATA_SYNC`:
  mantener los servidores vivos en segundo plano con notificación visible.
- `WAKE_LOCK`: evitar que el dispositivo duerma con jugadores conectados.
- `INTERNET` + `ACCESS_NETWORK_STATE`: Paper, Purpur, Fabric, Forge, NeoForge, Pumpkin,
  Modrinth, terraria.org, el repo de Termux y el túnel playit.
- `POST_NOTIFICATIONS` (Android 13+): pedido en el primer arranque.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`: opt-in. Al encender el primer servidor sale un
  aviso; aceptarlo evita que MIUI y similares congelen el proceso con jugadores dentro.
