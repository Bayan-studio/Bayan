package com.bayan.studio.data

import org.json.JSONObject
import java.io.Serializable

/** An edition identifier belongs to its publisher and can survive without its catalog in memory. */
data class StudioReciter(val sourceId: String, val editionId: String, val name: String) : Serializable {
    fun isValid(): Boolean = sourceId.matches(Regex("[a-z0-9.-]{1,100}")) &&
        editionId.length in 1..540 && editionId.none(Char::isISOControl) && name.length in 1..500

    internal fun toJson(): JSONObject =
        JSONObject().put("sourceId", sourceId).put("editionId", editionId).put("name", name)

    internal companion object {
        fun fromJson(json: JSONObject): StudioReciter = StudioReciter(
            json.getString("sourceId"), json.getString("editionId"), json.getString("name"),
        ).also { require(it.isValid()) }
    }
}
