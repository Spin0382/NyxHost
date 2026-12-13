# Performance and theme

Why the performance choices below were made, and how the theme is put together.

## Performance

- The corner glow in `ui/theme/Glow.kt` is a radial gradient, not a blur.
  `Modifier.blur()` relies on `RenderEffect` and needs API 31, so with `minSdk = 26`
  it would draw nothing on Android 8 to 11. The two `Brush` gradients are built once
  in a `DrawModifierNode`, and each fill is clipped to its gradient box.
- No disk work on the UI thread. `ServerBoxApp` preloads the server index on IO at
  startup, and saving a config updates the cache and the `StateFlow` immediately
  while `servers.json` is written afterwards on IO (`stageSave()` / `flush()` in
  `ServerRepository`).
- Long lists use `LazyColumn` with an explicit `key` and `contentType`. Short lists
  (one to ten items) stay plain `Row`/`Column`, so they do not pay for virtualisation.
- Dates and sizes are precomputed for list models (`Formatting.kt`,
  `FileEntry.subtitle`), so rows do not format anything during composition and the
  single `SimpleDateFormat` instance is reused.

## Theme

The "Nyx" dark scheme is generated in OKLCH with tonal palettes: plum backgrounds,
an orchid primary and the brand mint kept as `tertiary`. All 30 Material 3 roles are
set explicitly, because a partial scheme lets the default baseline purples leak into
`surfaceContainer`, `outlineVariant` and the `inverse*` roles. Typography is Google
Sans and Google Sans Code, bundled in the APK under the SIL OFL
(`app/licenses/`). `ui/theme/Motion.kt` holds the emphasized Material 3 motion tokens,
which the material3 version in the Compose BOM does not expose through
`MotionScheme` yet (see the KDoc there).
