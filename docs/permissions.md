# Permissions

What NyxHost asks Android for, and why. The list below matches `AndroidManifest.xml`.

- `FOREGROUND_SERVICE` with `FOREGROUND_SERVICE_SPECIAL_USE` and
  `FOREGROUND_SERVICE_DATA_SYNC`: keep servers running in the background behind a
  visible notification. The service declares both types in the manifest.
- `WAKE_LOCK`: keep the device awake while players are connected.
- `INTERNET` and `ACCESS_NETWORK_STATE`: downloads only. Server jars come from
  PaperMC, Purpur, Mojang, Fabric, Forge, NeoForge and Pumpkin (GitHub); runtimes
  come from the Termux apt repository; content comes from Modrinth and terraria.org;
  the playit tunnel talks to playit.gg.
- `POST_NOTIFICATIONS` (Android 13+): requested on first launch from `MainActivity`.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`: opt-in. The server screen can ask for the
  exemption with a dialog ("Keep the server active"). Accepting it stops MIUI and
  similar battery savers from freezing the process with players online.
