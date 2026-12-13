# Storage and cold start

Where everything lives, and why the server index survives a power cut.

## Storage map

```
<filesDir>/servers/   servers.json index (+ .bak and .corrupt) and one folder per server
<filesDir>/prefix/    OpenJDK and Mono installed from the Termux repository
<filesDir>/cache/     downloaded .deb files, the chosen apt mirror, Terraria zips in transit
<filesDir>/run.pids   pid + kernel start time of each live process group, for orphan reaping
<filesDir>/playit/    playit binary and tunnel state
```

## Index writes

The index lives in `<filesDir>/servers/servers.json` and is owned by the Rust core
(`native/serverbox-core/src/repo.rs`). Each save keeps the previous complete index as
`servers.json.bak`, writes the new content to a temporary file and renames it over the
old one. If a power cut truncates the file, the next launch copies the damaged index to
`servers.json.corrupt`, restores the `.bak` and rebuilds the list from there. Starting
with an empty list instead would overwrite every server on the next save, so the
recovery path never does that.

`run.pids` is written by `OrphanTracker` in Kotlin. If the app is killed (low memory,
crash), the next launch compares each recorded pid against `/proc/<pid>/stat` field 22,
the kernel start time. Pids get reused, so a group is only killed when both match.
