package com.shounak.localmeshai.rag.embedding

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A model imported from a phone folder. Its files live in `filesDir/embeddings/<id>/`. */
internal data class LocalModelEntry(
    val id: String,
    val folderName: String,
    val dimension: Int,
    val modelBytes: Long,
    val tokenizerFileName: String,
    val tokenizerBytes: Long
) {
    fun toSpec(): EmbeddingModels.Spec = EmbeddingModels.Spec(
        id = id,
        displayName = "Local: $folderName",
        repository = "",
        revision = "",
        dimension = dimension,
        queryPrefix = "",
        // Untuned: same calibration as potion-base-2M. Imported models have no reference scores.
        calibrationFloor = 0.15f,
        calibrationSpan = 0.50f,
        model = EmbeddingModels.RemoteFile(remotePath = "", localName = "model.onnx", sizeBytes = modelBytes, sha256 = ""),
        vocab = EmbeddingModels.RemoteFile(remotePath = "", localName = tokenizerFileName, sizeBytes = tokenizerBytes, sha256 = ""),
        languageNote = "imported folder"
    )
}

/**
 * Persists imported folder models and the checksum pins of catalog entries. Backed by its own
 * SharedPreferences file, so it does not touch the app settings store.
 */
internal class EmbeddingModelRegistry(private val prefs: SharedPreferences) {

    fun localEntries(): List<LocalModelEntry> = decodeLocal(prefs.getString(KEY_LOCAL, null))

    fun localSpecs(): List<EmbeddingModels.Spec> = localEntries().map { it.toSpec() }

    fun putLocal(entry: LocalModelEntry) {
        val updated = localEntries().filterNot { it.id == entry.id } + entry
        check(prefs.edit().putString(KEY_LOCAL, encodeLocal(updated)).commit()) { "Could not save the imported model" }
    }

    fun removeLocal(id: String) {
        val updated = localEntries().filterNot { it.id == id }
        check(prefs.edit().putString(KEY_LOCAL, encodeLocal(updated)).commit()) { "Could not forget the imported model" }
    }

    fun pin(id: String): ModelPin? = decodePins(prefs.getString(KEY_PINS, null))[id]

    fun savePin(id: String, pin: ModelPin) {
        val pins = decodePins(prefs.getString(KEY_PINS, null)) + (id to pin)
        check(prefs.edit().putString(KEY_PINS, encodePins(pins)).commit()) { "Could not save the model checksums" }
    }

    companion object {
        const val PREFS_NAME = "embedding_models"
        private const val KEY_LOCAL = "local_models"
        private const val KEY_PINS = "catalog_pins"

        fun from(context: Context): EmbeddingModelRegistry =
            EmbeddingModelRegistry(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        internal fun encodeLocal(entries: List<LocalModelEntry>): String {
            val array = JSONArray()
            entries.forEach { e ->
                array.put(
                    JSONObject()
                        .put("id", e.id)
                        .put("folderName", e.folderName)
                        .put("dimension", e.dimension)
                        .put("modelBytes", e.modelBytes)
                        .put("tokenizerFileName", e.tokenizerFileName)
                        .put("tokenizerBytes", e.tokenizerBytes)
                )
            }
            return array.toString()
        }

        internal fun decodeLocal(json: String?): List<LocalModelEntry> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val array = JSONArray(json)
                (0 until array.length()).mapNotNull { index ->
                    val o = array.optJSONObject(index) ?: return@mapNotNull null
                    val entry = LocalModelEntry(
                        id = o.optString("id", ""),
                        folderName = o.optString("folderName", "model"),
                        dimension = o.optInt("dimension", 0),
                        modelBytes = o.optLong("modelBytes", -1L),
                        tokenizerFileName = o.optString("tokenizerFileName", ""),
                        tokenizerBytes = o.optLong("tokenizerBytes", -1L)
                    )
                    entry.takeIf {
                        it.id.isNotEmpty() && it.dimension > 0 && it.tokenizerFileName.isNotEmpty() &&
                            it.modelBytes >= 0 && it.tokenizerBytes >= 0
                    }
                }
            } catch (e: JSONException) {
                emptyList()
            }
        }

        internal fun encodePins(pins: Map<String, ModelPin>): String {
            val root = JSONObject()
            pins.forEach { (id, pin) ->
                val files = JSONObject()
                pin.sha256ByPath.forEach { (path, sha) -> files.put(path, sha) }
                root.put(id, JSONObject().put("commit", pin.commit).put("files", files))
            }
            return root.toString()
        }

        internal fun decodePins(json: String?): Map<String, ModelPin> {
            if (json.isNullOrBlank()) return emptyMap()
            return try {
                val root = JSONObject(json)
                root.keys().asSequence().mapNotNull { id ->
                    val o = root.optJSONObject(id) ?: return@mapNotNull null
                    val commit = o.optString("commit", "")
                    val files = o.optJSONObject("files") ?: return@mapNotNull null
                    if (commit.isEmpty()) return@mapNotNull null
                    val map = files.keys().asSequence().associateWith { files.optString(it, "") }
                        .filterValues { it.isNotEmpty() }
                    id to ModelPin(commit, map)
                }.toMap()
            } catch (e: JSONException) {
                emptyMap()
            }
        }
    }
}
