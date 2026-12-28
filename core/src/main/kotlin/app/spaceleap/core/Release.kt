package app.spaceleap.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A version such as 1.10.2. Compared by its numbers, so 1.10 is newer than 1.9. */
class Version private constructor(private val parts: List<Int>) : Comparable<Version> {
    override fun compareTo(other: Version) = (0 until 4).map { parts.getOrElse(it) { 0 }.compareTo(other.parts.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
    override fun equals(other: Any?) = other is Version && compareTo(other) == 0
    override fun hashCode() = parts.dropLastWhile { it == 0 }.hashCode()
    override fun toString() = parts.joinToString(".")

    companion object {
        fun of(text: String): Version? {
            val parts = text.removePrefix("v").split(".").map { part -> part.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull() ?: return null }
            return if (parts.size <= 4) Version(parts) else null
        }
    }
}

/** The newest release, as GitHub describes it. */
data class Release(val version: Version, val notes: String, val page: String, val download: String) {
    companion object {
        /** Null when it isn't something to install: a draft, a test version, or without an APK. */
        fun of(body: String): Release? {
            val json = parse(body) ?: return null
            fun isSet(key: String) = (json[key] as? JsonPrimitive)?.booleanOrNull == true
            if (isSet("draft") || isSet("prerelease")) return null
            val file = (json["assets"] as? JsonArray)?.firstOrNull { (it as? JsonObject).text("name")?.endsWith(".apk") == true } as? JsonObject
            return Release(json.text("tag_name")?.let(Version::of) ?: return null, readable(json.text("body").orEmpty()), trusted(json.text("html_url")) ?: return null,
                trusted(file.text("browser_download_url")) ?: return null)
        }

        private fun trusted(address: String?) = address?.takeIf { it.startsWith("https://github.com/") }

        /** The notes up to how to install by hand, which nobody updating needs. */
        private fun readable(body: String) = body.replace("\r", "").lines().takeWhile { !it.lowercase().startsWith("## install") }.joinToString("\n").trim()
    }
}
