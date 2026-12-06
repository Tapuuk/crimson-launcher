package com.phonelauncher.core.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.phonelauncher.core.model.DeletedIcon
import com.phonelauncher.core.model.InstanceIcon
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.SavedIcon
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

@Singleton
class InstanceIconStoreImpl @Inject constructor(
    private val paths: LauncherPaths,
    @IoDispatcher private val io: CoroutineDispatcher,
) : InstanceIconStore {

    private val iconsDir get() = File(paths.root, InstanceIcon.LIBRARY_DIR)
    private val lock = Mutex()
    private val _saved = MutableStateFlow<List<SavedIcon>>(emptyList())
    private val legacyToSaved = ConcurrentHashMap<String, String>()
    private var legacyScanned = false

    override fun file(instanceId: String): File = File(paths.gameDir(instanceId), InstanceIcon.FILE_NAME)

    override fun file(instanceId: String, key: String): File {
        val savedId = InstanceIcon.savedId(key)
        if (savedId != null) return iconFile(savedId)
        return file(instanceId)
    }

    override fun savedIcons(): Flow<List<SavedIcon>> = _saved.asStateFlow()

    override fun savedKeyForLegacy(instanceId: String): String? = legacyToSaved[instanceId]

    override suspend fun refreshSaved() {
        withContext(io) {
            lock.withLock {
                scanLegacyOnceLocked()
                emitSavedLocked()
            }
        }
    }

    override suspend fun save(instanceId: String, image: InputStream): String? = withContext(io) {
        val bytes = image.readBytesCapped(MAX_INPUT_BYTES) ?: return@withContext null
        val square = squareIcon(bytes) ?: return@withContext null
        val pngBytes = try {
            ByteArrayOutputStream().also { out ->
                if (!square.compress(Bitmap.CompressFormat.PNG, 100, out)) return@withContext null
            }.toByteArray()
        } finally {
            square.recycle()
        }
        val id = hashPrefix(pngBytes)
        val key = InstanceIcon.savedKey(id)
        lock.withLock {
            scanLegacyOnceLocked()
            if (!writeLibraryPng(id, pngBytes, touchNow = true)) return@withContext null
            emitSavedLocked()
        }
        key
    }

    override suspend fun importLegacy(instanceId: String): String? = withContext(io) {
        lock.withLock {
            scanLegacyOnceLocked()
            importLegacyFileLocked(instanceId, file(instanceId))
                ?.also { emitSavedLocked() }
        }
    }

    override suspend fun deleteSaved(key: String): DeletedIcon = withContext(io) {
        val id = InstanceIcon.savedId(key) ?: return@withContext DeletedIcon(deleted = false)
        lock.withLock {
            scanLegacyOnceLocked()
            var deleted = iconFile(id).let { it.isFile && it.delete() }
            val affected = linkedSetOf<String>()
            val instanceDirs = paths.instancesDir.listFiles().orEmpty().filter { it.isDirectory }
            for (dir in instanceDirs) {
                val legacy = runCatching { file(dir.name) }.getOrNull() ?: continue
                val mapped = legacyToSaved[dir.name] == key
                val matches = mapped || (legacy.isFile && legacyHash(legacy) == id)
                if (matches) {
                    val removed = legacy.isFile && legacy.delete()
                    if (removed) deleted = true
                    if (removed || mapped) affected += dir.name
                    legacyToSaved.remove(dir.name)
                }
            }
            legacyToSaved.entries.removeAll { it.value == key }
            emitSavedLocked()
            DeletedIcon(deleted = deleted, affectedInstanceIds = affected)
        }
    }

    private fun iconFile(id: String): File = File(iconsDir, "$id.png")

    private fun scanLegacyOnceLocked() {
        if (legacyScanned) return
        legacyScanned = true
        val dirs = paths.instancesDir.listFiles().orEmpty().filter { it.isDirectory }
        for (dir in dirs) {
            val legacy = runCatching { file(dir.name) }.getOrNull() ?: continue
            if (legacy.isFile) importLegacyFileLocked(dir.name, legacy)
        }
    }

    private fun importLegacyFileLocked(instanceId: String, legacy: File): String? {
        if (!legacy.isFile) return null
        val bytes = runCatching { legacy.inputStream().use { it.readBytesCapped(MAX_INPUT_BYTES) } }.getOrNull() ?: return null
        val id = hashPrefix(bytes)
        val key = InstanceIcon.savedKey(id)
        if (!iconFile(id).isFile && !writeLibraryPng(id, bytes, touchNow = false, mtime = legacy.lastModified())) return null
        legacyToSaved[instanceId] = key
        return key
    }

    private fun legacyHash(legacy: File): String? {
        val bytes = runCatching { legacy.inputStream().use { it.readBytesCapped(MAX_INPUT_BYTES) } }.getOrNull() ?: return null
        return hashPrefix(bytes)
    }

    private fun writeLibraryPng(id: String, pngBytes: ByteArray, touchNow: Boolean, mtime: Long = 0L): Boolean {
        val target = iconFile(id)
        target.parentFile?.mkdirs()
        if (target.isFile) {
            if (touchNow) target.setLastModified(System.currentTimeMillis())
            return true
        }
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            tmp.outputStream().use { it.write(pngBytes) }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) return false
            }
            val stamp = if (touchNow || mtime <= 0L) System.currentTimeMillis() else mtime
            target.setLastModified(stamp)
            true
        } finally {
            tmp.delete()
        }
    }

    private fun emitSavedLocked() {
        val files = iconsDir.listFiles().orEmpty()
        val items = files.mapNotNull { f ->
            if (!f.isFile || f.extension != "png") return@mapNotNull null
            val key = InstanceIcon.savedKey(f.nameWithoutExtension)
            if (InstanceIcon.savedId(key) == null) return@mapNotNull null
            SavedIcon(key = key, file = f, addedAtEpochMs = f.lastModified())
        }.sortedWith(compareByDescending<SavedIcon> { it.addedAtEpochMs }.thenBy { it.key })
        _saved.value = items
    }

    private fun hashPrefix(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(HASH_HEX_LEN) {
            for (i in 0 until HASH_HEX_LEN / 2) {
                val b = digest[i].toInt() and 0xff
                append(HEX_CHARS[b ushr 4])
                append(HEX_CHARS[b and 0x0f])
            }
        }
    }

    private fun InputStream.readBytesCapped(cap: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > cap) return null
        }
        return out.toByteArray()
    }

    companion object {
        const val ICON_PX = 256
        private const val MAX_INPUT_BYTES = 40 * 1024 * 1024
        private const val MAX_DECODE_SIDE = 4096
        private const val HASH_HEX_LEN = 32
        private const val HEX_CHARS = "0123456789abcdef"

        /**
         * Decodes at the smallest size that still covers [ICON_PX] (and no side over [MAX_DECODE_SIDE]),
         * crops the centre square, scales it to [ICON_PX] and turns it upright from the EXIF orientation.
         */
        fun squareIcon(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = sampleSize(bounds.outWidth, bounds.outHeight)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val side = min(decoded.width, decoded.height)
            val cropped = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
            val size = min(side, ICON_PX)
            val scaled = Bitmap.createScaledBitmap(cropped, size, size, true)
            if (cropped !== decoded && cropped !== scaled) cropped.recycle()
            if (scaled !== decoded) decoded.recycle()
            return upright(scaled, orientation(bytes))
        }

        fun sampleSize(width: Int, height: Int): Int {
            val short = min(width, height)
            val long = max(width, height)
            var sample = 1
            while (short / (sample * 2) >= ICON_PX || long / sample > MAX_DECODE_SIDE) sample *= 2
            return sample
        }

        private fun orientation(bytes: ByteArray): Int = try {
            ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        /** The crop is a centred square, so turning it after cropping gives the same result as turning the photo first. */
        fun upright(square: Bitmap, orientation: Int): Bitmap {
            val m = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
                else -> return square
            }
            val turned = Bitmap.createBitmap(square, 0, 0, square.width, square.height, m, true)
            if (turned !== square) square.recycle()
            return turned
        }
    }
}
