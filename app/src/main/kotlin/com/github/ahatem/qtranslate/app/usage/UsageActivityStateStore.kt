package com.github.ahatem.qtranslate.app.usage

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
internal data class UsageActivityState(val installationId: String, val lastSentDay: String? = null)

/** Случайный ID и отметка доставки сохраняются вместе с настройками и переживают обновление. */
internal class UsageActivityStateStore(private val path: Path) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): UsageActivityState {
        if (Files.exists(path)) {
            val stored = try {
                json.decodeFromString<UsageActivityState>(Files.readString(path))
            } catch (_: SerializationException) {
                null
            }
            if (stored != null && runCatching { UUID.fromString(stored.installationId) }.isSuccess) return stored
        }
        // ID записывается до первого запроса, чтобы повтор после перезапуска имел тот же ключ.
        return UsageActivityState(UUID.randomUUID().toString()).also(::save)
    }

    fun save(state: UsageActivityState) {
        val parent = Files.createDirectories(path.toAbsolutePath().parent)
        val temporary = Files.createTempFile(parent, "usage-", ".tmp")
        try {
            Files.writeString(temporary, json.encodeToString(state))
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
