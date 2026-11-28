<h1 align="center">🌙 NyxHost</h1>

<p align="center"><b>Convierte tu Android en un servidor de Minecraft y Terraria, sin PC y sin abrir puertos.</b></p>

<p align="center"><img src="nyxhost.svg" alt="Tu móvil lo hostea: un botón de iniciar alimenta a NyxHost, que instala el runtime con un toque, sostiene la consola en vivo, abre el túnel a cualquier red y aguanta en segundo plano" width="900"></p>

<p align="center">Works with<br>
<a href="https://developer.android.com"><img alt="Android" src="https://img.shields.io/badge/Android-3DDC84?logo=android&logoColor=white"></a>
<a href="https://kotlinlang.org"><img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white"></a>
<a href="https://developer.android.com/jetpack/compose"><img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white"></a></p>

NyxHost convierte un móvil Android en la casa de tus servidores: los instala, los arranca,
los vigila y te los abre al mundo.

<p align="center">📦<br><b>Se instala solo</b><br>Runtime y archivos del servidor con un toque: OpenJDK y Mono caen del repo apt de Termux, el jar del sabor que elijas de su fuente oficial.</p>

<p align="center">🎮<br><b>Ocho sabores y Terraria</b><br>Paper, Purpur, Folia, Vanilla, Fabric, Forge, NeoForge y Pumpkin nativo; Terraria monta el build oficial de terraria.org sobre Mono.</p>

<p align="center">💻<br><b>Consola en la mano</b><br>La salida del servidor en vivo y tus comandos desde el móvil, con auto-scroll solo cuando vas al final.</p>

<p align="center">🧩<br><b>Mods sin ordenador</b><br>Busca e instala desde Modrinth, o importa .jar/.zip a mano por SAF.</p>

<p align="center">🌍<br><b>Juega desde cualquier red</b><br>Túnel playit.gg integrado: dirección pública sin tocar el router.</p>

<p align="center">🔋<br><b>Aguanta en segundo plano</b><br>Servicio foreground con notificación y wake lock; la consola retiene 2.000 líneas y 1.500.000 caracteres por servidor.</p>

<p align="center">🔒<br><b>Tus mundos se quedan contigo</b><br>Sin root, sin cuentas, sin telemetría: todo vive en el almacenamiento privado de la app.</p>

## In action

<p align="center"><img src="docs/img/pantalla-principal.jpg" alt="Pantalla principal de NyxHost con un servidor de Terraria y el panel del túnel playit" width="300"></p>

## Fit

- **Úsalo cuando** quieres un servidor de Minecraft o Terraria las 24 h en un móvil que ya
  tienes, sin PC encendido, y controlar consola, archivos y ajustes desde la palma de la mano.
- **Mira otra cosa cuando** necesitas un dedicado con hardware propio para decenas de
  jugadores, o si tu teléfono no es Android: [Anvil-MC](https://play.google.com/store/apps/details?id=com.armmc.app)
  cubre Minecraft en Play Store, y NyxHost se inspiró en él.
- **Instalación:** descarga el APK de Releases, ábrelo y acepta instalar de orígenes
  desconocidos; no hay versión en Play Store. Para compilarlo tú mismo, CONTRIBUTING lleva
  los comandos.

## Security and limits

Sin credenciales: la app no pide cuenta ni token a ningún servicio. La única pieza con
servidor externo es el túnel, y la dirección pública la emite playit.gg cuando lo activas.

- ❌ pide root
- ❌ envía telemetría o estadísticas de uso
- ❌ sube tus mundos a ningún sitio: todo queda en el almacenamiento privado de la app
- ❌ se actualiza solo

Por defecto, el permiso de ignorar las optimizaciones de batería es opt-in: al arrancar el
primer servidor sale un aviso, y aceptarlo evita que capas agresivas como MIUI congelen el
proceso con jugadores dentro. La versión de Android a la que apunta la app se queda en 28
a propósito, con el mismo motivo que Termux; el detalle vive en CONTRIBUTING.
