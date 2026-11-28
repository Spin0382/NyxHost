//! File-backed server store: the servers.json index plus one directory per server.
//! Mirrors com.serverbox.data.ServerRepository byte for byte: write-then-rename,
//! `.bak`/`.corrupt` recovery, symlink-safe directory deletion.

use crate::model::ServerConfig;
use std::fs;
use std::path::{Path, PathBuf};

pub struct Repository {
    root: PathBuf,
    cache: Option<Vec<ServerConfig>>,
}

impl Repository {
    pub fn open(root: &Path) -> std::io::Result<Repository> {
        fs::create_dir_all(root)?;
        Ok(Repository { root: root.to_path_buf(), cache: None })
    }

    pub fn list(&mut self) -> Vec<ServerConfig> {
        self.cache.clone().unwrap_or_else(|| {
            let loaded = self.load();
            self.cache = Some(loaded.clone());
            loaded
        })
    }

    /// Pre-loads the index so the first UI frame finds the cache warm.
    pub fn preload(&mut self) {
        self.list();
    }

    pub fn get(&mut self, id: &str) -> Option<ServerConfig> {
        self.list().into_iter().find(|c| c.id == id)
    }

    /// Updates only the cache; the disk write happens in [flush].
    pub fn stage_save(&mut self, config: ServerConfig) -> Result<(), String> {
        let current = self.list();
        let mut next = current;
        match next.iter_mut().find(|c| c.id == config.id) {
            Some(existing) => *existing = config,
            None => next.push(config),
        }
        self.cache = Some(next);
        Ok(())
    }

    /// Persists the cache: keep the previous index as `.bak`, write-then-rename.
    pub fn flush(&mut self) -> Result<(), String> {
        let Some(current) = self.cache.clone() else { return Ok(()) };
        self.persist(&current)
    }

    pub fn delete(&mut self, id: &str) -> Result<(), String> {
        let current = self.list();
        let next: Vec<ServerConfig> = current.into_iter().filter(|c| c.id != id).collect();
        self.persist(&next)?;
        // A server dir may hold symlinks into the shared runtime prefix; remove_dir_all
        // removes links as links instead of traversing them.
        let dir = self.root.join(id);
        if dir.is_dir() {
            fs::remove_dir_all(&dir).map_err(|e| e.to_string())?;
        } else if dir.exists() {
            fs::remove_file(&dir).map_err(|e| e.to_string())?;
        }
        Ok(())
    }

    fn index_file(&self) -> PathBuf {
        self.root.join("servers.json")
    }

    fn load(&self) -> Vec<ServerConfig> {
        let index = self.index_file();
        if !index.is_file() {
            return Vec::new();
        }
        if let Some(list) = self.read_index(&index) {
            return list;
        }
        // Keep the unreadable file for manual recovery, then try the last good backup
        // instead of silently starting with an empty list (which the next save would
        // persist over every server definition).
        let _ = fs::copy(&index, self.root.join("servers.json.corrupt"));
        let backup = self.root.join("servers.json.bak");
        if let Some(list) = self.read_index(&backup) {
            let _ = fs::copy(&backup, &index);
            return list;
        }
        Vec::new()
    }

    fn read_index(&self, file: &Path) -> Option<Vec<ServerConfig>> {
        let text = fs::read_to_string(file).ok()?;
        serde_json::from_str(&text).ok()
    }

    fn persist(&mut self, list: &[ServerConfig]) -> Result<(), String> {
        let encoded = serde_json::to_string(list).map_err(|e| e.to_string())?;
        let index = self.index_file();
        if index.is_file() && fs::metadata(&index).map(|m| m.len() > 0).unwrap_or(false) {
            let _ = fs::copy(&index, self.root.join("servers.json.bak"));
        }
        let tmp = self.root.join("servers.json.tmp");
        fs::write(&tmp, &encoded).map_err(|e| e.to_string())?;
        if fs::rename(&tmp, &index).is_err() {
            fs::write(&index, &encoded).map_err(|e| e.to_string())?;
            let _ = fs::remove_file(&tmp);
        }
        self.cache = Some(list.to_vec());
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmpdir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("serverbox-repo-test-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn config(id: &str, name: &str) -> ServerConfig {
        ServerConfig { id: id.into(), name: name.into(), ..Default::default() }
    }

    #[test]
    fn save_list_round_trip() {
        let root = tmpdir("round");
        let mut repo = Repository::open(&root).unwrap();
        repo.stage_save(config("a", "Uno")).unwrap();
        repo.flush().unwrap();

        let mut fresh = Repository::open(&root).unwrap(); // fresh read from disk
        let list = fresh.list();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].name, "Uno");
    }

    #[test]
    fn save_updates_in_place() {
        let root = tmpdir("update");
        let mut repo = Repository::open(&root).unwrap();
        repo.stage_save(config("a", "Uno")).unwrap();
        repo.flush().unwrap();
        repo.stage_save(config("a", "Renombrado")).unwrap();
        repo.flush().unwrap();
        assert_eq!(repo.list()[0].name, "Renombrado");
    }

    #[test]
    fn delete_removes_index_entry_and_directory() {
        let root = tmpdir("delete");
        let mut repo = Repository::open(&root).unwrap();
        repo.stage_save(config("abc", "Borrar")).unwrap();
        repo.flush().unwrap();
        let dir = root.join("abc");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("level.dat"), "data").unwrap();

        repo.delete("abc").unwrap();

        assert!(repo.list().is_empty());
        assert!(!dir.exists());
    }

    #[test]
    fn corrupt_index_degrades_to_empty_list() {
        let root = tmpdir("corrupt");
        fs::write(root.join("servers.json"), "{ not json").unwrap();
        let mut repo = Repository::open(&root).unwrap();
        assert!(repo.list().is_empty());
        assert!(root.join("servers.json.corrupt").is_file());
    }

    #[test]
    fn corrupt_index_recovers_from_backup() {
        let root = tmpdir("recover");
        let mut repo = Repository::open(&root).unwrap();
        repo.stage_save(config("a", "Respaldo")).unwrap();
        repo.flush().unwrap();
        let index_text = fs::read_to_string(root.join("servers.json")).unwrap();
        fs::write(root.join("servers.json.bak"), index_text).unwrap();
        fs::write(root.join("servers.json"), "{ roto").unwrap();

        let mut fresh = Repository::open(&root).unwrap();
        assert_eq!(fresh.list().len(), 1);
        assert_eq!(fresh.list()[0].name, "Respaldo");
        assert!(root.join("servers.json").is_file());
        assert!(root.join("servers.json.corrupt").is_file());
    }

    /// The index bytes must be identical to what kotlinx writes: defaults omitted.
    #[test]
    fn index_bytes_match_kotlinx() {
        let root = tmpdir("bytes");
        let mut repo = Repository::open(&root).unwrap();
        repo.stage_save(config("abc123", "Uno")).unwrap();
        repo.flush().unwrap();
        let text = fs::read_to_string(root.join("servers.json")).unwrap();
        // Exactly what kotlinx encodeDefaults=false writes for this config.
        assert_eq!(
            text,
            r#"[{"id":"abc123","name":"Uno","type":"MINECRAFT","port":0}]"#
        );
    }
}
