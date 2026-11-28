# Almacenamiento y arranque en frío

Dónde vive cada cosa y por qué el índice de servidores no se corrompe con un corte de luz.

## Mapa de almacenamiento

```
<filesDir>/servers/   índice servers.json (+ .bak y .corrupt) y una carpeta por servidor
<filesDir>/prefix/    OpenJDK y Mono instalados desde el repo de Termux
<filesDir>/cache/     .deb descargados, mirror elegido y zips en tránsito
<filesDir>/run/       pidfiles de los procesos vivos
<filesDir>/playit/    binario y estado del túnel
```

El índice se escribe con **write-then-rename** y conserva el índice completo anterior en
`servers.json.bak`: si un corte deja el archivo truncado, la app lo copia a
`servers.json.corrupt`, recupera desde el backup y no arranca con la lista vacía (que el
siguiente guardado habría persistido encima de todos los servidores).
