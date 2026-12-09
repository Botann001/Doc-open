package com.example.docopen.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.docopen.model.DocumentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.recentDocsDataStore by preferencesDataStore(name = "recent_documents")

data class RecentDocument(
    val uriString: String,
    val fileName: String,
    val documentType: DocumentType,
    val fileSizeBytes: Long,
    val lastOpenedMillis: Long,
    val isFavorite: Boolean = false
)

class RecentDocumentsStore(private val context: Context) {

    private val recentsKey = stringPreferencesKey("recent_docs_json")

    val recentsFlow: Flow<List<RecentDocument>> = context.recentDocsDataStore.data.map { prefs ->
        deduplicateRecents(decodeList(prefs[recentsKey].orEmpty()))
            .sortedWith(compareByDescending<RecentDocument> { it.isFavorite }.thenByDescending { it.lastOpenedMillis })
    }

    suspend fun upsertRecent(
        uriString: String,
        fileName: String,
        documentType: DocumentType,
        fileSizeBytes: Long
    ) {
        context.recentDocsDataStore.edit { prefs ->
            val current = decodeList(prefs[recentsKey].orEmpty()).toMutableList()
            val matchingExisting = current.firstOrNull { item ->
                item.uriString == uriString || isSameEphemeralDocument(item, uriString, fileName, documentType, fileSizeBytes)
            }
            current.removeAll { item ->
                item.uriString == uriString || isSameEphemeralDocument(item, uriString, fileName, documentType, fileSizeBytes)
            }
            current.add(
                0,
                RecentDocument(
                    uriString = uriString,
                    fileName = fileName,
                    documentType = documentType,
                    fileSizeBytes = fileSizeBytes,
                    lastOpenedMillis = System.currentTimeMillis(),
                    isFavorite = matchingExisting?.isFavorite ?: false
                )
            )
            prefs[recentsKey] = encodeList(deduplicateRecents(current).take(40))
        }
    }

    suspend fun toggleFavorite(uriString: String) {
        context.recentDocsDataStore.edit { prefs ->
            val updated = decodeList(prefs[recentsKey].orEmpty()).map { item ->
                if (item.uriString == uriString) item.copy(isFavorite = !item.isFavorite) else item
            }
            prefs[recentsKey] = encodeList(updated)
        }
    }

    suspend fun removeRecent(uriString: String) {
        context.recentDocsDataStore.edit { prefs ->
            val current = decodeList(prefs[recentsKey].orEmpty())
            val target = current.firstOrNull { it.uriString == uriString }
            val updated = current.filterNot { item ->
                item.uriString == uriString ||
                    (target != null && isSameEphemeralDocument(item, target.uriString, target.fileName, target.documentType, target.fileSizeBytes))
            }
            prefs[recentsKey] = encodeList(updated)
        }
    }

    internal companion object {
        internal fun isSameEphemeralDocument(
            existing: RecentDocument,
            newUri: String,
            newName: String,
            newType: DocumentType,
            newSize: Long
        ): Boolean {
            if (existing.fileName != newName || existing.documentType != newType) return false
            if (existing.fileSizeBytes != newSize && existing.fileSizeBytes > 0L && newSize > 0L) return false
            return DocumentFileOps.isEphemeralUriString(existing.uriString) ||
                DocumentFileOps.isEphemeralUriString(newUri)
        }

        internal fun deduplicateRecents(items: List<RecentDocument>): List<RecentDocument> {
            val result = ArrayList<RecentDocument>(items.size)
            for (item in items) {
                val dupIdx = result.indexOfFirst { kept ->
                    kept.uriString == item.uriString ||
                        isSameEphemeralDocument(kept, item.uriString, item.fileName, item.documentType, item.fileSizeBytes)
                }
                if (dupIdx < 0) {
                    result.add(item)
                } else if (item.isFavorite && !result[dupIdx].isFavorite) {
                    result[dupIdx] = result[dupIdx].copy(isFavorite = true)
                }
            }
            return result
        }
    }

    private fun encodeList(items: List<RecentDocument>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.fileName)
                    put("type", item.documentType.name)
                    put("size", item.fileSizeBytes)
                    put("ts", item.lastOpenedMillis)
                    put("fav", item.isFavorite)
                }
            )
        }
        return arr.toString()
    }

    private fun decodeList(raw: String): List<RecentDocument> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val typeName = obj.optString("type")
                    val docType = runCatching { DocumentType.valueOf(typeName) }.getOrNull() ?: continue
                    add(
                        RecentDocument(
                            uriString = obj.optString("uri"),
                            fileName = obj.optString("name"),
                            documentType = docType,
                            fileSizeBytes = obj.optLong("size", 0L),
                            lastOpenedMillis = obj.optLong("ts", 0L),
                            isFavorite = obj.optBoolean("fav", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
