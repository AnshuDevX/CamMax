package com.anshuabhya.cammax.storage

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import com.anshuabhya.cammax.recording.ClipGeometry
import androidx.exifinterface.media.ExifInterface
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.first
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns.*
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.anshuabhya.cammax.*
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val Context.preferences by preferencesDataStore("cammax")

class Album(private val context: Context) {
    private val resolver = context.contentResolver
    val lastVideo=kotlinx.coroutines.flow.MutableStateFlow<Uri?>(null)
    val thumbnail=kotlinx.coroutines.flow.MutableStateFlow<Bitmap?>(null)
    private fun refresh(uri:Uri,video:Boolean) {
        // A thumbnail failure must never invalidate a committed capture.
        runCatching {
            val image=if(Build.VERSION.SDK_INT>=29 && uri.scheme=="content")
                resolver.loadThumbnail(uri,android.util.Size(144,144),null)
            else if(video) {
                val reader=android.media.MediaMetadataRetriever()
                try {
                    reader.setDataSource(context,uri)
                    if(Build.VERSION.SDK_INT>=27) reader.getScaledFrameAtTime(0,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,144,144)
                    else android.media.ThumbnailUtils.createVideoThumbnail(requireNotNull(uri.path),MediaStore.Video.Thumbnails.MINI_KIND)
                } finally { reader.release() }
            } else {
                val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opt) }
                opt.inJustDecodeBounds=false
                while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize>288) opt.inSampleSize*=2
                val b=resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opt) } ?: return
                val exif=resolver.openInputStream(uri)?.use { ExifInterface(it) }
                val matrix=android.graphics.Matrix().apply {
                    if(exif?.isFlipped==true) postScale(-1f,1f)
                    postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
                }
                Bitmap.createBitmap(b,0,0,b.width,b.height,matrix,true)
            }
            if(image!=null) thumbnail.value=image
        }
    }
    private val sequence = longPreferencesKey("lastMedia")
    private val path = Environment.DIRECTORY_DCIM + "/Camera/"

    companion object { private val lock = Mutex() }

    @Suppress("DEPRECATION")
    private fun legacyFolder() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Camera")

    private fun highestVisible(): Long {
        if (Build.VERSION.SDK_INT < 29)
            return legacyFolder().list()?.mapNotNull(::mediaNumber)?.maxOrNull() ?: 0L
        var highest = 0L
        for (collection in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            try {
                resolver.query(collection, arrayOf(DISPLAY_NAME),
                    "$RELATIVE_PATH = ? AND $DISPLAY_NAME LIKE ?", arrayOf(path, "CAMX_%"), null)?.use {
                    while (it.moveToNext()) highest = maxOf(highest, mediaNumber(it.getString(0) ?: continue) ?: 0L)
                }
            } catch (_: SecurityException) {
                // Scoped storage may hide other owners. Always verify the newly inserted row.
            }
        }
        return highest
    }

    class Target(val name: String, val uri: Uri, val stream: OutputStream, val file: File?)

    suspend fun reserve(format: Format): Target = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            val visible = highestVisible()
            repeat(512) {
                val state = context.preferences.edit { it[sequence] = nextNumber(it[sequence] ?: 0, visible) }
                val name = fileName(state[sequence]!!, format)
                if (Build.VERSION.SDK_INT < 29) {
                    val dir = legacyFolder()
                    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot open Camera album")
                    val file = File(dir, name)
                    if (!file.createNewFile()) return@repeat
                    try {
                        return@withLock Target(name, Uri.fromFile(file), file.outputStream(), file)
                    } catch (e: Exception) { file.delete(); throw e }
                }
                val collection = if (format != Format.VIDEO) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                val uri = resolver.insert(collection, ContentValues().apply {
                    put(DISPLAY_NAME, name)
                    put(MIME_TYPE, format.mime)
                    put(RELATIVE_PATH, path)
                    put(IS_PENDING, 1)
                }) ?: throw IOException("Cannot create media")
                try {
                    val exact = resolver.query(uri, arrayOf(DISPLAY_NAME, RELATIVE_PATH), null, null, null)?.use {
                        it.moveToFirst() && it.getString(0) == name && it.getString(1).trimEnd('/') == path.trimEnd('/')
                    } ?: throw IOException("Unable to verify file name")
                    if (exact) {
                        val stream = if (format == Format.VIDEO)
                            ParcelFileDescriptor.AutoCloseOutputStream(requireNotNull(resolver.openFileDescriptor(uri,"rw")))
                        else resolver.openOutputStream(uri) ?: throw IOException("Cannot write media")
                        return@withLock Target(name, uri,stream,null)
                    }
                } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
                check(resolver.delete(uri, null, null) == 1)
            }
            throw IOException("No free CAMX name found. Check Camera album access.")
        }
    }

    private val pending = stringSetPreferencesKey("unfinishedVideos")

    private suspend fun forget(uri: Uri) {
        context.preferences.edit { it[pending] = it[pending].orEmpty() - uri.toString() }
    }

    suspend fun beginVideo(): Target {
        val target = reserve(Format.VIDEO)
        try {
            context.preferences.edit { it[pending] = it[pending].orEmpty() + target.uri.toString() }
            return target
        } catch (e: Exception) { finish(target,false); throw e }
    }

    // Called on the recorder worker. Never discard a potentially playable MP4 on a publish failure.
    suspend fun endVideo(target: Target, wroteSamples: Boolean,expected:ClipGeometry): String {
        if (!wroteSamples) {
            finish(target,false)
            forget(target.uri)
            return "No video samples"
        }
        target.stream.close()
        return publishVideo(target.uri,expected) ?: error("Video reservation missing")
    }

    suspend fun recoverVideo(): String? = withContext(Dispatchers.IO) {
        val entries = context.preferences.data.first()[pending].orEmpty()
        entries.mapNotNull {
            try { publishVideo(Uri.parse(it)) }
            catch (_: Exception) { "Unfinalized MP4 kept pending" }
        }.joinToString("\n").ifEmpty { null }
    }

    private suspend fun publishVideo(uri: Uri,expected:ClipGeometry?=null): String? {
        val extractor = MediaExtractor()
        val result = try {
            extractor.setDataSource(context,uri,null)
            val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val video = formats.indexOfFirst { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true }
            check(video >= 0)
            extractor.selectTrack(video)
            check(extractor.sampleTime >= 0)
            val f = formats[video]
            val first = extractor.sampleTime
            var last = first
            var intervals = 0
            while (intervals<60 && extractor.advance()) {
                last = extractor.sampleTime
                intervals++
            }
            val audio = formats.indexOfFirst { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true }
            val sound = if (audio >= 0) {
                extractor.unselectTrack(video)
                extractor.selectTrack(audio)
                extractor.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                extractor.sampleTime >= 0
            } else false
            val rate = if (last>first) " · %.1f fps sampled".format(intervals*1e6/(last-first)) else ""
            val rotation = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            val mismatch=expected?.matches(f.getInteger(MediaFormat.KEY_WIDTH),f.getInteger(MediaFormat.KEY_HEIGHT),rotation)==false
            (if(mismatch) "Check playback · unexpected dimensions or rotation · " else "") +
                "${f.getString(MediaFormat.KEY_MIME)} · ${f.getInteger(MediaFormat.KEY_WIDTH)}×${f.getInteger(MediaFormat.KEY_HEIGHT)}" +
                "$rate · $rotation°" + if (sound) " · audio" else " · silent"
        } catch (e: java.io.FileNotFoundException) {
            forget(uri)
            return null
        } finally { extractor.release() }
        if (Build.VERSION.SDK_INT >= 29) {
            check(resolver.update(uri,ContentValues().apply { put(IS_PENDING,0) },null,null)==1)
        } else MediaScannerConnection.scanFile(context,arrayOf(requireNotNull(uri.path)),null,null)
        forget(uri)
        lastVideo.value=uri
        refresh(uri,true)
        return result
    }

    suspend fun extract(uri:Uri,fraction:Float,quality:Int):String=withContext(Dispatchers.IO) {
        val reader=android.media.MediaMetadataRetriever()
        try {
            reader.setDataSource(context,uri)
            val length=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: error("Duration unavailable")
            val time=((length-1).coerceAtLeast(0)*1000.0*fraction.coerceIn(0f,1f)).toLong()
            val frame=requireNotNull(reader.getFrameAtTime(time,android.media.MediaMetadataRetriever.OPTION_CLOSEST)) {
                "Frame could not be decoded"
            }
            try {
                val target=reserve(Format.PHOTO)
                var success=false
                try {
                    success=frame.compress(Bitmap.CompressFormat.JPEG,quality,target.stream)
                    check(success)
                } finally { finish(target,success) }
                "${target.name} · ${frame.width}×${frame.height}"
            } finally { frame.recycle() }
        } finally { reader.release() }
    }

    suspend fun finish(target: Target, success: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        var published = false
        try {
            target.stream.close()
            if (success) {
                if (Build.VERSION.SDK_INT >= 29) {
                    check(resolver.update(target.uri, ContentValues().apply { put(IS_PENDING, 0) }, null, null) == 1)
                } else {
                    MediaScannerConnection.scanFile(context, arrayOf(target.file!!.absolutePath), null, null)
                }
                published = true
                refresh(target.uri,false)
            }
        } finally {
            if (!published) {
                if (target.file != null) target.file.delete() else resolver.delete(target.uri, null, null)
            }
        }
    }
}
