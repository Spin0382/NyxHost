# Rendimiento y tema

Decisiones de rendimiento que son decisiones, no descuidos, y el esquema visual propio.

## Rendimiento

- El halo de las esquinas (`ui/theme/Glow.kt`) es un degradado radial, **no** un
  desenfoque: `Modifier.blur()` se apoya en `RenderEffect` y exige API 31, así que con
  `minSdk = 26` no pintaría nada en Android 8-11. Los dos `Brush` se construyen una vez en
  un `DrawModifierNode` y cada relleno se recorta a la caja de su gradiente.
- Nada de disco en el hilo de UI: el índice se precarga en IO desde `Application`, y al
  guardar se actualizan el cache y el `StateFlow` al instante mientras el `servers.json` se
  escribe después en IO (`ServerRepository.stageSave()` / `flush()`).
- Las listas largas van virtualizadas con `key` y `contentType`; las cortas (1-10
  elementos) son `Row`/`Column` normales, para no pagar la virtualización.
- Fechas y tamaños se precalculan en el modelo (`Formatting.kt`, `FileEntry.subtitle`): las
  filas no formatean en composición y el `SimpleDateFormat` es un singleton.

## Tema

Esquema oscuro propio ("Nyx") generado en OKLCH con paletas tonales: ciruela como
`primary` y menta como `tertiary`, con los 30 roles de Material 3 definidos (un esquema
parcial deja filtrar los morados por defecto de la baseline en `surfaceContainer`,
`outlineVariant` e `inverse*`). Tipografía **Google Sans** y **Google Sans Code**, incluidas
en el APK bajo SIL OFL (`app/licenses/`). `ui/theme/Motion.kt` fija los tokens de movimiento
*emphasized* de M3, que `MotionScheme` aún no expone en la versión de material3 del BOM.
