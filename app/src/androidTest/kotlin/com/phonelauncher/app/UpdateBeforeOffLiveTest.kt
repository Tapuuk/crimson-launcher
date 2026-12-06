package com.phonelauncher.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.phonelauncher.core.model.Culprit
import com.phonelauncher.core.model.Diagnosis
import com.phonelauncher.core.model.Fix
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Live: phone-safe's update-before-off against Modrinth on a modpack instance that ModpacksLiveTest installed
 * (`-e tag <name>`; `-e undo false` leaves the updated files in place for a play). The culprit is blamed by hand (`-e mod bclib`), as a crash log would, and the real update,
 * hash check and Undo run on the real jars. Results go to files/modpacks/<tag>-update.json and logcat.
 */
@RunWith(AndroidJUnit4::class)
class UpdateBeforeOffLiveTest {
    private val live = LivePlay()
    private val graph = live.graph
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun updateTheCulpritThenUndo() = runBlocking<Unit> {
        assumeTrue("needs -e liveNetwork true", args.getString("liveNetwork") == "true")
        val tag = requireNotNull(args.getString("tag")) { "needs -e tag <name>" }
        val prefix = args.getString("mod") ?: "bclib"
        withTimeout(30_000) { graph.startup().awaitMaintenance() }
        val saved = JSONObject(File(live.context.filesDir, "modpacks/$tag.json").readText())
        val instance = requireNotNull(graph.instances().get(saved.getString("instanceId"))) { "the instance is gone" }
        val mods = graph.modInstaller()
        val before = mods.installed(instance).filter { it.enabled }
        val culprit = before.first { it.fileName.startsWith(prefix) }
        val result = JSONObject().put("culprit", culprit.fileName).put("versionBefore", culprit.metadata?.version)
        val diagnosis = Diagnosis(
            signatureId = "mod_code_exception", titleCode = "crash_mod_exception", title = "A mod threw an exception",
            explanation = "x", suspect = null, fixes = listOf(Fix.ShareSession), allMatches = emptyList(), details = "",
            culprits = listOf(Culprit(culprit.fileName, culprit.metadata?.modId ?: prefix, culprit.metadata?.name ?: prefix, "NullPointerException in $prefix")),
            duringLoading = true,
        )
        val phoneSafe = graph.phoneSafe()
        val updated = withTimeout(5 * 60_000L) { phoneSafe.updateBeforeOff(instance, diagnosis) }
        val after = mods.installed(instance)
        result.put("updated", updated.map { "${it.key} ${it.reasonArgs["from"]} -> ${it.reasonArgs["to"]} (${it.fileName}, ${it.cause})" })
        result.put("enabledAfter", after.filter { it.enabled }.map { it.fileName }.filter { f -> updated.any { it.fileName == f } })
        result.put("disabledOld", after.filter { !it.enabled }.map { it.fileName })
        Log.i(TAG, result.toString())
        if (updated.isNotEmpty() && args.getString("undo") != "false") {
            phoneSafe.undo(instance, updated.first().key)
            val back = mods.installed(instance).filter { it.enabled }.map { it.fileName }.toSet()
            result.put("restored", before.all { it.fileName in back })
            result.put("keptAfterUndo", graph.phoneSafeStore().forInstance(instance.id).map { "${it.kind} ${it.key}" })
        }
        File(live.context.filesDir, "modpacks/$tag-update.json").writeText(result.toString(2))
        Log.i(TAG, result.toString())
        assertTrue("no newer build was taken: $result", updated.isNotEmpty())
    }

    companion object {
        const val TAG = "UpdateBeforeOff"
    }
}
