package nz.bushline.shared.watch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** The files that the watch's own tests, and those of its phone script, are held to as well. */
internal fun golden(name: String): JsonElement =
    Json.parseToJsonElement(File(System.getProperty("bushline.repoRoot"), "pebble/test/golden/$name").readText())

internal fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double
internal fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
internal fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
internal fun JsonObject.objects(key: String): List<JsonObject> = array(key).map { it.jsonObject }
internal fun JsonElement.numbers(): List<Double> = jsonArray.map { it.jsonPrimitive.double }
internal fun JsonObject.marks() = objects("marks").map { WatchRoute.Mark(it.number("from"), it.number("to"), it.number("kind").toInt()) }
