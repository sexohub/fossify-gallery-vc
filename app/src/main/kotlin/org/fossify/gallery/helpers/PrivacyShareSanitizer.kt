package org.fossify.gallery.helpers

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.isVideoFast
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.lang.reflect.Modifier

@Suppress("TooManyFunctions")
object PrivacyShareSanitizer {
    private const val CACHE_DIR_NAME = "privacy_share"
    private const val SESSION_MAX_AGE_MS = 60 * 60 * 1000L
    private const val VIDEO_BUFFER_SIZE = 4 * 1024 * 1024
    private const val COPY_BUFFER_SIZE = 8192
    private const val PNG_CHUNK_BYTES = 4
    private const val PNG_CHUNK_CRC_BYTES = 4L

    @Suppress("MagicNumber")
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val PNG_METADATA_CHUNKS = setOf("tEXt", "zTXt", "iTXt", "eXIf", "tIME")
    private val exifTags: List<String> by lazy {
        ExifInterface::class.java.fields.mapNotNull { field ->
            if (!Modifier.isStatic(field.modifiers) || !field.name.startsWith("TAG_")) {
                return@mapNotNull null
            }
            if (field.type != String::class.java) {
                return@mapNotNull null
            }
            field.get(null) as? String
        }.distinct()
    }

    data class SanitizedFile(
        val file: File,
        val originalPath: String,
        val cleaned: Boolean
    )

    fun cleanupExpired(context: Context) {
        val root = File(context.cacheDir, CACHE_DIR_NAME)
        val cutoff = System.currentTimeMillis() - SESSION_MAX_AGE_MS
        root.listFiles()?.forEach { session ->
            if (session.isDirectory && session.lastModified() < cutoff) {
                session.deleteRecursively()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    fun prepareFiles(
        context: Context,
        paths: List<String>,
        stripLocation: Boolean,
        stripMetadata: Boolean
    ): ArrayList<SanitizedFile> {
        val result = ArrayList<SanitizedFile>(paths.size)
        if (!stripLocation && !stripMetadata) {
            paths.forEach { result.add(SanitizedFile(File(it), it, true)) }
            return result
        }

        cleanupExpired(context)
        val cacheRoot = File(context.cacheDir, CACHE_DIR_NAME)
        val sessionDir = File(cacheRoot, "${System.currentTimeMillis()}_${System.nanoTime()}")
        if (!sessionDir.mkdirs()) {
            paths.forEach { result.add(SanitizedFile(File(it), it, false)) }
            return result
        }

        paths.forEachIndexed { index, path ->
            val source = File(path)
            val sanitized = try {
                if (source.isFile) {
                    sanitizeFile(source, sessionDir, index, stripMetadata)
                } else {
                    null
                }
            } catch (e: Exception) {
                null
            }

            if (sanitized != null && sanitized.isFile && sanitized.length() > 0L) {
                result.add(SanitizedFile(sanitized, path, true))
            } else {
                result.add(SanitizedFile(source, path, false))
            }
        }
        return result
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun sanitizeFile(
        source: File,
        sessionDir: File,
        index: Int,
        stripMetadata: Boolean
    ): File? {
        val itemDir = File(sessionDir, "item_$index")
        if (!itemDir.mkdirs() && !itemDir.isDirectory) {
            return null
        }

        return if (isVideo(source)) {
            val outputName = replaceExtension(source.name, "mp4")
            val output = File(itemDir, outputName)
            sanitizeVideo(source, output)
        } else {
            val output = File(itemDir, source.name.ifEmpty { "shared_$index" })
            sanitizeImage(source, output, stripMetadata)
        }
    }

    private fun isVideo(source: File): Boolean {
        val mimeType = source.absolutePath.getMimeType()
        return source.absolutePath.isVideoFast() || mimeType.startsWith("video/")
    }

    private fun replaceExtension(name: String, newExtension: String): String {
        val dotIndex = name.lastIndexOf('.')
        val base = if (dotIndex > 0) name.substring(0, dotIndex) else name
        return "$base.$newExtension"
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun sanitizeImage(
        source: File,
        output: File,
        stripMetadata: Boolean
    ): File? {
        if (source.extension.equals("png", ignoreCase = true) && stripMetadata) {
            copyPngWithoutMetadata(source, output)
            return output
        }

        source.copyTo(output, overwrite = true)
        val exif = ExifInterface(output.absolutePath)
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val colorSpace = exif.getAttribute(ExifInterface.TAG_COLOR_SPACE)

        if (stripMetadata) {
            for (tag in exifTags) {
                if (tag != ExifInterface.TAG_ORIENTATION && tag != ExifInterface.TAG_COLOR_SPACE) {
                    exif.setAttribute(tag, null)
                }
            }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            if (colorSpace != null) {
                exif.setAttribute(ExifInterface.TAG_COLOR_SPACE, colorSpace)
            }
        } else {
            for (tag in exifTags) {
                if (tag.startsWith("GPS") || tag == ExifInterface.TAG_XMP) {
                    exif.setAttribute(tag, null)
                }
            }
        }
        exif.saveAttributes()
        return output
    }

    private fun copyPngWithoutMetadata(source: File, output: File) {
        DataInputStream(BufferedInputStream(source.inputStream())).use { input ->
            readPngSignature(input)
            BufferedOutputStream(FileOutputStream(output)).use { out ->
                out.write(PNG_SIGNATURE)
                copyPngChunks(input, out)
            }
        }
    }

    private fun readPngSignature(input: DataInputStream) {
        val signature = ByteArray(PNG_SIGNATURE.size)
        input.readFully(signature)
        if (!signature.contentEquals(PNG_SIGNATURE)) {
            throw IOException("Invalid PNG signature")
        }
    }

    private fun copyPngChunks(input: DataInputStream, output: BufferedOutputStream) {
        val lengthBytes = ByteArray(PNG_CHUNK_BYTES)
        val typeBytes = ByteArray(PNG_CHUNK_BYTES)
        while (true) {
            input.readFully(lengthBytes)
            input.readFully(typeBytes)
            val length = ByteBuffer.wrap(lengthBytes).int.toLong()
            if (length < 0) {
                throw IOException("Invalid PNG chunk length")
            }
            val type = String(typeBytes, Charsets.US_ASCII)
            val keep = type !in PNG_METADATA_CHUNKS
            if (keep) {
                output.write(lengthBytes)
                output.write(typeBytes)
            }
            copyStreamBytes(input, if (keep) output else null, length)
            copyStreamBytes(input, if (keep) output else null, PNG_CHUNK_CRC_BYTES)
            if (type == "IEND") {
                return
            }
        }
    }

    private fun copyStreamBytes(
        input: DataInputStream,
        output: BufferedOutputStream?,
        count: Long
    ) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var remaining = count
        while (remaining > 0L) {
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read < 0) {
                throw IOException("Unexpected end of file")
            }
            output?.write(buffer, 0, read)
            remaining -= read
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun sanitizeVideo(source: File, output: File): File? {
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            extractor = MediaExtractor()
            extractor.setDataSource(source.absolutePath)
            val selected = selectTracks(extractor)
            if (selected.formats.isEmpty()) {
                return null
            }

            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackMap = HashMap<Int, Int>()
            selected.formats.forEachIndexed { index, format ->
                trackMap[selected.tracks[index]] = muxer.addTrack(format)
            }
            val rotation = getVideoRotation(source)
            if (rotation != 0) {
                muxer.setOrientationHint(rotation)
            }
            muxer.start()
            muxerStarted = true
            copyVideoSamples(extractor, muxer, trackMap)
            muxer.stop()
            muxerStarted = false
            output
        } catch (e: Exception) {
            output.delete()
            null
        } finally {
            releaseVideoResources(extractor, muxer, muxerStarted)
        }
    }

    private data class SelectedTracks(
        val tracks: ArrayList<Int>,
        val formats: ArrayList<MediaFormat>
    )

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun selectTracks(extractor: MediaExtractor): SelectedTracks {
        val tracks = ArrayList<Int>()
        val formats = ArrayList<MediaFormat>()
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                extractor.selectTrack(index)
                tracks.add(index)
                formats.add(format)
            }
        }
        return SelectedTracks(tracks, formats)
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun copyVideoSamples(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        trackMap: HashMap<Int, Int>
    ) {
        val buffer = ByteBuffer.allocate(VIDEO_BUFFER_SIZE)
        val info = MediaCodec.BufferInfo()
        var sampleTrack = extractor.sampleTrackIndex
        while (sampleTrack >= 0) {
            val outputTrack = trackMap[sampleTrack] ?: return
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) {
                return
            }
            info.set(0, sampleSize, extractor.sampleTime, extractor.sampleFlags)
            muxer.writeSampleData(outputTrack, buffer, info)
            extractor.advance()
            sampleTrack = extractor.sampleTrackIndex
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException", "NestedBlockDepth")
    private fun releaseVideoResources(
        extractor: MediaExtractor?,
        muxer: MediaMuxer?,
        muxerStarted: Boolean
    ) {
        try {
            if (muxerStarted) {
                muxer?.stop()
            }
        } catch (ignored: Exception) {
        }
        try {
            muxer?.release()
        } catch (ignored: Exception) {
        }
        try {
            extractor?.release()
        } catch (ignored: Exception) {
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun getVideoRotation(source: File): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(source.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            0
        } finally {
            try {
                retriever.release()
            } catch (ignored: Exception) {
            }
        }
    }
}
