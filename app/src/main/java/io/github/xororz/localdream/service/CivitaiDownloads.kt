package io.github.xororz.localdream.service

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import android.os.Environment

/**
 * Small persistent ledger for Civitai downloads.
 *
 * DownloadManager survives the dialog and the process; the UI needs its own
 * rows to show progress, cancel a stuck file, or reveal the finished file.
 * Keeping this separate from CivitaiFavorites makes a failed download
 * recoverable instead of silently disappearing when the dialog closes.
 */
data class CivitaiDownload(
    val id: Long,
    val title: String,
    val fileName: String,
    val subdir: String,
    val url: String,
    val mime: String,
    val totalBytes: Long,
    val addedAt: Long,
    // et.283: keep the Civitai version id and model metadata so a failed
    // 401/429 row can be retried through another mirror after the app update
    // (old records without these fields fall back to parsing the URL).
    val versionId: Long = 0L,
    val modelType: String = "",
    val baseModel: String = "",
    val retryCount: Int = 0,
) {
    fun localFile(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "$subdir/$fileName")
}

data class CivitaiDownloadStatus(
    val state: Int,
    val downloaded: Long,
    val total: Long,
    val localUri: String?,
    val reason: Int,
) {
    val running: Boolean
        get() = state == DownloadManager.STATUS_PENDING ||
            state == DownloadManager.STATUS_RUNNING ||
            state == DownloadManager.STATUS_PAUSED
    val success: Boolean get() = state == DownloadManager.STATUS_SUCCESSFUL
    val failed: Boolean get() = state == DownloadManager.STATUS_FAILED
}

object CivitaiDownloads {
    private const val KEY = "downloads_json"
    private const val PREFS = "civitai_prefs"

    fun list(context: Context): List<CivitaiDownload> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                CivitaiDownload(
                    id = o.optLong("id"),
                    title = o.optString("title"),
                    fileName = o.optString("fileName"),
                    subdir = o.optString("subdir"),
                    url = o.optString("url"),
                    mime = o.optString("mime", "application/octet-stream"),
                    totalBytes = o.optLong("totalBytes"),
                    addedAt = o.optLong("addedAt"),
                    versionId = o.optLong("versionId"),
                    modelType = o.optString("modelType"),
                    baseModel = o.optString("baseModel"),
                    retryCount = o.optInt("retryCount", 0),
                )
            }
        }
    }.getOrDefault(emptyList())

    fun add(context: Context, item: CivitaiDownload) {
        val current = list(context).filterNot { it.id == item.id }.toMutableList()
        current.add(0, item)
        save(context, current.take(60))
    }

    fun remove(context: Context, id: Long) {
        save(context, list(context).filterNot { it.id == id })
    }

    fun clearFinished(context: Context, ids: Set<Long>) {
        save(context, list(context).filterNot { it.id in ids })
    }

    private fun save(context: Context, items: List<CivitaiDownload>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("fileName", item.fileName)
                put("subdir", item.subdir)
                put("url", item.url)
                put("mime", item.mime)
                put("totalBytes", item.totalBytes)
                put("addedAt", item.addedAt)
                put("versionId", item.versionId)
                put("modelType", item.modelType)
                put("baseModel", item.baseModel)
                put("retryCount", item.retryCount)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    fun status(context: Context, id: Long): CivitaiDownloadStatus? = runCatching {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor: Cursor = dm.query(DownloadManager.Query().setFilterById(id)) ?: return@runCatching null
        cursor.use {
            if (!it.moveToFirst()) return@runCatching null
            fun int(col: String) = it.getColumnIndex(col).let { idx ->
                if (idx >= 0) it.getInt(idx) else 0
            }
            fun long(col: String) = it.getColumnIndex(col).let { idx ->
                if (idx >= 0) it.getLong(idx) else 0L
            }
            fun text(col: String): String? = it.getColumnIndex(col).let { idx ->
                if (idx >= 0 && !it.isNull(idx)) it.getString(idx) else null
            }
            CivitaiDownloadStatus(
                state = int(DownloadManager.COLUMN_STATUS),
                downloaded = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                total = long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                localUri = text(DownloadManager.COLUMN_LOCAL_URI),
                reason = int(DownloadManager.COLUMN_REASON),
            )
        }
    }.getOrNull()
}
