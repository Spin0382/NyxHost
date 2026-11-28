//! Termux .deb extraction behind com.serverbox.runtime.DebExtractor.
//!
//! A .deb is an `ar` archive whose `data.tar.{xz,gz}` holds a tarball rooted at
//! `data/data/com.termux/files/`; that root is mapped onto the app-private prefix so
//! Termux-built binaries (OpenJDK, Mono) run from our own directory.

use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::os::unix::fs::PermissionsExt;
use std::path::{Component, Path, PathBuf};

const TERMUX_PREFIX: &str = "data/data/com.termux/files/";

/// Extracts `deb` into `prefix`, returning the number of entries written.
pub fn extract(deb: &Path, prefix: &Path) -> Result<usize, String> {
    let mut archive = File::open(deb).map_err(|e| format!("No se pudo abrir {deb:?}: {e}"))?;
    let mut magic = [0u8; 8];
    if archive.read_exact(&mut magic).is_err() || &magic != b"!<arch>\n" {
        return Err("No es un .deb válido".to_string());
    }
    let length = archive.metadata().map_err(|e| e.to_string())?.len();
    loop {
        let position = archive.stream_position().map_err(|e| e.to_string())?;
        if position >= length {
            return Err("El .deb no contiene data.tar".to_string());
        }
        let mut header = [0u8; 60];
        archive.read_exact(&mut header).map_err(|_| "El .deb está truncado".to_string())?;
        let name = String::from_utf8_lossy(&header[0..16]).trim_end_matches([' ', '/']).to_string();
        let size: u64 = String::from_utf8_lossy(&header[48..58]).trim().parse().unwrap_or(0);
        let start = archive.stream_position().map_err(|e| e.to_string())?;
        if name.starts_with("data.tar") {
            archive.seek(SeekFrom::Start(start)).map_err(|e| e.to_string())?;
            return extract_data(&mut archive, &name, size, prefix);
        }
        // ar entries are even-padded.
        archive
            .seek(SeekFrom::Start(start + size + (size & 1)))
            .map_err(|e| e.to_string())?;
    }
}

fn extract_data(source: &mut File, name: &str, size: u64, prefix: &Path) -> Result<usize, String> {
    let raw = source.take(size);
    let reader: Box<dyn Read> = if name.ends_with(".xz") {
        Box::new(xz2::read::XzDecoder::new(raw))
    } else if name.ends_with(".gz") {
        Box::new(flate2::read::GzDecoder::new(raw))
    } else {
        Box::new(raw)
    };
    fs::create_dir_all(prefix).map_err(|e| e.to_string())?;
    let mut tar = tar::Archive::new(reader);
    let mut written = 0usize;
    for entry in tar.entries().map_err(|e| e.to_string())? {
        let mut entry = entry.map_err(|e| e.to_string())?;
        let path = entry.path().map_err(|e| e.to_string())?.into_owned();
        // Anything outside the prefix (../ or an absolute path) is skipped, not trusted.
        if resolve(prefix, &path).is_none() {
            continue;
        }
        let target = resolve(prefix, &path).expect("checked above");
        let mode = entry.header().mode().unwrap_or(0o600);
        let kind = entry.header().entry_type();
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        if kind.is_dir() {
            fs::create_dir_all(&target).map_err(|e| e.to_string())?;
            let _ = fs::set_permissions(&target, fs::Permissions::from_mode(0o700));
        } else if kind.is_symlink() {
            let link = entry
                .link_name()
                .map_err(|e| e.to_string())?
                .map(|l| l.to_string_lossy().to_string())
                .unwrap_or_default();
            // A dangling link would make symlink(2) fail, so replace whatever is there.
            let _ = fs::remove_file(&target);
            let link_target = patch_link(&link, prefix);
            if link_target.as_os_str().is_empty() {
                return Err(format!("Enlace sin destino para {path:?}"));
            }
            std::os::unix::fs::symlink(&link_target, &target)
                .map_err(|e| format!("{target:?} -> {link_target:?}: {e}"))?;
        } else if kind.is_hard_link() {
            let source_path = entry
                .link_name()
                .map_err(|e| e.to_string())?
                .and_then(|l| resolve(prefix, &l));
            match source_path {
                Some(source_path) => {
                    let _ = fs::remove_file(&target);
                    fs::hard_link(&source_path, &target).map_err(|e| e.to_string())?;
                }
                None => continue,
            }
        } else {
            // A dangling symlink left by another package would swallow the write.
            if fs::symlink_metadata(&target).map(|m| m.file_type().is_symlink()).unwrap_or(false) {
                let _ = fs::remove_file(&target);
            }
            let mut file = File::create(&target).map_err(|e| e.to_string())?;
            std::io::copy(&mut entry, &mut file).map_err(|e| e.to_string())?;
            let perm = if mode & 0o111 != 0 { 0o700 } else { 0o600 };
            fs::set_permissions(&target, fs::Permissions::from_mode(perm))
                .map_err(|e| e.to_string())?;
        }
        written += 1;
    }
    Ok(written)
}

/// Maps an archive path onto `prefix`, rejecting anything that escapes it.
pub fn resolve(prefix: &Path, entry: &Path) -> Option<PathBuf> {
    let mut relative = PathBuf::new();
    for component in entry.components() {
        match component {
            Component::Normal(part) => relative.push(part),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => return None,
        }
    }
    let text = relative.to_string_lossy().to_string();
    let stripped = text.strip_prefix(TERMUX_PREFIX).unwrap_or(&text);
    if stripped.is_empty() {
        return None;
    }
    Some(prefix.join(stripped))
}

/// Termux symlinks may point into /data/data/com.termux/files; repoint them to our prefix.
fn patch_link(link: &str, prefix: &Path) -> PathBuf {
    match link.strip_prefix('/').and_then(|l| l.strip_prefix(TERMUX_PREFIX)) {
        Some(rest) => prefix.join(rest),
        None => PathBuf::from(link),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    fn tmpdir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("serverbox-deb-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    /// Builds a real .deb: ar wrapper around `data.tar.xz`.
    fn build_deb(entries: &[(&str, &[u8], u32)]) -> PathBuf {
        let mut tar_bytes = Vec::new();
        {
            let mut builder = tar::Builder::new(&mut tar_bytes);
            for (path, body, mode) in entries {
                let mut header = tar::Header::new_gnu();
                header.set_size(body.len() as u64);
                header.set_mode(*mode);
                header.set_cksum();
                builder.append_data(&mut header, path, *body).unwrap();
            }
            // A directory and a symlink using an absolute Termux path.
            let mut header = tar::Header::new_gnu();
            header.set_entry_type(tar::EntryType::Symlink);
            header.set_size(0);
            header.set_mode(0o777);
            header.set_cksum();
            builder
                .append_link(
                    &mut header,
                    "data/data/com.termux/files/usr/bin/linked",
                    "/data/data/com.termux/files/usr/bin/tool",
                )
                .unwrap();
            builder.finish().unwrap();
        }
        let mut xz_bytes = Vec::new();
        {
            let mut encoder = xz2::write::XzEncoder::new(&mut xz_bytes, 6);
            encoder.write_all(&tar_bytes).unwrap();
            encoder.finish().unwrap();
        }
        let mut deb = Vec::new();
        deb.extend_from_slice(b"!<arch>\n");
        for (name, body) in [("debian-binary", b"2.0\n".to_vec()), ("data.tar.xz", xz_bytes)] {
            let header = format!("{:<16}{:<12}{:<6}{:<6}{:<8}{:<10}`\n", name, "0", "0", "0", "100644", body.len());
            deb.extend_from_slice(header.as_bytes());
            deb.extend_from_slice(&body);
            if body.len() % 2 == 1 {
                deb.push(b'\n');
            }
        }
        let path = tmpdir("build").join("pkg.deb");
        fs::write(&path, deb).unwrap();
        path
    }

    #[test]
    fn extracts_files_dirs_and_symlinks() {
        let deb = build_deb(&[
            ("data/data/com.termux/files/usr/bin/tool", b"#!/bin/sh\n", 0o755),
            ("data/data/com.termux/files/usr/share/doc/readme", b"hola", 0o644),
        ]);
        let prefix = tmpdir("extract").join("prefix");
        let written = extract(&deb, &prefix).unwrap();
        assert_eq!(written, 3);

        let tool = prefix.join("usr/bin/tool");
        assert_eq!(fs::read(&tool).unwrap(), b"#!/bin/sh\n");
        assert_ne!(fs::metadata(&tool).unwrap().permissions().mode() & 0o100, 0);
        let readme = prefix.join("usr/share/doc/readme");
        assert_eq!(fs::read(&readme).unwrap(), b"hola");
        assert_eq!(fs::metadata(&readme).unwrap().permissions().mode() & 0o100, 0);

        // The absolute Termux symlink is repointed into our own prefix.
        let link = prefix.join("usr/bin/linked");
        assert_eq!(fs::read_link(&link).unwrap(), tool);
    }

    #[test]
    fn replaces_a_dangling_symlink() {
        let prefix = tmpdir("dangling").join("prefix");
        fs::create_dir_all(prefix.join("usr/bin")).unwrap();
        std::os::unix::fs::symlink("/nowhere", prefix.join("usr/bin/tool")).unwrap();
        let deb = build_deb(&[("data/data/com.termux/files/usr/bin/tool", b"nuevo", 0o755)]);
        extract(&deb, &prefix).unwrap();
        assert_eq!(fs::read(prefix.join("usr/bin/tool")).unwrap(), b"nuevo");
    }

    #[test]
    fn rejects_paths_escaping_the_prefix() {
        let prefix = Path::new("/data/app/prefix");
        assert_eq!(resolve(prefix, Path::new("../etc/passwd")), None);
        assert_eq!(resolve(prefix, Path::new("data/data/com.termux/files/../../x")), None);
        assert_eq!(resolve(prefix, Path::new("/etc/passwd")), None);
        assert_eq!(resolve(prefix, Path::new("./data/data/com.termux/files/usr/bin/sh")),
            Some(prefix.join("usr/bin/sh")));
    }
}
