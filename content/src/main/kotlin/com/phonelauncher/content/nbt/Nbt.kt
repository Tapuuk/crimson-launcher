package com.phonelauncher.content.nbt

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInput
import java.io.DataInputStream
import java.io.DataOutput
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Minecraft's Named Binary Tag format: big-endian, strings in modified UTF-8. */
sealed interface Tag {
    val id: kotlin.Int

    data class Byte(val value: kotlin.Byte) : Tag { override val id get() = 1 }
    data class Short(val value: kotlin.Short) : Tag { override val id get() = 2 }
    data class Int(val value: kotlin.Int) : Tag { override val id get() = 3 }
    data class Long(val value: kotlin.Long) : Tag { override val id get() = 4 }
    data class Float(val value: kotlin.Float) : Tag { override val id get() = 5 }
    data class Double(val value: kotlin.Double) : Tag { override val id get() = 6 }
    class ByteArray(val value: kotlin.ByteArray) : Tag { override val id get() = 7 }
    data class Str(val value: String) : Tag { override val id get() = 8 }
    data class List(val elementId: kotlin.Int, val items: kotlin.collections.List<Tag>) : Tag { override val id get() = 9 }
    class Compound(val entries: LinkedHashMap<String, Tag> = LinkedHashMap()) : Tag {
        override val id get() = 10
        operator fun get(name: String): Tag? = entries[name]
        operator fun set(name: String, tag: Tag) { entries[name] = tag }
        fun compound(name: String) = entries[name] as? Compound
        fun list(name: String) = entries[name] as? List
        fun string(name: String) = (entries[name] as? Str)?.value

        /** Any integer tag widened to Long, since files differ in which width they use. */
        fun long(name: String): kotlin.Long? = when (val t = entries[name]) {
            is Byte -> t.value.toLong()
            is Short -> t.value.toLong()
            is Int -> t.value.toLong()
            is Long -> t.value
            else -> null
        }
    }
    class IntArray(val value: kotlin.IntArray) : Tag { override val id get() = 11 }
    class LongArray(val value: kotlin.LongArray) : Tag { override val id get() = 12 }
}

/** A root compound and its name, which is empty in every file the game writes. */
data class NamedTag(val name: String, val tag: Tag.Compound)

object Nbt {
    private const val MAX_DEPTH = 512

    /** Level files are a few kilobytes; this keeps a hostile one from filling memory. */
    const val MAX_BYTES = 32L * 1024 * 1024
    /** Tags are counted, not just bytes: a one-byte empty compound still costs a map on the heap. Level files have a few thousand. */
    private const val MAX_TAGS = 150_000

    /** Reads at most [maxBytes] of uncompressed NBT; lengths are checked against what is left before anything is allocated. */
    fun read(input: InputStream, maxBytes: Long = MAX_BYTES): NamedTag {
        val budget = Budget(input, maxBytes)
        val data = DataInputStream(budget)
        val type = data.readUnsignedByte()
        if (type != 10) throw IOException("NBT root is tag $type, not a compound")
        val name = data.readUTF()
        return NamedTag(name, Reader(data, budget).payload(10, 0) as Tag.Compound)
    }

    fun write(root: NamedTag, output: OutputStream) {
        val data = DataOutputStream(output)
        data.writeByte(10)
        data.writeUTF(root.name)
        writePayload(data, root.tag)
        data.flush()
    }

    /** Reads a file that is gzip-compressed (level.dat) or plain (servers.dat), whichever it is. */
    fun readFile(file: File): NamedTag = BufferedInputStream(file.inputStream()).use { raw ->
        raw.mark(2)
        val gzip = raw.read() == 0x1f && raw.read() == 0x8b
        raw.reset()
        read(if (gzip) GZIPInputStream(raw) else raw)
    }

    /** Writes next to [file] and renames over it, so a failed write never leaves half a file. */
    fun writeFile(root: NamedTag, file: File, gzip: Boolean) {
        val bytes = ByteArrayOutputStream().also { out ->
            if (gzip) GZIPOutputStream(out).use { write(root, it) } else write(root, out)
        }.toByteArray()
        val tmp = File(file.parentFile, file.name + ".tmp")
        BufferedOutputStream(tmp.outputStream()).use { it.write(bytes) }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Could not replace $file")
        }
    }

    private class Reader(val data: DataInput, val budget: Budget) {
        private var tags = 0

        fun payload(type: Int, depth: Int): Tag {
            if (depth > MAX_DEPTH) throw IOException("NBT nested too deep")
            if (++tags > MAX_TAGS) throw IOException("NBT has too many tags")
            return when (type) {
                1 -> Tag.Byte(data.readByte())
                2 -> Tag.Short(data.readShort())
                3 -> Tag.Int(data.readInt())
                4 -> Tag.Long(data.readLong())
                5 -> Tag.Float(data.readFloat())
                6 -> Tag.Double(data.readDouble())
                7 -> Tag.ByteArray(ByteArray(length(1)).also { data.readFully(it) })
                8 -> Tag.Str(data.readUTF())
                9 -> {
                    val element = data.readUnsignedByte()
                    if (element !in 0..12) throw IOException("Unknown NBT tag $element")
                    val n = length(MIN_SIZE[element])
                    if (element == 0 && n > 0) throw IOException("NBT list of end tags")
                    if (n > MAX_TAGS - tags) throw IOException("NBT has too many tags")
                    val items = ArrayList<Tag>(n)
                    repeat(n) { items += payload(element, depth + 1) }
                    Tag.List(element, items)
                }
                10 -> {
                    val c = Tag.Compound()
                    while (true) {
                        val t = data.readUnsignedByte()
                        if (t == 0) break
                        val name = data.readUTF()
                        c[name] = payload(t, depth + 1)
                    }
                    c
                }
                11 -> Tag.IntArray(IntArray(length(4)) { data.readInt() })
                12 -> Tag.LongArray(LongArray(length(8)) { data.readLong() })
                else -> throw IOException("Unknown NBT tag $type")
            }
        }

        /** A length whose elements, at [elementBytes] each at least, still fit in what is left to read. */
        private fun length(elementBytes: Int): Int {
            val n = data.readInt()
            if (n < 0) throw IOException("Negative NBT length")
            if (n.toLong() * elementBytes > budget.left) throw IOException("NBT length $n is past the end of the data")
            return n
        }
    }

    /** The smallest payload of each tag type, indexed by type id. */
    private val MIN_SIZE = intArrayOf(0, 1, 2, 4, 8, 4, 8, 4, 2, 5, 1, 4, 4)

    private class Budget(input: InputStream, max: Long) : java.io.FilterInputStream(input) {
        var left = max
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) take(1)
            return b
        }

        override fun read(b: kotlin.ByteArray, off: kotlin.Int, len: kotlin.Int): kotlin.Int {
            val n = super.read(b, off, len)
            if (n > 0) take(n.toLong())
            return n
        }

        private fun take(n: kotlin.Long) {
            left -= n
            if (left < 0) throw IOException("NBT is larger than allowed")
        }
    }

    private fun writePayload(data: DataOutput, tag: Tag) {
        when (tag) {
            is Tag.Byte -> data.writeByte(tag.value.toInt())
            is Tag.Short -> data.writeShort(tag.value.toInt())
            is Tag.Int -> data.writeInt(tag.value)
            is Tag.Long -> data.writeLong(tag.value)
            is Tag.Float -> data.writeFloat(tag.value)
            is Tag.Double -> data.writeDouble(tag.value)
            is Tag.ByteArray -> { data.writeInt(tag.value.size); data.write(tag.value) }
            is Tag.Str -> data.writeUTF(tag.value)
            is Tag.List -> {
                data.writeByte(if (tag.items.isEmpty()) tag.elementId.coerceAtLeast(0) else tag.items.first().id)
                data.writeInt(tag.items.size)
                tag.items.forEach { writePayload(data, it) }
            }
            is Tag.Compound -> {
                for ((name, child) in tag.entries) {
                    data.writeByte(child.id)
                    data.writeUTF(name)
                    writePayload(data, child)
                }
                data.writeByte(0)
            }
            is Tag.IntArray -> { data.writeInt(tag.value.size); tag.value.forEach { data.writeInt(it) } }
            is Tag.LongArray -> { data.writeInt(tag.value.size); tag.value.forEach { data.writeLong(it) } }
        }
    }
}
