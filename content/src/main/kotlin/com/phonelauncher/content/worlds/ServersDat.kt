package com.phonelauncher.content.worlds

import com.phonelauncher.content.nbt.NamedTag
import com.phonelauncher.content.nbt.Nbt
import com.phonelauncher.content.nbt.Tag
import java.io.File
import java.io.IOException

/** One entry of servers.dat; [extra] keeps the tags this app doesn't edit, so a save never drops them. */
data class ServerEntry(
    val name: String,
    val address: String,
    /** The last favicon the game saw, base64 PNG without the `data:` prefix. */
    val iconBase64: String? = null,
    /** Server resource packs: true = always, false = never, null = ask. */
    val acceptTextures: Boolean? = null,
    val hidden: Boolean = false,
    val extra: Map<String, Tag> = emptyMap(),
)

/** The game's server list: an uncompressed NBT file in the instance's game folder. */
class ServersDat(gameDir: File) {
    val file = File(gameDir, "servers.dat")

    fun read(): List<ServerEntry> {
        if (!file.isFile) return emptyList()
        val list = Nbt.readFile(file).tag.list("servers") ?: return emptyList()
        return list.items.filterIsInstance<Tag.Compound>().map { c ->
            ServerEntry(
                name = c.string("name").orEmpty(),
                address = c.string("ip").orEmpty(),
                iconBase64 = c.string("icon"),
                acceptTextures = c.long("acceptTextures")?.let { it != 0L },
                hidden = c.long("hidden") == 1L,
                extra = c.entries.filterKeys { it !in KNOWN },
            )
        }
    }

    /** Writes [visible] in order, then the hidden entries the file already had. */
    fun write(visible: List<ServerEntry>) = write(visible, runCatching { read() }.getOrDefault(emptyList()).filter { it.hidden })

    /**
     * Applies [change] to the visible entries the file holds now, not to an older copy, so servers the game
     * added or reordered since the list was read are kept. A file that can't be read is kept as [UNREADABLE].
     */
    fun update(change: (List<ServerEntry>) -> List<ServerEntry>) {
        val current = try {
            read()
        } catch (e: IOException) {
            File(file.parentFile, UNREADABLE).let { aside -> aside.delete(); file.renameTo(aside) }
            emptyList()
        }
        write(change(current.filterNot { it.hidden }), current.filter { it.hidden })
    }

    private fun write(visible: List<ServerEntry>, hidden: List<ServerEntry>) {
        val items = (visible.filterNot { it.hidden } + hidden).map { e ->
            Tag.Compound().apply {
                e.extra.forEach { (k, v) -> this[k] = v }
                this["ip"] = Tag.Str(e.address)
                this["name"] = Tag.Str(e.name)
                e.iconBase64?.let { this["icon"] = Tag.Str(it) }
                e.acceptTextures?.let { this["acceptTextures"] = Tag.Byte(if (it) 1 else 0) }
                if (e.hidden) this["hidden"] = Tag.Byte(1)
            }
        }
        file.parentFile?.mkdirs()
        val root = Tag.Compound().apply { this["servers"] = Tag.List(10, items) }
        Nbt.writeFile(NamedTag("", root), file, gzip = false)
    }

    private companion object {
        const val UNREADABLE = "servers.dat.unreadable"
        val KNOWN = setOf("name", "ip", "icon", "acceptTextures", "hidden")
    }
}

/** A server by name and address, and which of its identical copies it is, so duplicates stay apart. */
data class ServerRef(val name: String, val address: String, val occurrence: Int)

/**
 * Edits to the server list that find their entry by [ServerRef], so the same edit applies to the list on
 * screen and to the file as it is when it is written.
 */
object ServerEdits {
    private fun ServerEntry.sameAs(ref: ServerRef) = name == ref.name && address == ref.address

    fun ref(list: List<ServerEntry>, index: Int): ServerRef {
        val e = list[index]
        return ServerRef(e.name, e.address, (0 until index).count { list[it].name == e.name && list[it].address == e.address })
    }

    private fun List<ServerEntry>.indexOf(ref: ServerRef): Int {
        var seen = 0
        forEachIndexed { i, e -> if (e.sameAs(ref) && seen++ == ref.occurrence) return i }
        return -1
    }

    fun add(entry: ServerEntry): (List<ServerEntry>) -> List<ServerEntry> = { it + entry }

    fun replace(ref: ServerRef, new: ServerEntry): (List<ServerEntry>) -> List<ServerEntry> = { list ->
        val i = list.indexOf(ref)
        if (i < 0) list + new else list.toMutableList().apply { this[i] = new.copy(extra = this[i].extra) }
    }

    fun remove(refs: List<ServerRef>): (List<ServerEntry>) -> List<ServerEntry> = { list ->
        val drop = refs.map { list.indexOf(it) }.toSet()
        list.filterIndexed { i, _ -> i !in drop }
    }

    /** Puts removed entries back at the positions they had, as far as the list still reaches. */
    fun restore(removed: List<Pair<Int, ServerEntry>>): (List<ServerEntry>) -> List<ServerEntry> = { list ->
        list.toMutableList().apply { removed.sortedBy { it.first }.forEach { (i, e) -> add(i.coerceAtMost(size), e) } }
    }

    fun move(ref: ServerRef, to: Int): (List<ServerEntry>) -> List<ServerEntry> = { list ->
        val from = list.indexOf(ref)
        if (from < 0) list else list.toMutableList().apply { add(to.coerceIn(0, size - 1), removeAt(from)) }
    }

    /** Sets each server's stored icon from [icons] by address; entries keep their identity when nothing changes. */
    fun icons(icons: Map<String, String>): (List<ServerEntry>) -> List<ServerEntry> = { list ->
        list.map { e -> icons[e.address]?.takeIf { it != e.iconBase64 }?.let { e.copy(iconBase64 = it) } ?: e }
    }
}

/** Server icons are 64×64 PNGs; anything larger is not drawn or stored. */
object ServerIcon {
    const val MAX_SIZE = 64
    private val PNG = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    /** Width and height from the PNG header, or null when [bytes] is not a PNG. */
    fun size(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 24 || !bytes.copyOfRange(0, 8).contentEquals(PNG)) return null
        if (String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        fun int(at: Int) = (bytes[at].toInt() and 0xff shl 24) or (bytes[at + 1].toInt() and 0xff shl 16) or
            (bytes[at + 2].toInt() and 0xff shl 8) or (bytes[at + 3].toInt() and 0xff)
        return int(16) to int(20)
    }

    fun fits(bytes: ByteArray): Boolean = size(bytes)?.let { (w, h) -> w in 1..MAX_SIZE && h in 1..MAX_SIZE } == true
}
