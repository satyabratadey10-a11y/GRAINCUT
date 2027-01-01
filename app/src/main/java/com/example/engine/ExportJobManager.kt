package com.example.engine

import android.content.Context
import com.example.model.ExportJobRecord
import com.example.model.ExportJobStatus
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent async export job registry. Survives app backgrounding; if the OS kills
 * the process mid-export, any leftover rendering/queued job is cleanly marked failed
 * on next boot so MCP clients always get deterministic state.
 */
object ExportJobManager {

    private const val STORE_FILE = "export_jobs.json"
    private val jobs = ConcurrentHashMap<String, ExportJobRecord>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    @Volatile
    private var loaded = false

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val file = File(context.filesDir, STORE_FILE)
        if (!file.exists()) return
        runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var rec = decode(o) ?: continue
                if (rec.status == ExportJobStatus.QUEUED || rec.status == ExportJobStatus.RENDERING || rec.status == ExportJobStatus.FINALIZING) {
                    rec = rec.copy(
                        status = ExportJobStatus.FAILED,
                        errorMessage = "App process restarted before export completed",
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
                jobs[rec.jobId] = rec
            }
        }
    }

    fun register(context: Context, record: ExportJobRecord): AtomicBoolean {
        ensureLoaded(context)
        val flag = AtomicBoolean(false)
        cancelFlags[record.jobId] = flag
        jobs[record.jobId] = record
        persist(context)
        return flag
    }

    fun update(context: Context, jobId: String, transform: (ExportJobRecord) -> ExportJobRecord): ExportJobRecord? {
        ensureLoaded(context)
        val updated = jobs.compute(jobId) { _, cur ->
            cur?.let { transform(it).copy(updatedAtMs = System.currentTimeMillis()) }
        }
        if (updated != null && (updated.status == ExportJobStatus.DONE || updated.status == ExportJobStatus.FAILED || updated.status == ExportJobStatus.CANCELLED || updated.framesRendered % 20 == 0)) {
            persist(context)
        }
        return updated
    }

    fun requestCancel(context: Context, jobId: String): Boolean {
        ensureLoaded(context)
        val flag = cancelFlags[jobId] ?: return false
        flag.set(true)
        update(context, jobId) { it.copy(status = ExportJobStatus.CANCELLED, errorMessage = "Cancelled by request") }
        return true
    }

    fun isCancelled(jobId: String): Boolean = cancelFlags[jobId]?.get() == true

    fun get(context: Context, jobId: String): ExportJobRecord? {
        ensureLoaded(context)
        return jobs[jobId]
    }

    fun list(context: Context): List<ExportJobRecord> {
        ensureLoaded(context)
        return jobs.values.sortedByDescending { it.createdAtMs }
    }

    fun latest(context: Context): ExportJobRecord? = list(context).firstOrNull()

    fun hasActiveJob(context: Context): Boolean =
        list(context).any { it.status == ExportJobStatus.QUEUED || it.status == ExportJobStatus.RENDERING || it.status == ExportJobStatus.FINALIZING }

    fun toJson(r: ExportJobRecord): JSONObject = JSONObject().apply {
        put("jobId", r.jobId)
        put("projectId", r.projectId)
        put("projectTitle", r.projectTitle)
        put("state", r.status.wireName)
        put("progressPercent", (r.progress * 100f).coerceIn(0f, 100f).toDouble())
        put("progress", r.progress.toDouble())
        put("framesRendered", r.framesRendered)
        put("totalFrames", r.totalFrames)
        put("width", r.width)
        put("height", r.height)
        put("fps", r.fps)
        put("bitrateMbps", r.bitrateMbps)
        put("outputPath", r.outputPath ?: JSONObject.NULL)
        put("mediaStoreUri", r.mediaStoreUri ?: JSONObject.NULL)
        put("displayName", r.displayName ?: JSONObject.NULL)
        put("sizeBytes", r.sizeBytes)
        put("error", r.errorMessage ?: JSONObject.NULL)
        put("createdAtMs", r.createdAtMs)
        put("updatedAtMs", r.updatedAtMs)
        put("completedAtMs", r.completedAtMs ?: JSONObject.NULL)
    }

    @Synchronized
    private fun persist(context: Context) {
        runCatching {
            val target = File(context.filesDir, STORE_FILE)
            val tmp = File(context.filesDir, "$STORE_FILE.tmp")
            val arr = JSONArray()
            jobs.values.sortedByDescending { it.createdAtMs }.take(40).forEach { arr.put(toJson(it)) }
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun decode(o: JSONObject): ExportJobRecord? = runCatching {
        val stWire = o.optString("state", "failed")
        val status = ExportJobStatus.entries.firstOrNull { it.wireName == stWire } ?: ExportJobStatus.FAILED
        ExportJobRecord(
            jobId = o.getString("jobId"),
            projectId = o.optString("projectId", ""),
            projectTitle = o.optString("projectTitle", "Untitled"),
            status = status,
            progress = o.optDouble("progress", 0.0).toFloat(),
            framesRendered = o.optInt("framesRendered", 0),
            totalFrames = o.optInt("totalFrames", 0),
            width = o.optInt("width", 0),
            height = o.optInt("height", 0),
            fps = o.optInt("fps", 60),
            bitrateMbps = o.optInt("bitrateMbps", 12),
            outputPath = if (o.isNull("outputPath")) null else o.optString("outputPath"),
            mediaStoreUri = if (o.isNull("mediaStoreUri")) null else o.optString("mediaStoreUri"),
            displayName = if (o.isNull("displayName")) null else o.optString("displayName"),
            sizeBytes = o.optLong("sizeBytes", 0L),
            errorMessage = if (o.isNull("error")) null else o.optString("error"),
            createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
            updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis()),
            completedAtMs = if (o.isNull("completedAtMs")) null else o.optLong("completedAtMs")
        )
    }.getOrNull()
}
