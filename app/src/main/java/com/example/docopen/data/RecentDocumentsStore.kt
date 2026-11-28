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
        decodeList(prefs[recentsKey].orEmpty())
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
            val existing = current.firstOrNull { it.uriString == uriString }
            current.removeAll { it.uriString == uriString }
            current.add(
                0,
                RecentDocument(
                    uriString = uriString,
                    fileName = fileName,
                    documentType = documentType,
                    fileSizeBytes = fileSizeBytes,
                    lastOpenedMillis = System.currentTimeMillis(),
                    isFavorite = existing?.isFavorite ?: false
                )
            )
            prefs[recentsKey] = encodeList(current.take(40))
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
            val updated = decodeList(prefs[recentsKey].orEmpty()).filterNot { it.uriString == uriString }
            prefs[recentsKey] = encodeList(updated)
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
