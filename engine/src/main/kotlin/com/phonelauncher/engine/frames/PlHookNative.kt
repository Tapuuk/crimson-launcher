package com.phonelauncher.engine.frames

/**
 * Tells the Vulkan acquire gate whether the game is on screen. Never throws, even when libplhook cannot load: the
 * native gate starts open, so a call that cannot reach it only misses a close, and the next call that can sends the
 * latest state.
 */
object VulkanGate {
    private val lock = Any()
    private var wantForeground = true

    fun setForeground(foreground: Boolean) = synchronized(lock) {
        wantForeground = foreground
        try {
            PlHookNative.nativeSetForeground(wantForeground)
        } catch (e: Throwable) {
            android.util.Log.w("VulkanGate", "Gate not reached, wanted foreground=$foreground: $e")
        }
    }

    /** The game's window is gone for good: an acquire waiting in the background is let go instead of blocking forever. */
    fun shutdown() = synchronized(lock) {
        wantForeground = true
        try {
            PlHookNative.nativeShutdownGate()
        } catch (e: Throwable) {
            android.util.Log.w("VulkanGate", "Gate not reached for shutdown: $e")
        }
    }
}

/** JNI entry points of libplhook (engine/src/main/jni/plhook.c). */
object PlHookNative {
    init {
        System.loadLibrary("plhook")
    }

    /** Game process: maps the ring as producer and installs the dlsym/exit/sigaction hooks. Returns [RingLayout] hook flags. */
    @JvmStatic external fun nativeInstall(ringPath: String, crashPath: String, exitPath: String): Int

    /** Keeps bytehook from patching callers whose path ends with [pathSuffix]. */
    @JvmStatic external fun nativeIgnoreCaller(pathSuffix: String)

    /** Must run before any bytehook hook in the process; returns shadowhook's init errno, 0 on success. */
    @JvmStatic external fun nativeInitShadowhook(): Int

    /** Writes the exit file unless something already did. */
    @JvmStatic external fun nativeWriteExit(exitCode: Int, signal: Int)

    @JvmStatic external fun nativeSurfaceFrame(nowNanos: Long)

    /** False while the game's Activity is stopped: the Vulkan acquire then waits instead of timing out against a consumer that stopped. */
    @JvmStatic external fun nativeSetForeground(foreground: Boolean)

    /** The window was replaced; the next Vulkan acquire reports the swapchain out of date once. */
    @JvmStatic external fun nativeMarkSwapchainStale()

    /** Releases a Vulkan acquire waiting in the background and opens the gate; see pl_vk_gate_shutdown. */
    @JvmStatic external fun nativeShutdownGate()

    /** After libSDL3 loads: makes extra SDL windows share the one Android window and drops SDL message boxes. Returns which hooks took. */
    @JvmStatic external fun nativeHookSdl(): Int

    @JvmStatic external fun nativeCreateRing(path: String, capacity: Int): Boolean
    @JvmStatic external fun nativeOpen(path: String): Long
    @JvmStatic external fun nativeDrain(handle: Long, out: LongArray): Int
    @JvmStatic external fun nativePeek(handle: Long, out: LongArray): Int
    @JvmStatic external fun nativeHeaderLong(handle: Long, offset: Int): Long
    @JvmStatic external fun nativeHeaderInt(handle: Long, offset: Int): Int
    @JvmStatic external fun nativePublishHeap(handle: Long, used: Long, max: Long)
    @JvmStatic external fun nativeClose(handle: Long)

    /** Runs `JLI_Launch` on the calling thread with a NULL-terminated argv; returns the launcher's exit code. */
    @JvmStatic external fun nativeLaunchJvm(args: Array<String>): Int
}

/** Header offsets of the shared ring file; mirrors `pl_ring_header` in frame_ring.h. */
object RingLayout {
    const val MAGIC = 0x524C5050
    const val VERSION = 1
    const val HEADER_BYTES = 256
    const val OFF_CAPACITY = 8
    const val OFF_WRITE_IDX = 64
    const val OFF_READ_IDX = 128
    const val OFF_DROPPED = 192
    const val OFF_FIRST_FRAME_NS = 200
    const val OFF_CONTEXT_NS = 208
    const val OFF_SOURCE = 216
    const val OFF_HOOK_FLAGS = 220
    const val OFF_SURFACE_FIRST_NS = 224
    const val OFF_SURFACE_FRAMES = 232
    const val OFF_HEAP_USED = 240
    const val OFF_HEAP_MAX = 248

    const val SOURCE_NONE = 0
    const val SOURCE_GL_SWAP = 1
    const val SOURCE_VK_PRESENT = 2
    const val SOURCE_SURFACE = 3

    const val HOOK_DLSYM = 1
    const val HOOK_EXIT = 2
    const val HOOK_SIGACTION = 4
    const val HOOK_BYTEHOOK_FAILED = 0x100
    const val HOOK_RING_FAILED = 0x200

    fun sourceName(source: Int) = when (source) {
        SOURCE_GL_SWAP -> "gl_swap"
        SOURCE_VK_PRESENT -> "vk_present"
        SOURCE_SURFACE -> "surface"
        else -> "none"
    }
}

/**
 * Consumer side of the frame ring. The game process is the producer; this end can live in either process,
 * because the ring is a shared file mapping. Only one consumer may drain a ring.
 * When the ring is full the producer overwrites the oldest timestamps; [droppedCount] counts those the consumer
 * never saw. Every read holds the lock that [close] takes, so none touches an unmapped header.
 */
class NativeFrameTimeSource private constructor(private val handle: Long) : com.phonelauncher.core.model.FrameTimeSource, AutoCloseable {
    @Volatile private var closed = false

    override val capacity: Int get() = headerInt(RingLayout.OFF_CAPACITY)

    override fun drain(out: LongArray): Int = synchronized(this) { if (closed) 0 else PlHookNative.nativeDrain(handle, out) }

    override fun droppedCount(): Long = header(RingLayout.OFF_DROPPED)

    /** Copies the newest timestamps into [out], oldest first, leaving them for [drain]. */
    fun peek(out: LongArray): Int = synchronized(this) { if (closed) 0 else PlHookNative.nativePeek(handle, out) }

    /** CLOCK_MONOTONIC ns of the first recorded frame, or null before it. */
    fun firstFrameNanos(): Long? = header(RingLayout.OFF_FIRST_FRAME_NS).takeIf { it != 0L }
    fun contextCreatedNanos(): Long? = header(RingLayout.OFF_CONTEXT_NS).takeIf { it != 0L }
    fun source(): Int = headerInt(RingLayout.OFF_SOURCE)
    fun hookFlags(): Int = headerInt(RingLayout.OFF_HOOK_FLAGS)
    fun surfaceFrames(): Long = header(RingLayout.OFF_SURFACE_FRAMES)

    /** The game's Java heap as the launcher last published it; 0 before the first sample. */
    fun heapUsedBytes(): Long = header(RingLayout.OFF_HEAP_USED)
    fun heapMaxBytes(): Long = header(RingLayout.OFF_HEAP_MAX)

    override fun publishHeap(usedBytes: Long, maxBytes: Long) = synchronized(this) {
        if (!closed) PlHookNative.nativePublishHeap(handle, usedBytes, maxBytes)
    }

    private fun header(offset: Int): Long = synchronized(this) { if (closed) 0 else PlHookNative.nativeHeaderLong(handle, offset) }
    private fun headerInt(offset: Int): Int = synchronized(this) { if (closed) 0 else PlHookNative.nativeHeaderInt(handle, offset) }

    override fun close() = synchronized(this) {
        if (!closed) {
            closed = true
            PlHookNative.nativeClose(handle)
        }
    }

    companion object {
        fun create(path: java.io.File, capacity: Int): NativeFrameTimeSource {
            path.parentFile?.mkdirs()
            check(PlHookNative.nativeCreateRing(path.absolutePath, capacity)) { "Could not create the frame ring at $path" }
            return open(path)
        }

        fun open(path: java.io.File): NativeFrameTimeSource {
            val h = PlHookNative.nativeOpen(path.absolutePath)
            check(h != 0L) { "Could not open the frame ring at $path" }
            return NativeFrameTimeSource(h)
        }
    }
}
