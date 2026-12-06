package com.phonelauncher.compat.testing

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes minimal but valid class files; the constant pool uses every tag type 1-20. */
object ClassBytes {
    fun of(
        name: String,
        major: Int = 61,
        classRefs: List<String> = emptyList(),
        strings: List<String> = emptyList(),
        /** Written as a class-retention `@Mixin(value = [...], targets = [...])` annotation. */
        mixinClasses: List<String> = emptyList(),
        mixinTargets: List<String> = emptyList(),
    ): ByteArray {
        val pool = Pool()
        val self = pool.clazz(name)
        val sup = pool.clazz("java/lang/Object")
        classRefs.forEach { pool.clazz(it) }
        strings.forEach { pool.utf8(it) }
        val run = pool.utf8("run")
        val voidDesc = pool.utf8("()V")
        val text = pool.utf8("a string")
        val module = pool.utf8("some.module")
        val pkg = pool.utf8("some/pkg")
        val nat = pool.add(12) { u2(run); u2(voidDesc) }
        val method = pool.add(10) { u2(sup); u2(nat) }
        pool.add(9) { u2(self); u2(nat) }
        pool.add(11) { u2(sup); u2(nat) }
        pool.add(3) { writeInt(42) }
        pool.add(4) { writeFloat(1.5f) }
        pool.wide(5) { writeLong(7L) }
        pool.wide(6) { writeDouble(2.5) }
        pool.add(8) { u2(text) }
        pool.add(15) { writeByte(6); u2(method) }
        pool.add(16) { u2(voidDesc) }
        pool.add(17) { u2(0); u2(nat) }
        pool.add(18) { u2(0); u2(nat) }
        pool.add(19) { u2(module) }
        pool.add(20) { u2(pkg) }
        pool.utf8("é中\u0000")
        val mixin = mixinClasses.isNotEmpty() || mixinTargets.isNotEmpty()
        val annotations = if (mixin) annotationsAttribute(pool, mixinClasses, mixinTargets) else null
        val extraAttr = pool.utf8("Extra")

        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(0xCAFEBABE.toInt())
            writeShort(0)
            writeShort(major)
            writeShort(pool.count)
            write(pool.bytes.toByteArray())
            writeShort(0x21)
            writeShort(self)
            writeShort(sup)
            writeShort(0)
            repeat(2) { // one field and one method, each with an attribute the reader has to skip
                writeShort(1)
                writeShort(0); writeShort(run); writeShort(voidDesc)
                writeShort(1); writeShort(extraAttr); writeInt(3); write(byteArrayOf(1, 2, 3))
            }
            if (annotations == null) {
                writeShort(0)
            } else {
                writeShort(1)
                write(annotations)
            }
        }
        return out.toByteArray()
    }

    private fun annotationsAttribute(pool: Pool, classes: List<String>, targets: List<String>): ByteArray {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).apply {
            writeShort(2)
            // an unrelated annotation first, with a nested annotation and an enum, so skipping is exercised
            writeShort(pool.utf8("Lorg/example/Other;"))
            writeShort(3)
            writeShort(pool.utf8("inner")); writeByte('@'.code); writeShort(pool.utf8("Lorg/example/Inner;")); writeShort(0)
            writeShort(pool.utf8("value")); writeByte('s'.code); writeShort(pool.utf8("Lcom/mojang/blaze3d/systems/RenderSystem;"))
            writeShort(pool.utf8("kind")); writeByte('e'.code); writeShort(pool.utf8("Lorg/example/Kind;")); writeShort(pool.utf8("A"))
            writeShort(pool.utf8("Lorg/spongepowered/asm/mixin/Mixin;"))
            writeShort(3)
            writeShort(pool.utf8("value")); writeByte('['.code); writeShort(classes.size)
            classes.forEach { writeByte('c'.code); writeShort(pool.utf8("L$it;")) }
            writeShort(pool.utf8("targets")); writeByte('['.code); writeShort(targets.size)
            targets.forEach { writeByte('s'.code); writeShort(pool.utf8(it)) }
            writeShort(pool.utf8("priority")); writeByte('I'.code); writeShort(pool.add(3) { writeInt(1000) })
        }
        val attr = ByteArrayOutputStream()
        DataOutputStream(attr).apply {
            writeShort(pool.utf8("RuntimeInvisibleAnnotations"))
            writeInt(body.size())
            write(body.toByteArray())
        }
        return attr.toByteArray()
    }

    private fun DataOutputStream.u2(v: Int) = writeShort(v)

    private class Pool {
        val bytes = ByteArrayOutputStream()
        private val data = DataOutputStream(bytes)
        var count = 1
        private val utf8s = HashMap<String, Int>()

        fun utf8(s: String): Int = utf8s.getOrPut(s) { add(1) { writeUTF(s) } }
        fun clazz(name: String): Int { val n = utf8(name); return add(7) { writeShort(n) } }

        fun add(tag: Int, body: DataOutputStream.() -> Unit): Int {
            data.writeByte(tag); data.body(); return count++
        }

        fun wide(tag: Int, body: DataOutputStream.() -> Unit): Int {
            val i = add(tag, body); count++; return i
        }
    }
}

object ElfBytes {
    const val AARCH64 = 183
    const val ARM = 40
    const val X86_64 = 62

    fun of(machine: Int): ByteArray = ByteArray(64).also {
        it[0] = 0x7F; it[1] = 'E'.code.toByte(); it[2] = 'L'.code.toByte(); it[3] = 'F'.code.toByte()
        it[4] = if (machine == ARM) 1 else 2
        it[5] = 1
        it[18] = (machine and 0xFF).toByte()
        it[19] = (machine shr 8).toByte()
    }
}

class JarBuilder {
    private val entries = LinkedHashMap<String, ByteArray>()

    fun file(name: String, bytes: ByteArray) = apply { entries[name] = bytes }
    fun text(name: String, text: String) = file(name, text.toByteArray())
    fun clazz(
        name: String,
        major: Int = 61,
        classRefs: List<String> = emptyList(),
        strings: List<String> = emptyList(),
        mixinClasses: List<String> = emptyList(),
        mixinTargets: List<String> = emptyList(),
    ) = file("$name.class", ClassBytes.of(name, major, classRefs, strings, mixinClasses, mixinTargets))
    fun nested(name: String, jar: JarBuilder) = file(name, jar.bytes())

    fun fabric(id: String = "testmod", minecraft: String = "1.21.x", extra: String = "") = text(
        "fabric.mod.json",
        """{"schemaVersion":1,"id":"$id","version":"1.0.0","name":"Test Mod",
           "depends":{"fabricloader":">=0.15","minecraft":"$minecraft","java":">=17"$extra}}""",
    )

    fun bytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun writeTo(file: File): File = file.also { it.writeBytes(bytes()) }
}

/** Stored entries with local headers only; unlike ZipOutputStream it allows repeated names. */
object RawZip {
    fun stored(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        fun le(v: Long, bytes: Int) = repeat(bytes) { out.write(((v shr (8 * it)) and 0xFF).toInt()) }
        for ((name, data) in entries) {
            val crc = java.util.zip.CRC32().apply { update(data) }.value
            val n = name.toByteArray()
            le(0x04034b50, 4); le(20, 2); le(0, 2); le(0, 2); le(0, 2); le(0, 2)
            le(crc, 4); le(data.size.toLong(), 4); le(data.size.toLong(), 4)
            le(n.size.toLong(), 2); le(0, 2)
            out.write(n); out.write(data)
        }
        return out.toByteArray()
    }
}
