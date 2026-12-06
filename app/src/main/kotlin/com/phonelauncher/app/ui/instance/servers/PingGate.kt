package com.phonelauncher.app.ui.instance.servers

import kotlinx.coroutines.Job

/**
 * Starts server pings only while the page is visible. An address asked for while it is hidden waits, and a ping
 * cut off by hiding the page starts again when it comes back. Main thread only: a ping reports its end with
 * [finished] from its own coroutine rather than from a completion handler, which may run on any thread.
 */
class PingGate(private val start: (String) -> Job) {
    private var visible = false
    private val waiting = LinkedHashSet<String>()
    private val running = mutableMapOf<String, Job>()

    fun isPending(address: String) = address in waiting || address in running

    fun request(address: String) {
        if (isPending(address)) return
        if (visible) launch(address) else waiting += address
    }

    fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        if (visible) {
            val queued = waiting.toList()
            waiting.clear()
            queued.forEach(::launch)
        } else {
            val cut = running.keys.toList()
            running.values.toList().forEach { it.cancel() }
            running.clear()
            waiting += cut
        }
    }

    /** Forgets every address not in [addresses], such as servers just deleted, and stops their pings. */
    fun retain(addresses: Set<String>) {
        waiting.retainAll(addresses)
        val gone = running.keys - addresses
        gone.forEach { running.remove(it)?.cancel() }
    }

    fun finished(address: String, job: Job) {
        if (running[address] === job) running.remove(address)
    }

    private fun launch(address: String) {
        val job = start(address)
        // A ping that ended before start returned has already called finished.
        if (job.isActive) running[address] = job
    }
}
