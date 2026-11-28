//! Mirror of com.serverbox.model.ServerConfig for the servers.json index.
//!
//! kotlinx-serialization writes with encodeDefaults=false: fields equal to their
//! Kotlin default are OMITTED. Every defaulted field here carries the same default
//! plus skip_serializing_if, and field order mirrors the Kotlin declaration so the
//! bytes match.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum GameType {
    MINECRAFT,
    TERRARIA,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ServerFlavor {
    PAPER,
    PURPUR,
    FOLIA,
    VANILLA,
    FABRIC,
    FORGE,
    NEOFORGE,
    PUMPKIN,
}

pub fn is_empty(s: &String) -> bool {
    s.is_empty()
}

pub fn is_zero(l: &i64) -> bool {
    *l == 0
}

fn default_memory_mb() -> i32 {
    1024
}
pub fn is_default_memory_mb(v: &i32) -> bool {
    *v == 1024
}

fn default_max_players() -> i32 {
    20
}
pub fn is_default_max_players(v: &i32) -> bool {
    *v == 20
}

fn default_flavor() -> ServerFlavor {
    ServerFlavor::PAPER
}
pub fn is_default_flavor(v: &ServerFlavor) -> bool {
    *v == ServerFlavor::PAPER
}

fn default_jar_name() -> String {
    "server.jar".into()
}
pub fn is_default_jar_name(v: &String) -> bool {
    v == "server.jar"
}

fn default_terraria_build() -> String {
    "1458".into()
}
pub fn is_default_terraria_build(v: &String) -> bool {
    v == "1458"
}

fn default_accept_eula() -> bool {
    true
}
pub fn is_default_accept_eula(v: &bool) -> bool {
    *v
}

fn default_game_mode() -> String {
    "survival".into()
}
pub fn is_default_game_mode(v: &String) -> bool {
    v == "survival"
}

fn default_difficulty() -> String {
    "easy".into()
}
pub fn is_default_difficulty(v: &String) -> bool {
    v == "easy"
}

fn default_pvp() -> bool {
    true
}
pub fn is_default_pvp(v: &bool) -> bool {
    *v
}

fn default_online_mode() -> bool {
    false
}
pub fn is_default_online_mode(v: &bool) -> bool {
    !*v
}

fn default_terraria_world_size() -> i32 {
    2
}
pub fn is_default_terraria_world_size(v: &i32) -> bool {
    *v == 2
}

fn default_terraria_difficulty() -> i32 {
    0
}
pub fn is_default_terraria_difficulty(v: &i32) -> bool {
    *v == 0
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ServerConfig {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub game_type: GameType,
    pub port: i32,
    #[serde(
        rename = "memoryMb",
        default = "default_memory_mb",
        skip_serializing_if = "is_default_memory_mb"
    )]
    pub memory_mb: i32,
    #[serde(
        rename = "maxPlayers",
        default = "default_max_players",
        skip_serializing_if = "is_default_max_players"
    )]
    pub max_players: i32,
    #[serde(default = "default_flavor", skip_serializing_if = "is_default_flavor")]
    pub flavor: ServerFlavor,
    #[serde(
        rename = "mcVersion",
        default,
        skip_serializing_if = "is_empty"
    )]
    pub mc_version: String,
    #[serde(
        rename = "jarName",
        default = "default_jar_name",
        skip_serializing_if = "is_default_jar_name"
    )]
    pub jar_name: String,
    #[serde(
        rename = "terrariaBuild",
        default = "default_terraria_build",
        skip_serializing_if = "is_default_terraria_build"
    )]
    pub terraria_build: String,
    #[serde(default, skip_serializing_if = "is_empty")]
    pub executable: String,
    #[serde(
        rename = "acceptEula",
        default = "default_accept_eula",
        skip_serializing_if = "is_default_accept_eula"
    )]
    pub accept_eula: bool,
    #[serde(rename = "createdAt", default, skip_serializing_if = "is_zero")]
    pub created_at: i64,
    #[serde(default, skip_serializing_if = "is_empty")]
    pub motd: String,
    #[serde(default, skip_serializing_if = "is_empty")]
    pub seed: String,
    #[serde(default, skip_serializing_if = "is_empty")]
    pub password: String,
    #[serde(
        rename = "gameMode",
        default = "default_game_mode",
        skip_serializing_if = "is_default_game_mode"
    )]
    pub game_mode: String,
    #[serde(default = "default_difficulty", skip_serializing_if = "is_default_difficulty")]
    pub difficulty: String,
    #[serde(default = "default_pvp", skip_serializing_if = "is_default_pvp")]
    pub pvp: bool,
    #[serde(
        rename = "onlineMode",
        default = "default_online_mode",
        skip_serializing_if = "is_default_online_mode"
    )]
    pub online_mode: bool,
    #[serde(
        rename = "terrariaWorldSize",
        default = "default_terraria_world_size",
        skip_serializing_if = "is_default_terraria_world_size"
    )]
    pub terraria_world_size: i32,
    #[serde(
        rename = "terrariaDifficulty",
        default = "default_terraria_difficulty",
        skip_serializing_if = "is_default_terraria_difficulty"
    )]
    pub terraria_difficulty: i32,
}

impl Default for ServerConfig {
    fn default() -> Self {
        ServerConfig {
            id: String::new(),
            name: String::new(),
            game_type: GameType::MINECRAFT,
            port: 0,
            memory_mb: default_memory_mb(),
            max_players: default_max_players(),
            flavor: default_flavor(),
            mc_version: String::new(),
            jar_name: default_jar_name(),
            terraria_build: default_terraria_build(),
            executable: String::new(),
            accept_eula: true,
            created_at: 0,
            motd: String::new(),
            seed: String::new(),
            password: String::new(),
            game_mode: default_game_mode(),
            difficulty: default_difficulty(),
            pvp: true,
            online_mode: false,
            terraria_world_size: 2,
            terraria_difficulty: 0,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// kotlinx writes exactly this for a config whose only non-default fields are
    /// the four without Kotlin defaults (encodeDefaults=false omits the rest).
    #[test]
    fn serde_matches_kotlinx_byte_for_byte() {
        let config = ServerConfig {
            id: "abc123".into(),
            name: "Uno".into(),
            game_type: GameType::MINECRAFT,
            port: 25565,
            ..Default::default()
        };
        assert_eq!(
            serde_json::to_string(&config).unwrap(),
            r#"{"id":"abc123","name":"Uno","type":"MINECRAFT","port":25565}"#
        );
    }

    #[test]
    fn non_defaults_are_written_and_round_trip() {
        let config = ServerConfig {
            id: "x".into(),
            name: "Servidor ñoño \"quotes\"".into(),
            game_type: GameType::TERRARIA,
            port: 7777,
            flavor: ServerFlavor::PUMPKIN,
            pvp: false,
            online_mode: true,
            ..Default::default()
        };
        let json = serde_json::to_string(&config).unwrap();
        assert!(json.contains(r#""flavor":"PUMPKIN""#));
        assert!(json.contains(r#""pvp":false"#));
        assert!(json.contains(r#""onlineMode":true"#));
        assert!(!json.contains(r#""memoryMb""#));
        let back: ServerConfig = serde_json::from_str(&json).unwrap();
        assert_eq!(back, config);
    }

    /// A kotlinx-written index (defaults omitted) must deserialize with defaults filled.
    #[test]
    fn kotlinx_index_deserializes() {
        let json = r#"[{"id":"a","name":"Uno","type":"TERRARIA","port":7777}]"#;
        let list: Vec<ServerConfig> = serde_json::from_str(json).unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].memory_mb, 1024);
        assert_eq!(list[0].flavor, ServerFlavor::PAPER);
        assert_eq!(list[0].terraria_build, "1458");
        assert!(!list[0].online_mode);
    }
}
