package com.acro5piano.futsalplayer

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.MediaItem
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Used when the original's folder is unknown (no media permission, cloud-only video) or not writable. */
private val FALLBACK_DIR = "${Environment.DIRECTORY_MOVIES}/Futsal Player/"

/**
 * Cuts [startUs, endUs) out of a video and saves it next to the original, e.g.
 * `DCIM/GoPro/GX010764.MP4-slice-705-715.mp4`.
 *
 * Trim optimization re-encodes only the frames up to the first keyframe after the start and copies
 * the rest as is, so the cut is frame accurate while staying fast and lossless for most of the clip.
 */
@RequiresApi(29)
@OptIn(UnstableApi::class, ExperimentalApi::class)
object ClipExporter {
    /** Returns the saved file's path relative to the storage root. */
    suspend fun export(
        context: Context,
        source: Uri,
        startUs: Long,
        endUs: Long,
        onProgress: (percent: Int) -> Unit,
    ): String {
        val resolver = context.contentResolver
        val (sourceName, sourceSize) = withContext(Dispatchers.IO) { nameAndSize(resolver, source) }
        val name = "${sourceName ?: "video"}-slice-${startUs / 1_000_000}-${(endUs + 999_999) / 1_000_000}.mp4"
        val tempFile = File(context.cacheDir, "clip.mp4")
        try {
            transform(context, source, startUs, endUs, tempFile, onProgress)
            return withContext(Dispatchers.IO) {
                val folder = sourceName?.let { findFolder(resolver, it, sourceSize) }
                save(resolver, tempFile, name, folder)
            }
        } finally {
            tempFile.delete()
        }
    }

    private suspend fun transform(
        context: Context,
        source: Uri,
        startUs: Long,
        endUs: Long,
        output: File,
        onProgress: (Int) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val mediaItem = MediaItem.Builder()
            .setUri(source)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(startUs)
                    .setEndPositionUs(endUs)
                    .build(),
            )
            .build()
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .experimentalSetTrimOptimizationEnabled(true)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(exportException)
                }
            })
            .build()
        transformer.start(mediaItem, output.path)
        coroutineScope {
            val progress = launch {
                val holder = ProgressHolder()
                while (isActive) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                    delay(200)
                }
            }
            try {
                done.await()
            } finally {
                progress.cancel()
                if (!done.isCompleted) transformer.cancel()
            }
        }
    }

    private fun nameAndSize(resolver: ContentResolver, uri: Uri): Pair<String?, Long?> =
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (!it.moveToFirst()) return@use null
                val name = it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { i -> i >= 0 && !it.isNull(i) }?.let(it::getString)
                val size = it.getColumnIndex(OpenableColumns.SIZE).takeIf { i -> i >= 0 && !it.isNull(i) }?.let(it::getLong)
                name to size
            }
        }.getOrNull() ?: (null to null)

    /**
     * Picker and Google Photos URIs don't reveal where the file lives, so look the original up in
     * MediaStore by name (and size). Needs the media read permission; returns (volume, relative path).
     */
    private fun findFolder(resolver: ContentResolver, name: String, size: Long?): Pair<String, String>? =
        runCatching {
            val selection = buildString {
                append("${MediaStore.MediaColumns.DISPLAY_NAME} = ?")
                if (size != null) append(" AND ${MediaStore.MediaColumns.SIZE} = ?")
            }
            val args = listOfNotNull(name, size?.toString()).toTypedArray()
            resolver.query(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                selection,
                args,
                null,
            )?.use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
        }.getOrNull()

    private fun save(resolver: ContentResolver, file: File, name: String, folder: Pair<String, String>?): String {
        // MediaStore refuses videos outside DCIM/, Movies/, Pictures/ and Download/; fall back then.
        val (uri, dir) = folder?.let { (volume, dir) -> runCatching { insert(resolver, volume, dir, name) }.getOrNull()?.let { it to dir } }
            ?: (insert(resolver, MediaStore.VOLUME_EXTERNAL_PRIMARY, FALLBACK_DIR, name) to FALLBACK_DIR)
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        // MediaStore appends " (1)" etc. when the name is taken.
        val savedName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return dir + (savedName ?: name)
    }

    private fun insert(resolver: ContentResolver, volume: String, dir: String, name: String): Uri {
        val collection = if (dir.startsWith(Environment.DIRECTORY_DOWNLOADS)) {
            MediaStore.Downloads.getContentUri(volume)
        } else {
            MediaStore.Video.Media.getContentUri(volume)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(collection, values) ?: error("Could not create $dir$name")
    }
}
