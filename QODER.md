# ServerBox — notas para agentes

## Dispositivo de pruebas: usa el CLI `android`, no `adb`

Para conducir la app en el dispositivo conectado usa el CLI de Android (`android`, en
`~/.local/bin/android`). Está la skill `android-cli` con el detalle de comandos.

```bash
android layout --flat                       # árbol JSON de la pantalla
android input tap 'desc=/^Nuevo servidor$/' # tap por selector, sin coordenadas
android input scroll 'scrollable=true' --dir=down --speed=700
android screen capture -o /tmp/pantalla.png
android install app/build/outputs/apk/release/app-release.apk   # delta install
```

Motivos, medidos en este proyecto sobre el Redmi 9A (MIUI, Android 10):

- **`uiautomator dump` miente en este dispositivo.** Reportaba `bounds="[0,0][0,0]"` en el
  FAB y en el CTA del wizard, lo que llevó a registrar dos veces un defecto de accesibilidad
  que no existe: `android layout` da `[608,1488][656,1536]` y `[248,1502][473,1542]` y cero
  nodos con bounds vacíos. Además el volcado falla a veces y no deja archivo.
- **No adivines coordenadas.** `adb shell input tap <x> <y>` falló varias veces por calcular
  la posición a ojo desde la captura. El selector lo resuelve.
- Los selectores son subcadenas sin distinguir mayúsculas: ancla con regex
  (`txt=/^Guardar cambios$/`) cuando quieras coincidencia exacta.
- Un CTA fijo fuera del contenedor scrollable no se encuentra con `--until` sobre el
  `ScrollView`; busca el nodo, no hagas scroll a ciegas.

`adb` sigue vale para lo que el CLI no cubre: `adb devices` (seriales), `dumpsys meminfo`,
`am force-stop`.

## `targetSdk = 28` es estructural

No subirlo. Android 10+ bloquea `exec()` de archivos en el directorio de datos escribible
a partir de target 29, y los runtimes de Termux (java/mono/pumpkin) se ejecutan desde ahí.
Termux hace lo mismo. Cualquier propuesta de migración a AGP 9, `compileSdk` 36 o
edge-to-edge obligatorio choca con esta restricción; léase el README antes de proponerla.

## Optimización sin cambiar la apariencia

Cuando se pida rendimiento, no tocar lo que se ve. Las decisiones de pintado están
documentadas en el README (sección *Rendimiento*) y en los KDoc de `ui/theme/`.
