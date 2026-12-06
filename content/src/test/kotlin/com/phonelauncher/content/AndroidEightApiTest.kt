package com.phonelauncher.content

import com.phonelauncher.content.worlds.WorldDataPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile

/**
 * Unit tests run on the desktop JDK, where Java 9 to 21 methods exist, so a call to one passes here and fails on an
 * Android 8 phone. Kotlin picks such a member over its own extension of the same name (`Stream.toList()`).
 */
class AndroidEightApiTest {
    private val missingOnAndroid8 = setOf(
        "java/util/stream/Stream.toList",
        "java/util/List.getFirst", "java/util/List.getLast", "java/util/List.removeFirst", "java/util/List.removeLast",
        "java/util/List.reversed", "java/util/List.of", "java/util/List.copyOf", "java/util/Set.of", "java/util/Map.of",
        "java/lang/String.isBlank", "java/lang/String.strip", "java/lang/String.lines", "java/lang/String.repeat",
        "java/util/Optional.isEmpty",
        "java/io/InputStream.readNBytes", "java/io/InputStream.readAllBytes", "java/io/InputStream.transferTo",
        "java/nio/file/Files.readString", "java/nio/file/Files.writeString",
    )

    @Test
    fun noCodeHereCallsJavaMethodsAndroidEightLacks() {
        val root = File(WorldDataPacks::class.java.protectionDomain.codeSource.location.toURI())
        val classes: List<Pair<String, ByteArray>> = if (root.isDirectory) {
            root.walk().filter { it.extension == "class" }.map { f -> f.relativeTo(root).path to f.readBytes() }.toList()
        } else {
            ZipFile(root).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.map { e -> e.name to zip.getInputStream(e).use { it.readBytes() } }.toList()
            }
        }
        assertTrue("No classes found at $root", classes.any { it.first.endsWith("WorldDataPacks.class") })
        val found = classes.flatMap { (name, bytes) -> methodRefs(bytes).filter { it in missingOnAndroid8 }.map { "$name: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    private fun methodRefs(bytes: ByteArray): List<String> = DataInputStream(bytes.inputStream()).use { input ->
        input.skipBytes(8)
        val count = input.readUnsignedShort()
        val utf = arrayOfNulls<String>(count)
        val pairs = HashMap<Int, Pair<Int, Int>>()
        val classes = HashMap<Int, Int>()
        val refs = ArrayList<Pair<Int, Int>>()
        var i = 1
        while (i < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf[i] = input.readUTF()
                3, 4 -> input.skipBytes(4)
                5, 6 -> { input.skipBytes(8); i++ }
                7 -> classes[i] = input.readUnsignedShort()
                8, 16, 19, 20 -> input.skipBytes(2)
                10, 11 -> refs += input.readUnsignedShort() to input.readUnsignedShort()
                9, 17, 18 -> input.skipBytes(4)
                12 -> pairs[i] = input.readUnsignedShort() to input.readUnsignedShort()
                15 -> input.skipBytes(3)
                else -> error("Unknown constant tag $tag")
            }
            i++
        }
        refs.map { (cls, nameAndType) -> "${utf[classes.getValue(cls)]}.${utf[pairs.getValue(nameAndType).first]}" }
    }
}
