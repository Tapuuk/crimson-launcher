package com.phonelauncher.compat

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.compat.history.CompatDatabase
import com.phonelauncher.compat.history.RoomCompatHistory
import com.phonelauncher.core.model.GraphicsApi
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.ModOutcome
import com.phonelauncher.core.model.ModResult
import com.phonelauncher.core.model.RendererId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceHistoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun outcome(result: ModResult, at: Long) = ModOutcome(
        deviceKey = "dev", modKey = "sodium", modVersion = "0.6.0", minecraftVersion = "1.21.1", loader = Loader.FABRIC,
        renderer = RendererId.MOBILEGLUES, graphicsApi = GraphicsApi.OPENGL, result = result, atEpochMs = at,
    )

    @Test fun onDiskHistorySurvivesReopen() = runBlocking {
        val name = "compat-history-test.db"
        context.deleteDatabase(name)
        try {
            val first = Room.databaseBuilder(context, CompatDatabase::class.java, name).build()
            RoomCompatHistory(first.outcomes(), Dispatchers.IO).apply {
                record(outcome(ModResult.WORKED, 10))
                record(outcome(ModResult.CRASHED, 20))
            }
            first.close()

            val second = Room.databaseBuilder(context, CompatDatabase::class.java, name).build()
            val rows = RoomCompatHistory(second.outcomes(), Dispatchers.IO).outcomes("dev", "sodium")
            assertEquals(listOf(outcome(ModResult.CRASHED, 20), outcome(ModResult.WORKED, 10)), rows)
            assertEquals(emptyList<ModOutcome>(), RoomCompatHistory(second.outcomes(), Dispatchers.IO).outcomes("other", "sodium"))
            second.close()
        } finally {
            context.deleteDatabase(name)
        }
    }
}
