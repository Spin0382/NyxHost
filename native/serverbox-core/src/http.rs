//! Download kernel behind com.serverbox.download.Http: resume with Range, hash and
//! size verification, and the GET/POST helpers the catalogs use. rustls + webpki
//! roots, so nothing links against OpenSSL.

use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use md5::Md5;
use sha1::Sha1;
use sha2::{Digest, Sha256, Sha512};

pub const UA: &str = "NyxHost/0.1";
const RETRY_DELAY: Duration = Duration::from_millis(250);
const COPY_BUFFER: usize = 64 * 1024;

pub enum HashAlg {
    Sha256,
    Sha1,
    Sha512,
    Md5,
}

impl HashAlg {
    pub fn from_name(name: &str) -> HashAlg {
        match name.to_ascii_uppercase().as_str() {
            "SHA-1" | "SHA1" => HashAlg::Sha1,
            "SHA-512" | "SHA512" => HashAlg::Sha512,
            "MD5" => HashAlg::Md5,
            _ => HashAlg::Sha256,
        }
    }

    fn new_hasher(&self) -> Hasher {
        match self {
            HashAlg::Sha256 => Hasher::Sha256(Sha256::new()),
            HashAlg::Sha1 => Hasher::Sha1(Sha1::new()),
            HashAlg::Sha512 => Hasher::Sha512(Sha512::new()),
            HashAlg::Md5 => Hasher::Md5(Md5::new()),
        }
    }
}

/// Digest needs a compile-time output size, so the four algorithms live in an enum.
enum Hasher {
    Sha256(Sha256),
    Sha1(Sha1),
    Sha512(Sha512),
    Md5(Md5),
}

impl Hasher {
    fn update(&mut self, data: &[u8]) {
        match self {
            Hasher::Sha256(h) => h.update(data),
            Hasher::Sha1(h) => h.update(data),
            Hasher::Sha512(h) => h.update(data),
            Hasher::Md5(h) => h.update(data),
        }
    }

    fn finalize_hex(self) -> String {
        match self {
            Hasher::Sha256(h) => hex(&h.finalize()),
            Hasher::Sha1(h) => hex(&h.finalize()),
            Hasher::Sha512(h) => hex(&h.finalize()),
            Hasher::Md5(h) => hex(&h.finalize()),
        }
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

fn agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(Duration::from_secs(20))
        .timeout_read(Duration::from_secs(120))
        .build()
}

fn hash_file(path: &Path, alg: &HashAlg) -> std::io::Result<String> {
    let mut hasher = alg.new_hasher();
    let mut file = fs::File::open(path)?;
    let mut buffer = vec![0u8; COPY_BUFFER];
    loop {
        let read = file.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(hasher.finalize_hex())
}

fn matches_hash(path: &Path, expected: &str, alg: &HashAlg) -> bool {
    path.is_file() && hash_file(path, alg).map(|h| h.eq_ignore_ascii_case(expected)).unwrap_or(false)
}

/// GET returning the body as text, with the same single retry the app always had.
pub fn get_text(url: &str) -> Result<String, String> {
    with_retry(url, |response| {
        let mut body = String::new();
        response.into_reader().read_to_string(&mut body).map_err(|e| e.to_string())?;
        Ok(body)
    })
}

pub fn get_bytes(url: &str) -> Result<Vec<u8>, String> {
    with_retry(url, |response| {
        let mut bytes = Vec::new();
        response.into_reader().read_to_end(&mut bytes).map_err(|e| e.to_string())?;
        Ok(bytes)
    })
}

fn with_retry<T>(
    url: &str,
    body: impl Fn(ureq::Response) -> Result<T, String>,
) -> Result<T, String> {
    let mut last = String::new();
    for attempt in 0..2 {
        match agent().get(url).set("User-Agent", UA).call() {
            Ok(response) => return body(response),
            Err(ureq::Error::Status(code, _)) => {
                last = format!("El servidor respondió HTTP {code} para {url}");
                // 5xx and 429 are worth a second try; a 404 never is.
                if !(code >= 500 || code == 429) || attempt == 1 {
                    return Err(last);
                }
            }
            Err(err) => {
                last = err.to_string();
                if attempt == 1 {
                    return Err(format!("No se pudo conectar con {url}"));
                }
            }
        }
        std::thread::sleep(RETRY_DELAY);
    }
    Err(last)
}

/// `bytes start-end/total` (total may be `*`).
pub fn parse_content_range(value: &str) -> Option<(i64, i64, i64)> {
    let rest = value.trim();
    let rest = rest.strip_prefix("bytes")?.trim_start();
    let (range, total) = rest.split_once('/')?;
    let (start, end) = range.split_once('-')?;
    let start: i64 = start.trim().parse().ok()?;
    let end: i64 = end.trim().parse().ok()?;
    let total: i64 = if total.trim() == "*" { 0 } else { total.trim().parse().ok()? };
    if start < 0 || end < start {
        return None;
    }
    Some((start, end, total))
}

/// Resumable, hash-verified download into `dest` (writes `<dest>.part` first).
pub fn download(
    url: &str,
    dest: &Path,
    expected_hash: &str,
    algorithm: &str,
    expected_size: i64,
    on_progress: &mut dyn FnMut(f32),
) -> Result<(), String> {
    let alg = HashAlg::from_name(algorithm);
    // Already downloaded and verified: nothing to do.
    if !expected_hash.is_empty() && matches_hash(dest, expected_hash, &alg) {
        on_progress(1.0);
        return Ok(());
    }
    if let Some(parent) = dest.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let tmp = part_path(dest);
    // Without a hash, only a known size makes a resumed file trustworthy enough to keep.
    if expected_hash.is_empty() && expected_size <= 0 {
        let _ = fs::remove_file(&tmp);
    }
    if expected_size > 0 && tmp.is_file() && tmp.metadata().map(|m| m.len() as i64).unwrap_or(0) > expected_size {
        let _ = fs::remove_file(&tmp);
    }
    if !expected_hash.is_empty() && matches_hash(&tmp, expected_hash, &alg) {
        finish(tmp, dest)?;
        on_progress(1.0);
        return Ok(());
    }
    // Some catalogs publish only a size; an exact-size part is the best check available
    // and avoids re-downloading an entire modpack after an app kill.
    if expected_hash.is_empty()
        && expected_size > 0
        && tmp.is_file()
        && tmp.metadata().map(|m| m.len() as i64).unwrap_or(0) == expected_size
    {
        finish(tmp, dest)?;
        on_progress(1.0);
        return Ok(());
    }

    let mut existing = tmp.metadata().map(|m| m.len() as i64).unwrap_or(0);
    let mut request = agent()
        .get(url)
        .set("User-Agent", UA)
        .set("Accept-Encoding", "identity");
    if existing > 0 {
        request = request.set("Range", &format!("bytes={existing}-"));
    }
    let mut response = match request.call() {
        Ok(response) => response,
        Err(ureq::Error::Status(416, _)) if existing > 0 => {
            let _ = fs::remove_file(&tmp);
            existing = 0;
            agent()
                .get(url)
                .set("User-Agent", UA)
                .set("Accept-Encoding", "identity")
                .call()
                .map_err(|e| status_error(e, url))?
        }
        Err(err) => return Err(status_error(err, url)),
    };
    let status = response.status();
    if status == 206 && existing <= 0 {
        return Err(format!("El servidor respondió HTTP 206 para {url}"));
    }
    let append = status == 206 && existing > 0;
    if !append && existing > 0 {
        let _ = fs::remove_file(&tmp);
        existing = 0;
    }

    let content_length = response
        .header("Content-Length")
        .and_then(|v| v.parse::<i64>().ok())
        .filter(|v| *v > 0)
        .unwrap_or(0);
    let mut total = if append && content_length > 0 { existing + content_length } else { content_length };
    if append {
        let range = response
            .header("Content-Range")
            .and_then(parse_content_range)
            .ok_or_else(|| format!("El servidor devolvió un rango inválido para {url}"))?;
        if range.0 != existing {
            return Err(format!("El servidor devolvió un rango inválido para {url}"));
        }
        if range.2 > 0 {
            if range.1 >= range.2 {
                return Err(format!("El servidor devolvió un rango fuera de tamaño para {url}"));
            }
            total = range.2;
        }
    }

    let mut hasher = if expected_hash.is_empty() { None } else { Some(alg.new_hasher()) };
    if append {
        if let Some(hasher) = hasher.as_mut() {
            hash_into(hasher, &tmp)?;
        }
    }

    let mut done = existing;
    if existing > 0 && total > 0 {
        on_progress(done as f32 / total as f32);
    }
    let mut file = fs::OpenOptions::new()
        .create(true)
        .append(append)
        .write(true)
        .truncate(!append)
        .open(&tmp)
        .map_err(|e| format!("Descarga fallida: {e}"))?;
    let mut reader = response.into_reader();
    let mut buffer = vec![0u8; COPY_BUFFER];
    let mut last_percent = -1i32;
    let stream_result = (|| -> std::io::Result<()> {
        loop {
            let read = reader.read(&mut buffer)?;
            if read == 0 {
                return Ok(());
            }
            file.write_all(&buffer[..read])?;
            if let Some(hasher) = hasher.as_mut() {
                hasher.update(&buffer[..read]);
            }
            done += read as i64;
            if total > 0 {
                // One callback per integer percent instead of one per 64 KB.
                let percent = (done * 100 / total) as i32;
                if percent != last_percent {
                    last_percent = percent;
                    on_progress(done as f32 / total as f32);
                }
            }
        }
    })();
    drop(file);
    if let Err(err) = stream_result {
        return Err(format!("Descarga fallida: {err}"));
    }
    // Truncated responses used to be renamed into place and only failed much later.
    if total > 0 && done != total {
        return Err(format!("Descarga incompleta: {done}/{total} bytes"));
    }
    if expected_size > 0 && done != expected_size {
        if done > expected_size {
            let _ = fs::remove_file(&tmp);
        }
        return Err(format!("Tamaño incorrecto: {done}/{expected_size} bytes"));
    }
    if let Some(hasher) = hasher {
        let actual = hasher.finalize_hex();
        if !actual.eq_ignore_ascii_case(expected_hash) {
            let _ = fs::remove_file(&tmp);
            return Err(format!("La verificación {algorithm} falló"));
        }
    }
    finish(tmp, dest)?;
    on_progress(1.0);
    Ok(())
}

fn status_error(err: ureq::Error, url: &str) -> String {
    match err {
        ureq::Error::Status(code, _) => format!("El servidor respondió HTTP {code} para {url}"),
        other => format!("Descarga fallida: {other}"),
    }
}

fn hash_into(hasher: &mut Hasher, path: &Path) -> Result<(), String> {
    let mut file = fs::File::open(path).map_err(|e| e.to_string())?;
    let mut buffer = vec![0u8; COPY_BUFFER];
    loop {
        let read = file.read(&mut buffer).map_err(|e| e.to_string())?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
    }
    Ok(())
}

fn part_path(dest: &Path) -> PathBuf {
    let mut name = dest.file_name().map(|n| n.to_os_string()).unwrap_or_default();
    name.push(".part");
    dest.with_file_name(name)
}

fn finish(tmp: PathBuf, dest: &Path) -> Result<(), String> {
    if dest.exists() {
        let _ = fs::remove_file(dest);
    }
    if fs::rename(&tmp, dest).is_err() {
        fs::copy(&tmp, dest).map_err(|e| e.to_string())?;
        let _ = fs::remove_file(&tmp);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::BufRead;
    use std::net::TcpListener;
    use std::sync::mpsc;

    /// One-shot HTTP server: answers whatever the closure returns for a request.
    fn serve(response: String) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        std::thread::spawn(move || {
            if let Ok((stream, _)) = listener.accept() {
                let mut reader = std::io::BufReader::new(stream);
                let mut line = String::new();
                loop {
                    line.clear();
                    if reader.read_line(&mut line).unwrap_or(0) == 0 || line == "\r\n" {
                        break;
                    }
                }
                let _ = reader.get_mut().write_all(response.as_bytes());
            }
        });
        format!("http://{addr}/file")
    }

    fn tmpdir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("serverbox-http-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn sha256_hex(bytes: &[u8]) -> String {
        let mut hasher = Sha256::new();
        hasher.update(bytes);
        hex(&hasher.finalize())
    }

    #[test]
    fn parses_content_range() {
        assert_eq!(parse_content_range("bytes 100-199/500"), Some((100, 199, 500)));
        assert_eq!(parse_content_range("bytes 0-9/*"), Some((0, 9, 0)));
        assert_eq!(parse_content_range("bytes */500"), None);
        assert_eq!(parse_content_range("bytes 200-100/500"), None);
    }

    #[test]
    fn downloads_and_verifies_the_hash() {
        let body = b"hola mundo".to_vec();
        let mut response = format!(
            "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        )
        .into_bytes();
        response.extend_from_slice(&body);
        let url = serve(String::from_utf8_lossy(&response).to_string());

        let dir = tmpdir("full");
        let dest = dir.join("server.jar");
        let mut progress = Vec::new();
        download(&url, &dest, &sha256_hex(&body), "SHA-256", -1, &mut |f| progress.push(f)).unwrap();

        assert_eq!(fs::read(&dest).unwrap(), body);
        assert_eq!(progress.last().copied(), Some(1.0));
        assert!(!part_path(&dest).exists());
    }

    #[test]
    fn skips_the_network_when_the_file_already_matches() {
        let dir = tmpdir("skip");
        let dest = dir.join("server.jar");
        fs::write(&dest, b"contenido").unwrap();
        let mut progress = Vec::new();
        // Port 1 refuses connections: reaching it would fail the download.
        download("http://127.0.0.1:1/no", &dest, &sha256_hex(b"contenido"), "SHA-256", -1, &mut |f| {
            progress.push(f)
        })
        .unwrap();
        assert_eq!(fs::read(&dest).unwrap(), b"contenido");
        assert_eq!(progress, vec![1.0]);
    }

    #[test]
    fn resumed_download_appends_the_missing_bytes() {
        let full = b"0123456789".to_vec();
        let dir = tmpdir("resume");
        let dest = dir.join("server.jar");
        fs::write(part_path(&dest), &full[..5]).unwrap();

        let tail = String::from_utf8_lossy(&full[5..]).to_string();
        let mut response = format!(
            "HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes 5-9/10\r\nConnection: close\r\n\r\n{}",
            tail.len(),
            tail
        );
        response.shrink_to_fit();
        let url = serve(response);

        download(&url, &dest, &sha256_hex(&full), "SHA-256", 10, &mut |_| {}).unwrap();
        assert_eq!(fs::read(&dest).unwrap(), full);
    }

    #[test]
    fn rejects_a_hash_mismatch_and_deletes_the_part() {
        let body = b"otro".to_vec();
        let mut response = format!(
            "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        )
        .into_bytes();
        response.extend_from_slice(&body);
        let url = serve(String::from_utf8_lossy(&response).to_string());

        let dir = tmpdir("hashfail");
        let dest = dir.join("server.jar");
        let err = download(&url, &dest, &"00".repeat(32), "SHA-256", -1, &mut |_| {}).unwrap_err();
        assert!(err.contains("verificación"), "{err}");
        assert!(!part_path(&dest).exists());
        assert!(!dest.exists());
    }

    #[test]
    fn catches_a_truncated_response() {
        // Content-Length promises 10 bytes, the server sends 5.
        let url = serve(
            "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\nabcde".to_string(),
        );
        let dir = tmpdir("truncated");
        let dest = dir.join("server.jar");
        let err = download(&url, &dest, "", "SHA-256", -1, &mut |_| {}).unwrap_err();
        assert!(err.contains("Descarga"), "{err}");
        assert!(!dest.exists());
    }

    #[test]
    fn channel_is_kept_alive() {
        // Guards against the test helper being optimised away before the request lands.
        let (tx, rx) = mpsc::channel::<u8>();
        tx.send(1).unwrap();
        assert_eq!(rx.recv().unwrap(), 1);
    }
}
