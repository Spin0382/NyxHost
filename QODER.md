# ServerBox: notes for agents

## Test device: use the `android` CLI, not `adb`

Drive the app on the connected device with the Android CLI (`android`, installed at
`~/.local/bin/android` on the development machine). The `android-cli` skill has the
command details.

```bash
android layout --flat                       # screen tree as JSON
android input tap 'desc=/^Nuevo servidor$/' # tap by selector, no coordinates
android input scroll 'scrollable=true' --dir=down --speed=700
android screen capture -o /tmp/pantalla.png
android install app/build/outputs/apk/release/app-release.apk   # delta install
```

Why, measured on this project with a Redmi 9A (MIUI, Android 10):

- **`uiautomator dump` lies on this device.** It reported `bounds="[0,0][0,0]"` on the
  FAB and on the wizard CTA, which led to filing an accessibility defect twice that
  does not exist: `android layout` gives `[608,1488][656,1536]` and
  `[248,1502][473,1542]` and zero nodes with empty bounds. The dump also fails
  intermittently and sometimes leaves no file behind.
- **Do not guess coordinates.** `adb shell input tap <x> <y>` failed several times
  because the position was estimated by eye from a capture. A selector removes the guess.
- Selectors are case-insensitive substrings: anchor with a regex
  (`txt=/^Guardar cambios$/`) when you want an exact match.
- A fixed CTA outside the scrollable container is not found with `--until` on the
  `ScrollView`; find the node instead of scrolling blindly.

`adb` is still useful for what the CLI does not cover: `adb devices` (serials),
`dumpsys meminfo`, `am force-stop`.

## `targetSdk = 28` is structural

Do not raise it. Android 10+ blocks `exec()` of files in the app's writable data
directory from target 29 on, and the Termux runtimes (java/mono/pumpkin) run from
there. Termux does the same. Any proposal to migrate to AGP 9, `compileSdk` 36 or
mandatory edge-to-edge has to reckon with this constraint, so read the README first.

## Optimise without changing what the user sees

When performance work is requested, do not touch anything visual. The painting
decisions are documented in [docs/performance-and-theme.md](docs/performance-and-theme.md)
and in the KDoc of `ui/theme/`.
