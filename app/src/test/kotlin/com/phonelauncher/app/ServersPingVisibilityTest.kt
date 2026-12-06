package com.phonelauncher.app

import com.phonelauncher.app.fake.FakeData
import com.phonelauncher.app.ui.instance.servers.Ping
import com.phonelauncher.app.ui.instance.servers.ServersViewModel
import com.phonelauncher.core.net.BlockedHostLog
import com.phonelauncher.core.net.NetworkGuard
import com.phonelauncher.core.net.NetworkGuardConfig
import com.phonelauncher.core.net.ServerListPing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ServersPingVisibilityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    // Port 0 is no server address, so a ping fails at once without touching the network.
    private val a = "a.example:0"
    private val b = "b.example:0"

    @Test
    fun pingsWaitForThePageAndSkipServersDeletedMeanwhile() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val pinger = ServerListPing(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), dispatcher)
        val vm = ServersViewModel(FakeData.FABRIC_ID, w.instances, w.paths, pinger, w.launcher, w.edits, dispatcher)
        runCurrent()
        vm.add("A", a, null)
        vm.add("B", b, null)
        runCurrent()

        vm.onShown(a)
        vm.onShown(b)
        runCurrent()
        assertEquals(emptyMap<String, Ping>(), vm.state.value.pings)

        vm.delete(setOf(vm.state.value.servers.indexOfFirst { it.address == b }))
        runCurrent()
        vm.setVisible(true)
        runCurrent()
        assertEquals(mapOf(a to Ping.Failed), vm.state.value.pings)

        vm.setVisible(false)
        vm.refresh()
        runCurrent()
        assertEquals(emptyMap<String, Ping>(), vm.state.value.pings)
        vm.setVisible(true)
        runCurrent()
        assertEquals(mapOf(a to Ping.Failed), vm.state.value.pings)
    }

    @Test
    fun theDeleteUndoStaysInTheViewModelUntilItIsUsedOrDismissed() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val pinger = ServerListPing(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), dispatcher)
        val vm = ServersViewModel(FakeData.FABRIC_ID, w.instances, w.paths, pinger, w.launcher, w.edits, dispatcher)
        runCurrent()
        vm.add("A", a, null)
        runCurrent()
        vm.delete(setOf(0))
        runCurrent()
        assertEquals(listOf("A"), vm.pendingUndo.value?.names)
        vm.undoDelete()
        runCurrent()
        assertEquals(null, vm.pendingUndo.value)
        assertEquals(listOf(a), vm.state.value.servers.map { it.address })
        vm.delete(setOf(0))
        runCurrent()
        vm.dismissUndo()
        assertEquals(null, vm.pendingUndo.value)
    }

    @Test
    fun editingAServerKeepsItsRowId() = runTest(dispatcher) {
        val w = FakeWorld(tmp.root, backgroundScope, dispatcher)
        val pinger = ServerListPing(NetworkGuard(NetworkGuardConfig(debug = true), BlockedHostLog()), dispatcher)
        val vm = ServersViewModel(FakeData.FABRIC_ID, w.instances, w.paths, pinger, w.launcher, w.edits, dispatcher)
        runCurrent()
        vm.add("A", a, null)
        vm.add("B", b, null)
        runCurrent()
        val index = vm.state.value.servers.indexOfFirst { it.address == a }
        val before = vm.state.value.serverIds

        vm.update(index, "Renamed", "c.example:0", null)
        runCurrent()
        assertEquals("Renamed", vm.state.value.servers[index].name)
        assertEquals(before, vm.state.value.serverIds)
    }
}
