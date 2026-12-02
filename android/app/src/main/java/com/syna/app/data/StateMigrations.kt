package com.syna.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

const val CURRENT_PERSISTED_STATE_VERSION = 2

class StateMigrationException(message: String, cause: Throwable? = null) : Exception(message, cause)

private val migrationCodec = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Reads the stored state version without rejecting a future version.
 *
 * Storage code uses this to distinguish "written by a newer build", which
 * must never fall back to an older snapshot, from ordinary row corruption.
 * Returns null for malformed JSON or a version that is not an integer.
 */
internal fun persistedStateVersionOrNull(
    json: String,
    codec: Json = migrationCodec,
): Int? {
    val root = runCatching { codec.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
    return root["version"]?.let { element ->
        runCatching { element.jsonPrimitive.intOrNull }.getOrNull()
    }
}

/**
 * Applies the persisted-state migration chain before deserialization.
 *
 * Older JSON is upgraded one version at a time; a state written by a newer
 * build is rejected rather than silently losing fields. Unknown fields are
 * preserved during migration but not round-tripped by the typed model.
 */
fun migratePersistedStateJson(
    json: String,
    codec: Json = migrationCodec,
): String {
    val root = try {
        codec.parseToJsonElement(json).jsonObject
    } catch (failure: Exception) {
        throw StateMigrationException("The local Syna state is not valid JSON.", failure)
    }
    val version = root["version"]?.let { element ->
        runCatching { element.jsonPrimitive.intOrNull }
            .getOrNull()
            ?: throw StateMigrationException("The local Syna state has an invalid version.")
    } ?: 1
    if (version < 1) {
        throw StateMigrationException("Unsupported local state version $version.")
    }
    if (version > CURRENT_PERSISTED_STATE_VERSION) {
        throw StateMigrationException(
            "This Syna state was written by a newer app version (state version $version).",
        )
    }
    var current = root
    var migrating = version
    while (migrating < CURRENT_PERSISTED_STATE_VERSION) {
        current = when (migrating) {
            1 -> migrateVersion1To2(current)
            else -> throw StateMigrationException("No migration from state version $migrating.")
        }
        migrating += 1
    }
    return codec.encodeToString(JsonObject.serializer(), current)
}

private fun migrateVersion1To2(root: JsonObject): JsonObject = buildJsonObject {
    root.forEach { (key, value) ->
        if (key != "version" && key != "activeServerId" && key != "serverStates") {
            put(key, value)
        }
    }
    val flatServerId = root["serverIdHex"]?.jsonPrimitive?.content.orEmpty()
    val activeServerId = root["activeServerId"]?.jsonPrimitive?.content
        ?.takeIf { it.isNotBlank() }
        ?: flatServerId
    val serverStates = root["serverStates"] as? JsonObject ?: JsonObject(emptyMap())
    put("activeServerId", kotlinx.serialization.json.JsonPrimitive(activeServerId))
    put("serverStates", serverStates)
    put("version", kotlinx.serialization.json.JsonPrimitive(2))
}
