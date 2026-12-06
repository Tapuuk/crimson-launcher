package com.phonelauncher.compat.scan

internal class ClassFileInfo(
    val major: Int,
    val minor: Int,
    val className: String?,
    /** Names from CONSTANT_Class entries, e.g. "org/lwjgl/opengl/GL45". */
    val classRefs: List<String>,
    /** Every CONSTANT_Utf8 value: names, descriptors, signatures, annotation strings. */
    val utf8: List<String>,
    /** Internal names from the class's `@Mixin` annotation, both `value` classes and `targets` strings. */
    val mixinTargets: List<String> = emptyList(),
)

/** Reads the header and constant pool of a class file without loading it. */
internal object ClassFileReader {
    private const val MAGIC = 0xCAFEBABE.toInt()
    private const val MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;"

    fun read(bytes: ByteArray): ClassFileInfo? = try {
        parse(Cursor(bytes))
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun parse(c: Cursor): ClassFileInfo? {
        if (c.u4() != MAGIC) return null
        val minor = c.u2()
        val major = c.u2()
        val count = c.u2()
        val utf8 = arrayOfNulls<String>(count)
        val classNameIndex = IntArray(count)
        var i = 1
        while (i < count) {
            when (val tag = c.u1()) {
                1 -> utf8[i] = c.modifiedUtf8(c.u2())
                3, 4 -> c.skip(4)
                5, 6 -> { c.skip(8); i++ } // long and double take two slots
                7 -> classNameIndex[i] = c.u2()
                8, 16, 19, 20 -> c.skip(2)
                9, 10, 11, 12, 17, 18 -> c.skip(4)
                15 -> c.skip(3)
                else -> throw IllegalArgumentException("bad constant tag $tag")
            }
            i++
        }
        c.skip(2) // access_flags
        val thisIndex = c.u2()
        val classRefs = classNameIndex.filter { it != 0 }.mapNotNull { utf8.getOrNull(it) }
        val thisName = classNameIndex.getOrNull(thisIndex)?.let { utf8.getOrNull(it) }
        val names = utf8.filterNotNull()
        // A class cut off by the size cap still has a usable constant pool.
        val targets = if (MIXIN in names) {
            try {
                mixinTargets(c, utf8)
            } catch (_: IndexOutOfBoundsException) {
                emptyList()
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
        } else {
            emptyList()
        }
        return ClassFileInfo(major, minor, thisName, classRefs, names, targets)
    }

    private fun mixinTargets(c: Cursor, utf8: Array<String?>): List<String> {
        c.skip(2) // super_class
        c.skip(2 * c.u2())
        repeat(2) { // fields, then methods
            repeat(c.u2()) {
                c.skip(6)
                repeat(c.u2()) { c.skip(2); c.skip(c.u4()) }
            }
        }
        val out = ArrayList<String>()
        repeat(c.u2()) {
            val name = utf8.getOrNull(c.u2())
            val len = c.u4()
            if (name == "RuntimeInvisibleAnnotations" || name == "RuntimeVisibleAnnotations") {
                repeat(c.u2()) { annotation(c, utf8, out, top = true) }
            } else {
                c.skip(len)
            }
        }
        return out
    }

    private fun annotation(c: Cursor, utf8: Array<String?>, out: MutableList<String>, top: Boolean) {
        val type = utf8.getOrNull(c.u2())
        val isMixin = top && type == MIXIN
        repeat(c.u2()) {
            val element = utf8.getOrNull(c.u2())
            val keep = isMixin && (element == "value" || element == "targets")
            elementValue(c, utf8, if (keep) out else null)
        }
    }

    private fun elementValue(c: Cursor, utf8: Array<String?>, out: MutableList<String>?) {
        when (val tag = c.u1().toChar()) {
            'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> c.skip(2)
            's' -> utf8.getOrNull(c.u2())?.let { s -> out?.add(s.replace('.', '/')) }
            'c' -> utf8.getOrNull(c.u2())?.let { d ->
                if (d.startsWith("L") && d.endsWith(";")) out?.add(d.substring(1, d.length - 1))
            }
            'e' -> c.skip(4)
            '@' -> annotation(c, utf8, ArrayList(), top = false)
            '[' -> repeat(c.u2()) { elementValue(c, utf8, out) }
            else -> throw IllegalArgumentException("bad element tag $tag")
        }
    }

    private class Cursor(private val b: ByteArray) {
        var p = 0
        fun u1(): Int = b[p++].toInt() and 0xFF
        fun u2(): Int = (u1() shl 8) or u1()
        fun u4(): Int = (u2() shl 16) or u2()
        fun skip(n: Int) {
            if (p + n > b.size) throw IndexOutOfBoundsException()
            p += n
        }

        fun modifiedUtf8(len: Int): String {
            val end = p + len
            if (end > b.size) throw IndexOutOfBoundsException()
            val sb = StringBuilder(len)
            while (p < end) {
                val x = u1()
                when {
                    x < 0x80 -> sb.append(x.toChar())
                    x and 0xE0 == 0xC0 -> sb.append((((x and 0x1F) shl 6) or (u1() and 0x3F)).toChar())
                    x and 0xF0 == 0xE0 -> {
                        val y = u1()
                        val z = u1()
                        sb.append((((x and 0x0F) shl 12) or ((y and 0x3F) shl 6) or (z and 0x3F)).toChar())
                    }
                    else -> throw IllegalArgumentException("bad utf8")
                }
            }
            if (p != end) throw IllegalArgumentException("bad utf8 length")
            return sb.toString()
        }
    }
}

internal object Elf {
    const val EM_386 = 3
    const val EM_ARM = 40
    const val EM_X86_64 = 62
    const val EM_AARCH64 = 183

    /** e_machine from the first 20 bytes of an ELF file, or null when it isn't ELF. */
    fun machine(header: ByteArray): Int? {
        if (header.size < 20) return null
        if (header[0] != 0x7F.toByte() || header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
        ) return null
        val lo = header[18].toInt() and 0xFF
        val hi = header[19].toInt() and 0xFF
        return when (header[5].toInt()) {
            1 -> lo or (hi shl 8)
            2 -> (lo shl 8) or hi
            else -> null
        }
    }
}
