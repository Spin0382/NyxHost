package com.serverbox.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class GameType { MINECRAFT, TERRARIA }

@Serializable
enum class ServerFlavor(
    val label: String,
    /** False for native engines that ship their own executable (Pumpkin). */
    val requiresJvm: Boolean = true,
    /** False when the engine only supports its own latest Minecraft version. */
    val selectableMcVersion: Boolean = true,
) {
    PAPER("Paper"),
    PURPUR("Purpur"),
    FOLIA("Folia"),
    VANILLA("Vanilla"),
    FABRIC("Fabric"),
    FORGE("Forge"),
    NEOFORGE("NeoForge"),
    PUMPKIN("Pumpkin", requiresJvm = false, selectableMcVersion = false),
}

@Serializable
data class ServerConfig(
    val id: String,
    val name: String,
    val type: GameType,
    val port: Int,
    val memoryMb: Int = 1024,
    val maxPlayers: Int = 20,
    /** Minecraft flavor; ignored for Terraria. */
    val flavor: ServerFlavor = ServerFlavor.PAPER,
    /** Minecraft version; blank = latest stable. */
    val mcVersion: String = "",
    /** Server jar name inside the dir (ignored by Pumpkin/Forge run.sh). */
    val jarName: String = "server.jar",
    /** Terraria dedicated server build (1458 == 1.4.5.8). */
    val terrariaBuild: String = "1458",
    /** Relative path inside the server dir of a custom executable (Terraria). Empty = auto-detect. */
    val executable: String = "",
    val acceptEula: Boolean = true,
    val createdAt: Long = 0L,

    // --- shared world options ------------------------------------------------
    val motd: String = "",
    val seed: String = "",
    val password: String = "",

    // --- Minecraft options ---------------------------------------------------
    val gameMode: String = "survival",
    val difficulty: String = "easy",
    val pvp: Boolean = true,
    val onlineMode: Boolean = false,

    // --- Terraria options (autocreate size 1..3, difficulty 0..3) ------------
    val terrariaWorldSize: Int = 2,
    val terrariaDifficulty: Int = 0,
) {
    companion object {
        const val MINECRAFT_PORT = 25565
        const val TERRARIA_PORT = 7777

        val MC_GAMEMODES = listOf("survival", "creative", "adventure", "spectator")
        val MC_DIFFICULTIES = listOf("peaceful", "easy", "normal", "hard")
        val TERRARIA_SIZES = listOf("Pequeño", "Mediano", "Grande")
        val TERRARIA_DIFFICULTIES = listOf("Clásico", "Experto", "Master", "Journey")

        fun newId(): String = UUID.randomUUID().toString().take(8)

        fun create(
            name: String,
            type: GameType,
            port: Int? = null,
            memoryMb: Int = 1024,
            maxPlayers: Int = 20,
            flavor: ServerFlavor = ServerFlavor.PAPER,
            mcVersion: String = "",
            terrariaBuild: String = "1458",
            motd: String = "",
            seed: String = "",
            password: String = "",
            gameMode: String = "survival",
            difficulty: String = "easy",
            pvp: Boolean = true,
            onlineMode: Boolean = false,
            terrariaWorldSize: Int = 2,
            terrariaDifficulty: Int = 0,
            id: String = newId(),
        ): ServerConfig = ServerConfig(
            id = id.ifBlank { newId() },
            name = name.ifBlank { "Server" },
            type = type,
            port = port ?: if (type == GameType.MINECRAFT) MINECRAFT_PORT else TERRARIA_PORT,
            memoryMb = memoryMb,
            maxPlayers = maxPlayers,
            flavor = flavor,
            mcVersion = mcVersion,
            terrariaBuild = terrariaBuild,
            motd = motd,
            seed = seed,
            password = password,
            gameMode = gameMode,
            difficulty = difficulty,
            pvp = pvp,
            onlineMode = onlineMode,
            terrariaWorldSize = terrariaWorldSize,
            terrariaDifficulty = terrariaDifficulty,
            createdAt = System.currentTimeMillis(),
        )
    }
}
