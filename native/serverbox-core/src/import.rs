//! SAF imports behind com.serverbox.ui.AppViewModel.
//!
//! Kotlin opens the document, detaches the descriptor and hands the raw fd over; the copy
//! happens here so a 100 MB jar never allocates JVM-heap buffers. The fd ownership moves
//! with the call, so it is always closed (a leaked fd would break later picks).

use std::ffi::c_int;
use std::fs::File;
use std::os::unix::io::FromRawFd;
use std::path::Path;

/// Copies the file open on `fd` into `dest`, returning the bytes written.
pub fn import_fd(fd: c_int, dest: &Path) -> Result<u64, String> {
    if fd < 0 {
        return Err("Descriptor inválido".to_string());
    }
    // Owns the descriptor from here: closing on drop happens even on error paths.
    let mut source = unsafe { File::from_raw_fd(fd) };
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let mut target = File::create(dest).map_err(|e| e.to_string())?;
    let copied = std::io::copy(&mut source, &mut target);
    drop(target);
    match copied {
        Ok(bytes) => Ok(bytes),
        Err(err) => {
            // A half-written file would look like a valid addon to the user.
            let _ = std::fs::remove_file(dest);
            Err(format!("Copia fallida: {err}"))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::import_fd;
    use std::io::Write;
    use std::os::unix::io::IntoRawFd;
    use std::path::Path;

    #[test]
    fn copies_the_descriptor_into_the_destination() {
        let dir = std::env::temp_dir().join(format!("serverbox-import-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("mods")).unwrap();

        let source_path = dir.join("picked.jar");
        {
            let mut source = std::fs::File::create(&source_path).unwrap();
            source.write_all(b"contenido-de-prueba").unwrap();
        }
        let fd = std::fs::File::open(&source_path).unwrap().into_raw_fd();
        let dest = dir.join("mods/copiado.jar");

        let written = import_fd(fd, &dest).unwrap();

        assert_eq!(written, 19);
        assert_eq!(std::fs::read(&dest).unwrap(), b"contenido-de-prueba");
    }

    #[test]
    fn a_bad_descriptor_is_reported_not_aborted() {
        assert!(import_fd(-1, Path::new("/tmp/nada")).is_err());
    }
}
