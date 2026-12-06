package com.phonelauncher.content.modpack

import com.phonelauncher.content.profile.LaunchProfileStore
import com.phonelauncher.core.model.IoDispatcher
import com.phonelauncher.content.files.AtomicFiles
import com.phonelauncher.content.files.SafePaths
import com.phonelauncher.content.http.ContentHttp
import com.phonelauncher.content.http.ContentJson
import com.phonelauncher.content.http.HttpStatusException
import com.phonelauncher.content.install.InstallException
import com.phonelauncher.core.model.FailureKind
import java.util.zip.ZipException
import com.phonelauncher.content.install.InstallStep
import com.phonelauncher.content.install.MissingHashException
import com.phonelauncher.content.install.ProgressSink
import com.phonelauncher.content.install.UnsafePathException
import com.phonelauncher.core.net.HttpStatusException as DownloadStatusException
import com.phonelauncher.content.install.toFailure
import com.phonelauncher.content.minecraft.VersionJson
import com.phonelauncher.content.mods.DefaultModInstaller
import com.phonelauncher.content.mods.ModInfo
import com.phonelauncher.content.mods.ModInfoStore
import com.phonelauncher.content.mods.ModrinthApi
import com.phonelauncher.content.mods.ModrinthRepository
import com.phonelauncher.content.profile.ProfileBuilder
import com.phonelauncher.core.model.AutoSetup
import com.phonelauncher.core.model.BlockedHostException
import com.phonelauncher.core.model.CompatChecker
import com.phonelauncher.core.model.CompatContext
import com.phonelauncher.core.model.CompatReason
import com.phonelauncher.core.model.CompatVerdict
import com.phonelauncher.core.model.DeviceProfile
import com.phonelauncher.core.model.DownloadRequest
import com.phonelauncher.core.model.Downloader
import com.phonelauncher.core.model.InstallProgress
import com.phonelauncher.core.model.InstalledMod
import com.phonelauncher.core.model.Instance
import com.phonelauncher.core.model.InstanceIconStore
import com.phonelauncher.core.model.InstanceInstaller
import com.phonelauncher.core.model.InstanceRepository
import com.phonelauncher.core.model.InstanceSettings
import com.phonelauncher.core.model.LaunchProfile
import com.phonelauncher.core.model.LauncherLog
import com.phonelauncher.core.model.LauncherPaths
import com.phonelauncher.core.model.Level
import com.phonelauncher.core.model.Loader
import com.phonelauncher.core.model.DependencyKind
import com.phonelauncher.core.model.ModDependency
import com.phonelauncher.core.model.ModMetadata
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ModpackEntry
import com.phonelauncher.core.model.ModpackImporter
import com.phonelauncher.core.model.ModpackInstallProgress
import com.phonelauncher.core.model.ModpackInspection
import com.phonelauncher.core.model.ModpackPlan
import com.phonelauncher.core.model.PackProject
import com.phonelauncher.core.model.NetworkPolicy
import com.phonelauncher.core.model.ProjectType
import com.phonelauncher.core.model.ReasonSource
import com.phonelauncher.core.model.isControllerMod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What an update did that the user should hear about: [turnedOff] names their own mod files it turned off, [deleted] the files of the old version it removed. */
data class UpdateReport(
    val turnedOff: List<String> = emptyList(),
    val deleted: List<String> = emptyList(),
)

/**
 * Imports Modrinth .mrpack files, Prism/MultiMC instance zips and Technic zips. A CurseForge modpack zip is refused with a message.
 * A failed or cancelled install deletes the instance it created, so no half-installed instance is left.
 */
@Singleton
class DefaultModpackImporter @Inject constructor(
    private val modrinth: ModrinthApi,
    private val compat: CompatChecker,
    private val autoSetup: AutoSetup,
    private val instances: InstanceRepository,
    private val installer: InstanceInstaller,
    private val modInfo: ModInfoStore,
    private val downloader: Downloader,
    private val paths: LauncherPaths,
    private val managedPacks: ManagedPacks,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val http: ContentHttp,
    private val icons: InstanceIconStore,
) : ModpackImporter {

    private val reader = PackReader()
    private val installing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun inspect(pack: File, device: DeviceProfile): Flow<ModpackInspection> = channelFlow {
        try {
            val contents = reader.read(pack)
            val plan = when (contents) {
                is PackContents.Modrinth -> modrinthPlan(contents)
                is PackContents.Prism -> prismPlan(contents)
                is PackContents.Technic -> technicPlan(contents)
                is PackContents.ATLauncher -> atlauncherPlan(contents)
            }.let { plan ->
                val project = packProject(pack, contents)
                plan.copy(project = project, iconUrl = project?.let { packIconUrl(it) } ?: plan.iconUrl)
            }
            val total = plan.entries.size
            send(ModpackInspection.Checking(0, total))
            val checked = checkAll(plan, device) { done -> send(ModpackInspection.Checking(done, total)) }
            send(ModpackInspection.Ready(checked))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(e.packFailure().let { ModpackInspection.Failed(it.step, it.stepCode) })
        }
    }.flowOn(io)

    override fun install(
        plan: ModpackPlan,
        pack: File,
        skip: Set<String>,
        config: InstanceSettings,
        cancelledByUser: () -> Boolean,
    ): Flow<ModpackInstallProgress> = channelFlow {
        var created: Instance? = null
        var gone = emptyList<String>()
        var sink: ProgressSink? = null
        var fetching = emptyList<Pair<String, DownloadRequest>>()
        suspend fun report(p: InstallProgress) = send(ModpackInstallProgress(p, created?.id, gone))
        try {
            val contents = reader.read(pack)
            val off = plan.turnedOff(skip)
            val leftUnticked = skip - off
            val files = downloads(plan, leftUnticked, contents.overrides.keys)
            paths.ensureCreated()
            // Created without cancellation so a cancel can't lose track of an instance that already exists.
            withContext(NonCancellable) {
                created = instances.create(plan.name, plan.minecraftVersion, plan.loader, plan.loaderVersion, sourceOf(contents, plan))
                    .also { installing += it.id }
            }
            currentCoroutineContext().ensureActive()
            val instance = created!!
            val prism = (contents as? PackContents.Prism)?.instance
            val icon = plan.iconUrl?.let { savePackIcon(instance.id, it) } ?: prism?.let { savePrismIcon(pack, it, instance.id) } ?: prism?.builtInIcon
            val prepared = instance.copy(settings = config, icon = icon ?: instance.icon, lastPlayedEpochMs = prism?.lastPlayedEpochMs ?: instance.lastPlayedEpochMs)
            instances.update(prepared)
            prism?.playTimeMs?.takeIf { it > 0 }?.let { instances.addPlayTime(instance.id, IMPORTED_PLAY_TIME, it) }
            val gameDir = paths.gameDir(instance.id)

            val progress = ProgressSink(downloader) { report(it) }
            sink = progress
            fetching = files.map { (path, request) -> path to request.copy(destPath = SafePaths.resolve(gameDir, path, "modpack file path").path) }
            val restored = PackFileCache.restore(packFileCache, fetching.map { it.second })
            if (restored > 0) LauncherLog.i("install", "Reusing $restored files downloaded by the last try")
            val gonePaths = downloadFiles(progress, fetching)
            gone = plan.entries.filter { it.path in gonePaths }.map { it.meta.name }
            val leftOut = leftUnticked + gonePaths
            val overrides = contents.overrides.filterKeys { it !in leftOut }
            report(progress(InstallStep.MODPACK_OVERRIDES, 0, overrides.size))
            reader.extract(pack, overrides, gameDir) { n -> report(progress(InstallStep.MODPACK_OVERRIDES, n, overrides.size)) }
            turnOff(gameDir, off - leftOut)
            saveModInfo(instance.id, plan, leftOut, gameDir, withPacks = true)
            saveManaged(instance.id, pack, contents, plan, packFiles(plan, leftOut, overrides.keys, gameDir), leftUnticked)

            // The game and loader go last: the instance installer marks the instance installed when it ends.
            var last: InstallProgress? = null
            installer.install(prepared).collect { p ->
                last = p
                if (p.error == null) report(p)
            }
            val end = last
            if (end?.error != null) throw GameInstallFailed(end)
            if (end?.finished != true) throw IllegalStateException("The game install stopped early")
            withContext(NonCancellable + io) { PackFileCache.clear(packFileCache) }
        } catch (e: CancellationException) {
            withContext(NonCancellable + io) {
                if (cancelledByUser()) PackFileCache.clear(packFileCache) else PackFileCache.keep(packFileCache, fetching.map { it.second })
                discard(created)
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable + io) {
                // What was downloaded stays for the next try, which then only fetches what is missing.
                PackFileCache.keep(packFileCache, fetching.map { it.second })
                discard(created)
            }
            send(ModpackInstallProgress(if (e is GameInstallFailed) e.progress else e.packFailure(sink)))
        } finally {
            created?.let { installing -= it.id }
        }
    }.flowOn(io)

    private fun turnOff(gameDir: File, paths: Set<String>) {
        for (path in paths) {
            val file = SafePaths.resolve(gameDir, path, "modpack file path").takeIf { it.isFile } ?: continue
            val target = File(file.path + DISABLED)
            if (!file.renameTo(target)) throw IOException("Could not turn off $path")
        }
    }

    /**
     * Downloads [files] and returns the paths left out because their site answered 404 or 410: the file was deleted
     * after the pack was made. Any other failure fails the install.
     */
    private suspend fun downloadFiles(sink: ProgressSink, files: List<Pair<String, DownloadRequest>>): Set<String> {
        val gone = mutableSetOf<String>()
        while (true) {
            val left = files.filter { it.first !in gone }
            try {
                sink.retrying(InstallStep.MODPACK_FILES) { sink.download(InstallStep.MODPACK_FILES, left.map { it.second }) }
                return gone
            } catch (e: DownloadStatusException) {
                if (e.code != 404 && e.code != 410) throw e
                gone += left.firstOrNull { it.second.url == e.url }?.first ?: throw e
            }
        }
    }

    /**
     * The pack's project, found by the pack file's hash. Like Prism, only .mrpack zips have one here, so a
     * Prism zip never offers to update an instance; its project still goes into modpack.json from instance.cfg.
     * Best effort: a failed lookup is null.
     */
    private suspend fun packProject(pack: File, contents: PackContents): PackProject? = try {
        withTimeoutOrNull(ICON_LOOKUP_MS) {
            when (contents) {
                is PackContents.Modrinth -> {
                    val sha1 = withContext(io) { DefaultModInstaller.sha1(pack) }
                    modrinth.versionsForHashes(listOf(sha1), "sha1")[sha1]?.projectId?.let { PackProject(ModSource.MODRINTH, it) }
                }
                is PackContents.Prism, is PackContents.Technic, is PackContents.ATLauncher -> null
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The project's icon. Best effort: any failure leaves the instance on its default icon. */
    private suspend fun packIconUrl(project: PackProject): String? = try {
        withTimeoutOrNull(ICON_LOOKUP_MS) {
            when (project.source) {
                ModSource.MODRINTH -> modrinth.project(project.id).iconUrl
                ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> null
            }
        }?.takeIf(::allowedUrl)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun savePackIcon(instanceId: String, url: String): String? = try {
        if (!allowedUrl(url)) null else icons.save(instanceId, http.bytes(url, MAX_ICON_BYTES).inputStream())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Keeps the review's metadata and verdicts for the installed mods, so the game's mod list shows them, and with
     * [withPacks] for resource and shader packs too, so Browse shows them as installed.
     */
    private suspend fun saveModInfo(instanceId: String, plan: ModpackPlan, skip: Set<String>, gameDir: File, withPacks: Boolean = false) {
        val folders = if (withPacks) listOf("mods/", "resourcepacks/", "shaderpacks/") else listOf("mods/")
        val mods = plan.entries.filter { e -> folders.any { e.path.startsWith(it) } && e.path !in skip }
        val info = withContext(io) {
            mods.mapNotNull { e ->
                val file = onDisk(gameDir, e.path) ?: return@mapNotNull null
                val sha1 = e.meta.sha1 ?: DefaultModInstaller.sha1(file)
                sha1.lowercase() to ModInfo(e.meta, e.verdict.takeUnless { it == CompatVerdict.UNKNOWN })
            }.toMap()
        }
        modInfo.put(instanceId, info)
    }

    /**
     * Updates a managed Modrinth pack to [versionId]. Files the old version put there and the new one drops are removed,
     * changed ones are replaced, and everything either touches is first zipped into `modpack-backups/`. Saves, an existing
     * options.txt and files the user added stay. The game and loader install last, as for a new pack.
     */
    fun update(
        instanceId: String,
        versionId: String,
        device: DeviceProfile? = null,
        onReport: (UpdateReport) -> Unit = {},
    ): Flow<InstallProgress> = channelFlow {
        val packFile = File(paths.cacheDir, "modpack-update/$instanceId.mrpack")
        updateLock(instanceId).withLock { try {
            readyForUpdate(instanceId)
            val old = managedPacks.load(instanceId)?.takeIf { it.source == ModSource.MODRINTH && it.projectId != null }
                ?: throw BadModpackException("This instance can't be updated from Modrinth.", "No Modrinth project for $instanceId")
            val version = modrinth.version(versionId)
            if (version.projectId != old.projectId) throw BadModpackException("This version is from another modpack.", "Project ${version.projectId}")
            val file = version.files.filter { it.filename.endsWith(".mrpack") }.let { f -> f.firstOrNull { it.primary } ?: f.firstOrNull() }
                ?: throw BadModpackException("This version has no modpack file.", "No .mrpack in $versionId")
            checkHost(file.url)
            val sha1 = file.hashes["sha1"]?.lowercase()?.also { checkHex(it, 40, file.filename) }
            val sha512 = file.hashes["sha512"]?.lowercase()?.also { checkHex(it, 128, file.filename) }
            if (sha1 == null && sha512 == null) throw MissingHashException(file.filename)
            val sink = ProgressSink(downloader) { send(it) }
            withContext(io) { packFile.delete() }
            sink.download(InstallStep.MODPACK_DOWNLOAD, listOf(DownloadRequest(file.url, packFile.path, sha1, sha512, file.size)))
            applyUpdate(instanceId, old, packFile, version.id, version.projectId, device, onReport, sink) { send(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(e.packFailure())
        } finally {
            withContext(NonCancellable + io) { packFile.delete() }
        } }
    }.flowOn(io)

    /**
     * Prism's "Update from file": the same update from a pack the user picked. It has to be the managed pack's own format,
     * and a .mrpack that Modrinth knows has to belong to the same project.
     */
    fun updateFromFile(
        instanceId: String,
        pack: File,
        device: DeviceProfile? = null,
        onReport: (UpdateReport) -> Unit = {},
    ): Flow<InstallProgress> = channelFlow {
        updateLock(instanceId).withLock { try {
            readyForUpdate(instanceId)
            val old = managedPacks.load(instanceId)
                ?: throw BadModpackException("This instance isn't a modpack.", "No modpack.json for $instanceId")
            var versionId: String? = null
            val projectId = when (old.source) {
                ModSource.MODRINTH -> lookUp {
                    val sha1 = withContext(io) { DefaultModInstaller.sha1(pack) }
                    modrinth.versionsForHashes(listOf(sha1), "sha1")[sha1]
                }?.let { version ->
                    versionId = version.id
                    version.projectId
                }
                ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> null
            }
            if (projectId != null && old.projectId != null && projectId != old.projectId) {
                throw BadModpackException("This version is from another modpack.", "Project $projectId")
            }
            applyUpdate(instanceId, old, pack, versionId, projectId, device, onReport, ProgressSink(downloader) { send(it) }) { send(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            send(e.packFailure())
        } }
    }.flowOn(io)

    private suspend fun <T> lookUp(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun updateLock(instanceId: String): Mutex = instanceLock(instanceId)

    /** Undoes an update a dead process left, and refuses to build on one that can't be undone. Call with the lock held. */
    private suspend fun readyForUpdate(instanceId: String) {
        recoverLocked(instanceId)
        if (pendingUpdate(paths, instanceId) == PendingUpdate.BROKEN) throw BadModpackException(BROKEN_TEXT, "Update marker of $instanceId can't be used")
    }

    /**
     * Downloads the new files into a staging folder, backs up what will change, leaves a marker naming the backup, and
     * installs the new game and loader before anything in the game folder changes; only then are the staged files swapped
     * in. A failure, cancel or crash after the marker is undone by [recoverUpdate]. Mods left out as broken are checked
     * again against [device]; without one they stay out.
     */
    private suspend fun applyUpdate(
        instanceId: String,
        record: ManagedPack,
        packFile: File,
        versionId: String?,
        /** The project the new pack file was matched to; recorded when the instance didn't know its own. */
        projectId: String?,
        device: DeviceProfile?,
        onReport: (UpdateReport) -> Unit,
        sink: ProgressSink,
        send: suspend (InstallProgress) -> Unit,
    ) {
        val before = instances.get(instanceId) ?: throw BadModpackException("This instance is gone.", "No instance $instanceId")
        val contents = reader.read(packFile)
        val rawPlan = when {
            record.source == ModSource.MODRINTH && contents is PackContents.Modrinth -> modrinthPlan(contents)
            else -> throw BadModpackException("Choose a Modrinth .mrpack file.", "Update for $instanceId is not an .mrpack")
        }
        val plan = if (device != null) checkAll(rawPlan, device) {} else rawPlan
        val (old, decided) = ownersOf(instanceId, record, sink)
        val instanceDir = File(paths.instancesDir, instanceId)
        val gameDir = paths.gameDir(instanceId)
        val stage = File(instanceDir, STAGE_DIR)
        fun ModpackEntry.matches(paths: Set<String>, projects: Set<String>) = path in paths || meta.projectId?.let(projects::contains) == true
        val userSkip = plan.entries.filter { it.matches(old.skipped, old.skippedProjects) }.map { it.path }.toSet() +
            contents.overrides.keys.filter { it in old.skipped }
        val previouslyBroken = stillBroken(plan, plan.entries.filter { it.path !in userSkip && it.matches(old.broken, old.brokenProjects) }, device)
        val newlyBroken = plan.entries
            .filter { it.path !in userSkip && it.verdict.level == Level.BROKEN && !it.verdict.isControllerMod && it.verdict.reasons.any { r -> r.source == ReasonSource.RULES_DB } }
            .map { it.path }
            .toSet()
        val broken = previouslyBroken + newlyBroken
        val oldFiles = old.files.filterKeys { !PackReader.isLauncherOwned(it) }
        val packOwned = oldFiles.filterKeys { it !in old.userFiles }
        // A pack mod left out never displaces the user's own copy of it.
        val own = usersOwnCopies(instanceId, gameDir, packOwned, plan).filterKeys { it !in userSkip && it !in broken }
        val packSha1s = packOwned.values.map { it.lowercase() }.toSet()
        // The user's copy wins until the pack ships a different copy than the one they replaced.
        val usersKept = plan.entries.filter { e ->
            val sha1 = e.meta.sha1?.lowercase()
            val replacedCopy = e.meta.projectId?.let(old.replaced::get)?.lowercase()
            e.path in own && sha1 != null && (if (replacedCopy != null) sha1 == replacedCopy else sha1 in packSha1s)
        }
        val replaced = usersKept.mapNotNull { e -> e.meta.projectId?.let { it to e.meta.sha1!!.lowercase() } }.toMap()
        val turnOff = (own - usersKept.map { it.path }.toSet()).values.flatten().distinct()
        val skip = userSkip + broken + usersKept.map { it.path }
        val newPaths = plan.entries.map { it.path }.toSet() + contents.overrides.keys - skip
        // .mrpack records from before userFiles; old Prism records were given owners again above.
        val legacy = old.format < 2
        val edited = withContext(io) {
            oldFiles.keys.filter { p -> (p in old.userFiles || legacy && !isPackFolder(p)) && onDisk(gameDir, p) != null && !unchangedOnDisk(gameDir, p, oldFiles) }.toSet()
        }
        val kept = withContext(io) { newPaths.filter { isProtected(it) && SafePaths.resolve(gameDir, it, "modpack file path").exists() }.toSet() } + (edited intersect newPaths)
        val unchanged = withContext(io) {
            plan.entries.filter { e -> e.path !in contents.overrides && oldFiles[e.path] != null && oldFiles[e.path] == e.meta.sha1 && onDisk(gameDir, e.path) != null }
                .map { it.path }.toSet()
        }
        val removed = withContext(io) {
            (oldFiles.keys - newPaths - oldFiles.keys.filter(::isProtected).toSet() - edited - old.userFiles).filter { p ->
                // An old record can list the whole game folder of a Prism instance; only pack content the user left alone goes.
                !legacy || isPackFolder(p) && (onDisk(gameDir, p) == null || unchangedOnDisk(gameDir, p, oldFiles))
            }.toSet()
        }
        var placed = newPaths - unchanged - kept
        val deleted = withContext(io) { removed.filter { onDisk(gameDir, it) != null } }
        // An optional file or controller mod new in this version goes in turned off, as a fresh import would put it.
        val newOptional = plan.turnedOff(plan.defaultSkip() + plan.controllerMods()).filter { it in placed && it !in oldFiles && it + DISABLED !in oldFiles }
        val disabled = disabledAfterUpdate(instanceId, gameDir, oldFiles, old.userOff, plan, placed) + newOptional
        val turnedOn = withContext(io) {
            placed.filter { it.endsWith(DISABLED) && it in oldFiles && SafePaths.resolve(gameDir, it.removeSuffix(DISABLED), "modpack file path").isFile }.toSet()
        }
        var marker = UpdateMarker("", (removed + placed + turnOff).sorted(), false, RecordFields.of(before))
        var samePackFiles = emptySet<String>()
        try {
            withContext(io) { stage.deleteRecursively(); stage.mkdirs() }
            val staged = downloads(plan, kept + unchanged + skip, contents.overrides.keys).map { (path, request) ->
                path to request.copy(destPath = SafePaths.resolve(stage, path, "modpack file path").path)
            }
            val gonePaths = downloadFiles(sink, staged)
            placed = placed - gonePaths
            val overrides = contents.overrides.filterKeys { it !in kept && it !in skip }
            send(progress(InstallStep.MODPACK_OVERRIDES, 0, overrides.size))
            reader.extract(packFile, overrides, stage) { n -> send(progress(InstallStep.MODPACK_OVERRIDES, n, overrides.size)) }
            // A file the pack ships unchanged stays as the user has it, edits included.
            samePackFiles = withContext(io) {
                overrides.keys.filter { p ->
                    val staged = SafePaths.resolve(stage, p, "modpack file path")
                    oldFiles[p] != null && onDisk(gameDir, p) != null && staged.isFile && DefaultModInstaller.sha1(staged).equals(oldFiles[p], ignoreCase = true)
                }.toSet()
            }
            placed = placed - samePackFiles
            marker = marker.copy(touched = (removed + placed + turnOff).sorted())

            send(progress(InstallStep.MODPACK_BACKUP, 0, 1))
            withContext(NonCancellable + io) {
                marker = marker.copy(backup = backup(instanceId, gameDir, removed + placed + turnOff, old).name)
                writeMarker(instanceId, marker)
            }
            send(progress(InstallStep.MODPACK_BACKUP, 1, 1))

            val target = before.copy(minecraftVersion = plan.minecraftVersion, loader = plan.loader, loaderVersion = plan.loaderVersion)
            var last: InstallProgress? = null
            installer.install(target).collect { p ->
                last = p
                if (!p.finished) send(p)
            }
            val end = last
            if (end?.error != null) throw UpdateInstallFailed(end)
            if (end?.finished != true) throw IllegalStateException("The game install stopped early")

            withContext(NonCancellable + io) {
                writeMarker(instanceId, marker.copy(swapping = true))
                removed.forEach { path -> variants(path).forEach { SafePaths.resolve(gameDir, it, "modpack file path").delete() } }
                for (path in turnOff) {
                    val file = SafePaths.resolve(gameDir, path, "modpack file path")
                    if (file.isFile) AtomicFiles.move(file, SafePaths.resolve(gameDir, path + DISABLED, "modpack file path"))
                }
                for (path in placed) {
                    val staged = SafePaths.resolve(stage, path, "modpack file path").takeIf { it.isFile } ?: continue
                    variants(path).forEach { SafePaths.resolve(gameDir, it, "modpack file path").delete() }
                    val dest = SafePaths.resolve(
                        gameDir,
                        when (path) {
                            in disabled -> path + DISABLED
                            in turnedOn -> path.removeSuffix(DISABLED)
                            else -> path
                        },
                        "modpack file path",
                    )
                    dest.parentFile?.mkdirs()
                    if (!staged.renameTo(dest)) {
                        staged.copyTo(dest, overwrite = true)
                        staged.delete()
                    }
                }
                saveModInfo(instanceId, plan, kept + unchanged + skip + gonePaths, gameDir, withPacks = true)
                val installed = instances.get(instanceId) ?: before
                instances.update(
                    installed.copy(
                        minecraftVersion = plan.minecraftVersion,
                        loader = plan.loader,
                        modpackSource = "modrinth:" + plan.name + (plan.version?.let { "@$it" } ?: ""),
                    ),
                )
                val usersStill = old.userFiles.filter { it in oldFiles && it !in newPaths }.toSet()
                val asBefore = samePackFiles + (edited intersect newPaths) + usersStill
                val files = packFiles(plan, kept + skip + gonePaths, overrides.keys - asBefore, gameDir) + asBefore.associateWith { oldFiles.getValue(it) }
                managedPacks.save(
                    instanceId,
                    old.copy(
                        name = plan.name, version = plan.version, projectId = old.projectId ?: projectId, versionId = versionId, files = files,
                        skipped = userSkip, skippedProjects = skippedProjects(plan, userSkip),
                        broken = broken, brokenProjects = skippedProjects(plan, broken),
                        userOff = old.userOff intersect files.keys, userFiles = usersStill + (edited intersect newPaths),
                        // Owners that couldn't be told are worked out again on the next update.
                        replaced = replaced, format = if (decided) ManagedPacks.FORMAT else record.format,
                    ),
                )
                markerFile(paths, instanceId).delete()
            }
            onReport(UpdateReport(turnOff.map { it.substringAfterLast('/') }, deleted.sorted()))
            send(progress(InstallStep.DONE, 1, 1).copy(finished = true))
        } catch (e: Throwable) {
            withContext(NonCancellable) { recoverLocked(instanceId) }
            if (e is UpdateInstallFailed) send(e.progress) else throw e
        } finally {
            withContext(NonCancellable + io) { stage.deleteRecursively() }
        }
    }

    private class UpdateInstallFailed(val progress: InstallProgress) : Exception(progress.error)

    private sealed interface MarkerRead {
        data object None : MarkerRead
        data object Unusable : MarkerRead
        data class Usable(val marker: UpdateMarker, val zip: File) : MarkerRead
    }

    /** Left in the instance folder while an update can still need undoing; names the backup that undoes it. */
    @kotlinx.serialization.Serializable
    internal data class UpdateMarker(val backup: String, val touched: List<String>, val swapping: Boolean, val record: RecordFields)

    /** The parts of the instance record an update changes; a failed update puts back only these, keeping the user's edits. */
    @kotlinx.serialization.Serializable
    internal data class RecordFields(
        val minecraftVersion: String,
        val loader: Loader,
        val loaderVersion: String?,
        val javaMajorVersion: Int?,
        val installed: Boolean,
        val modpackSource: String?,
    ) {
        fun applyTo(i: Instance) = i.copy(
            minecraftVersion = minecraftVersion, loader = loader, loaderVersion = loaderVersion,
            javaMajorVersion = javaMajorVersion, installed = installed, modpackSource = modpackSource,
        )

        companion object {
            fun of(i: Instance) = RecordFields(i.minecraftVersion, i.loader, i.loaderVersion, i.javaMajorVersion, i.installed, i.modpackSource)
        }
    }

    /**
     * Pack files the user turned off stay off when the update replaces them: the same path, or a new file from the same
     * project when the old file's project is known. A file the pack itself shipped off isn't the user's choice, unless
     * [userOff] says it is.
     */
    private suspend fun disabledAfterUpdate(
        instanceId: String,
        gameDir: File,
        oldFiles: Map<String, String>,
        userOff: Set<String>,
        plan: ModpackPlan,
        placed: Set<String>,
    ): Set<String> {
        val info = modInfo.load(instanceId)
        val off = withContext(io) {
            oldFiles.filter { (path, _) -> (!path.endsWith(DISABLED) || path in userOff) && onDisk(gameDir, path)?.name?.endsWith(DISABLED) == true }
                .mapKeys { it.key.removeSuffix(DISABLED) }
        }
        if (off.isEmpty()) return emptySet()
        val offProjects = off.values.mapNotNull { sha1 -> info[sha1.lowercase()]?.metadata?.projectId }.toSet()
        return plan.entries.filter { e -> e.path in placed && !e.path.endsWith(DISABLED) && (e.path in off || e.meta.projectId?.let { it in offProjects } == true) }
            .map { it.path }.toSet()
    }

    /** The user's worlds and options aren't the pack's to replace. */
    private fun isProtected(path: String) = path.startsWith("saves/") || path == "options.txt"

    private fun isPackFolder(path: String) = path.substringBefore('/') in PRISM_PACK_FOLDERS

    private fun unchangedOnDisk(gameDir: File, path: String, recorded: Map<String, String>): Boolean {
        val file = onDisk(gameDir, path) ?: return false
        return DefaultModInstaller.sha1(file).equals(recorded[path], ignoreCase = true)
    }

    /** The [candidates], left out as broken before, that the compat check still calls broken. All of them without a [device]. */
    private suspend fun stillBroken(plan: ModpackPlan, candidates: List<ModpackEntry>, device: DeviceProfile?): Set<String> {
        if (candidates.isEmpty()) return emptySet()
        if (device == null) return candidates.map { it.path }.toSet()
        val ctx = compatContext(plan, device)
        return candidates.filter { verdictFor(it, ctx).level == Level.BROKEN }.map { it.path }.toSet()
    }

    /** The file at [path], or its copy the user toggled: turned off, or turned on when the pack shipped it off. */
    private fun onDisk(gameDir: File, path: String): File? =
        variants(path).firstNotNullOfOrNull { SafePaths.resolve(gameDir, it, "modpack file path").takeIf { f -> f.isFile } }

    private fun variants(path: String) = listOfNotNull(path, path + DISABLED, path.removeSuffix(DISABLED).takeIf { it != path })

    private fun skippedProjects(plan: ModpackPlan, skip: Set<String>) =
        plan.entries.filter { it.path in skip }.mapNotNull { it.meta.projectId }.toSet()

    /**
     * Plan files whose project the user already has on in a mod file the pack didn't put there, such as a pack mod they
     * updated themselves, each with the user's files for it; both copies at once would load the mod twice.
     */
    private suspend fun usersOwnCopies(instanceId: String, gameDir: File, oldFiles: Map<String, String>, plan: ModpackPlan): Map<String, List<String>> {
        val wanted = plan.entries.mapNotNull { it.meta.projectId }.toSet()
        if (wanted.isEmpty()) return emptyMap()
        val info = modInfo.load(instanceId)
        val packNames = oldFiles.keys.map { it.removeSuffix(DISABLED) }.toSet()
        val mods = File(gameDir, "mods")
        val owned = withContext(io) {
            mods.listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".jar") && "mods/${it.name}" !in packNames }
                .mapNotNull { f -> info[DefaultModInstaller.sha1(f)]?.metadata?.projectId?.takeIf { it in wanted }?.let { it to "mods/${f.name}" } }
                .groupBy({ it.first }, { it.second })
        }
        return plan.entries.mapNotNull { e ->
            val files = e.meta.projectId?.let(owned::get) ?: return@mapNotNull null
            if (onDisk(gameDir, e.path) != null) null else e.path to files
        }.toMap()
    }

    private fun launcherFiles(instanceId: String) = listOf(managedPacks.file(instanceId), modInfo.file(instanceId)) +
        listOf(LaunchProfile.FILE_NAME, LaunchProfileStore.BASE_FILE_NAME).map { File(File(paths.instancesDir, instanceId), it) }

    /** Zips what an update may change: game files under `game/`, the launcher's own files under `launcher/`. Keeps the newest few. */
    private fun backup(instanceId: String, gameDir: File, paths: Set<String>, old: ManagedPack): File {
        val dir = File(File(this.paths.instancesDir, instanceId), BACKUP_DIR).apply { mkdirs() }
        val label = (old.version ?: "old").replace(Regex("[^A-Za-z0-9._+-]"), "_")
        val zip = File(dir, "${System.currentTimeMillis()}-$label.zip")
        val part = File(dir, zip.name + ".part")
        val file = java.io.FileOutputStream(part)
        java.util.zip.ZipOutputStream(file.buffered()).use { out ->
            val files = paths.sorted().flatMap(::variants).distinct()
                .mapNotNull { p -> SafePaths.resolve(gameDir, p, "modpack file path").takeIf { it.isFile }?.let { BACKUP_GAME + p to it } } +
                launcherFiles(instanceId).filter { it.isFile }.map { BACKUP_LAUNCHER + it.name to it }
            for ((name, file) in files) {
                out.putNextEntry(java.util.zip.ZipEntry(name))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
            out.finish()
            out.flush()
            file.fd.sync()
        }
        if (!part.renameTo(zip)) throw java.io.IOException("Couldn't save the backup ${zip.name}")
        dir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }.orEmpty().sortedByDescending { it.name }.drop(KEEP_BACKUPS).forEach { it.delete() }
        return zip
    }

    /**
     * Undoes an update that didn't finish, from the marker it left: puts the launcher's files back and, once the swap had
     * started, the game files it touched. Also called at startup and before an update worker runs, for a process that died
     * mid-update. Returns false when there was nothing to undo.
     */
    suspend fun recoverUpdate(instanceId: String): Boolean = updateLock(instanceId).withLock { recoverLocked(instanceId) }

    /** A marker that can't be read, or whose backup is gone, is left in place: the instance stays blocked rather than half updated. */
    private suspend fun recoverLocked(instanceId: String): Boolean = withContext(io) {
        val read = readMarker(paths, instanceId) as? MarkerRead.Usable ?: return@withContext false
        val marker = read.marker
        restore(read.zip, instanceId, paths.gameDir(instanceId), marker.touched.toSet(), marker.swapping)
        instances.get(instanceId)?.let { instances.update(marker.record.applyTo(it)) }
        File(File(paths.instancesDir, instanceId), STAGE_DIR).deleteRecursively()
        markerFile(paths, instanceId).delete()
        true
    }

    /** [recoverUpdate] for every instance with a marker; one that fails doesn't stop the others. */
    suspend fun recoverUpdates(): Int = withContext(io) {
        paths.instancesDir.listFiles { f -> File(f, UPDATE_MARKER).isFile }.orEmpty().count { dir ->
            try {
                recoverUpdate(dir.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun writeMarker(instanceId: String, marker: UpdateMarker) =
        AtomicFiles.write(markerFile(paths, instanceId), ContentJson.encodeToString(UpdateMarker.serializer(), marker).toByteArray(), sync = true)

    /** Puts back what [backup] holds: launcher files always, game files only with [gameFiles], after clearing [touched]. */
    private fun restore(backup: File, instanceId: String, gameDir: File, touched: Set<String>, gameFiles: Boolean) {
        val launcher = launcherFiles(instanceId).associateBy { it.name }
        // Opened first, so a backup that can't be read leaves the touched files where they are.
        java.util.zip.ZipFile(backup).use { zip ->
            if (gameFiles) {
                touched.forEach { path -> variants(path).forEach { SafePaths.resolve(gameDir, it, "modpack file path").delete() } }
            }
            for (entry in zip.entries()) {
                val name = entry.name
                val dest = when {
                    name.startsWith(BACKUP_LAUNCHER) -> launcher[name.removePrefix(BACKUP_LAUNCHER)] ?: continue
                    gameFiles && name.startsWith(BACKUP_GAME) -> SafePaths.resolve(gameDir, name.removePrefix(BACKUP_GAME), "backup file path")
                    else -> continue
                }
                dest.parentFile?.mkdirs()
                val tmp = File.createTempFile(".restore-", ".tmp", dest.parentFile)
                try {
                    zip.getInputStream(entry).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    AtomicFiles.move(tmp, dest)
                } finally {
                    tmp.delete()
                }
            }
        }
    }

    /** Path to SHA-1 of every file this install put in [gameDir]; a mod the user disabled still counts. */
    private suspend fun packFiles(plan: ModpackPlan, skip: Set<String>, overrides: Set<String>, gameDir: File): Map<String, String> = withContext(io) {
        val known = plan.entries.filter { it.path !in skip }.associateBy { it.path }
        (known.keys + overrides).mapNotNull { path ->
            val file = onDisk(gameDir, path) ?: return@mapNotNull null
            val entry = known[path]?.takeIf { path !in overrides }
            when {
                entry == null -> path to DefaultModInstaller.sha1(file)
                else -> path to (entry.meta.sha1 ?: DefaultModInstaller.sha1(file))
            }
        }.toMap()
    }

    /**
     * Who owns the files of a record from before records kept owners, and whether that could be told. Owners come from
     * the recorded version's own file list. Without one (no ids, or the author deleted the version) an .mrpack
     * record keeps the old rules, which list only the pack's files; a Prism record listed the whole zip,
     * so every file is the user's for this update and nothing about owners is saved. Fails when the site can't be reached.
     */
    private suspend fun ownersOf(instanceId: String, record: ManagedPack, sink: ProgressSink): Pair<ManagedPack, Boolean> {
        if (record.format >= ManagedPacks.FORMAT) return record to true
        val recorded = record.files.filterKeys { !isProtected(it) }
        val off = recorded.keys.filter { it.endsWith(DISABLED) }.toSet()
        fun withoutList() =
            if (fromPrism(record)) record.copy(files = recorded, userOff = off, userFiles = recorded.keys) to false else record to true
        when (record.source) {
            ModSource.MODRINTH -> if (record.versionId == null) return withoutList()
            ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> return record to true
        }
        val list = recordedVersionList(instanceId, record, sink) ?: return withoutList()
        val ours = recorded.filter { (path, sha1) -> path in list.paths || path.removeSuffix(DISABLED) in list.paths || sha1.lowercase() in list.sha1s }.keys
        if (record.source == ModSource.MODRINTH && ours == recorded.keys) return record to true
        val fixed = record.copy(files = recorded, userOff = off, userFiles = recorded.keys - ours, format = ManagedPacks.FORMAT)
        managedPacks.save(instanceId, fixed)
        return fixed to true
    }

    /**
     * Records from before Prism imports kept owners: a Prism zip held the whole game folder, so files no pack ships show
     * it. Options and turned-off jars don't.
     */
    private fun fromPrism(record: ManagedPack) = record.files.keys.any { p ->
        p in PRISM_ONLY_FILES || PRISM_ONLY_FOLDERS.any { p.startsWith("$it/") }
    }

    /**
     * Every file the pack version [record] names, read from that version's own pack file: its listed files and its
     * overrides. Null when the site no longer has it; a failure to reach the site fails the update.
     */
    private suspend fun recordedVersionList(instanceId: String, record: ManagedPack, sink: ProgressSink): PrismPackList? {
        val versionId = record.versionId ?: return null
        val file = File(File(paths.instancesDir, instanceId), OLD_VERSION_FILE)
        return try {
            val request = when (record.source) {
                ModSource.MODRINTH -> {
                    val version = modrinth.version(versionId)
                    if (record.projectId != null && version.projectId != record.projectId) return null
                    val pack = version.files.filter { it.filename.endsWith(".mrpack") }.let { f -> f.firstOrNull { it.primary } ?: f.firstOrNull() } ?: return null
                    DownloadRequest(pack.url, file.path, pack.hashes["sha1"]?.lowercase(), pack.hashes["sha512"]?.lowercase(), pack.size)
                }
                ModSource.LOCAL, ModSource.ATLAUNCHER, ModSource.TECHNIC, ModSource.BROWSER -> return null
            }
            checkHost(request.url)
            withContext(io) { file.delete() }
            sink.download(InstallStep.MODPACK_DOWNLOAD, listOf(request))
            when (val contents = reader.read(file)) {
                is PackContents.Modrinth -> PrismPackList(
                    paths = contents.index.files.map { it.path }.toSet() + contents.overrides.keys,
                    sha1s = contents.index.files.mapNotNull { it.hashes["sha1"]?.lowercase() }.toSet(),
                )
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = (e as? HttpStatusException)?.code ?: (e as? DownloadStatusException)?.code
            if (e is IOException && code != 404 && code != 410) {
                throw InstallException("ERROR_NETWORK", "Couldn't reach Modrinth, try again.", "Recorded version ${record.versionId} of $instanceId", e)
            }
            null
        } finally {
            withContext(NonCancellable + io) { file.delete() }
        }
    }

    /**
     * Records where the pack came from. A .mrpack is looked up on Modrinth by its own hash, so the Modpack page can offer
     * its other versions; a Prism zip carries the ids in instance.cfg. A failed lookup only means no updates are offered.
     */
    private suspend fun saveManaged(instanceId: String, pack: File, contents: PackContents, plan: ModpackPlan, files: Map<String, String>, skip: Set<String>) {
        val made = when (contents) {
            is PackContents.Modrinth -> {
                val version = try {
                    val sha1 = withContext(io) { DefaultModInstaller.sha1(pack) }
                    modrinth.versionsForHashes(listOf(sha1), "sha1")[sha1]
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                ManagedPack(ModSource.MODRINTH, plan.name, plan.version, version?.projectId, version?.id, files)
            }
            is PackContents.Prism -> {
                val m = contents.instance.managed ?: return
                if (m.type != "modrinth") return
                // A Prism zip holds the whole game folder. Only what the pack version's own file list names is the pack's,
                // and the rest is the user's, which an update never deletes. A mod that's off was turned off by the user.
                val list = contents.instance.packList
                val recorded = files.filterKeys { !isProtected(it) }
                val ours = recorded.filter { (path, sha1) -> list != null && (path.removeSuffix(DISABLED) in list.paths || sha1.lowercase() in list.sha1s) }
                ManagedPack(
                    ModSource.MODRINTH, m.name ?: plan.name, m.versionName, m.id, m.versionId, recorded,
                    userOff = recorded.keys.filter { it.endsWith(DISABLED) }.toSet(), userFiles = recorded.keys - ours.keys,
                )
            }
            is PackContents.Technic, is PackContents.ATLauncher -> return
        }
        val broken = plan.entries.filter { it.path in skip && it.verdict.level == Level.BROKEN }.map { it.path }.toSet()
        val userSkip = skip - broken
        managedPacks.save(
            instanceId,
            made.copy(
                skipped = userSkip, skippedProjects = skippedProjects(plan, userSkip),
                broken = broken, brokenProjects = skippedProjects(plan, broken), format = if (ownersFromZipAlone(contents)) 2 else ManagedPacks.FORMAT,
            ),
        )
    }

    /** A Prism zip without the pack's file list can't tell the pack's files from the user's; the first update asks the recorded version. */
    private fun ownersFromZipAlone(contents: PackContents) = contents is PackContents.Prism && contents.instance.packList == null

    /** A Prism zip's custom icon, through the icon store like any picked image. Null when it has none or can't be read. */
    private suspend fun savePrismIcon(pack: File, prism: PrismInstance, instanceId: String): String? {
        val entry = prism.iconEntry ?: return null
        val bytes = withContext(io) { runCatching { reader.readSmall(pack, entry) }.getOrNull() } ?: return null
        return try {
            icons.save(instanceId, bytes.inputStream())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Deletes modpack instances whose install never finished, for example because the app was killed mid-install.
     * :app calls it once at startup; installs running in this process are left alone. Returns how many were deleted.
     */
    suspend fun sweepUnfinished(): Int = withContext(io) {
        val stale = instances.instances().first().filter { !it.installed && it.modpackSource != null && it.id !in installing && pendingUpdate(paths, it.id) == null }
        stale.forEach { discard(it) }
        stale.size
    }

    private val packFileCache get() = File(paths.cacheDir, "pack-files")

    private class GameInstallFailed(val progress: InstallProgress) : Exception(progress.error)

    private suspend fun discard(instance: Instance?) {
        instance ?: return
        runCatching { instances.delete(instance.id) }
        runCatching { paths.gameDir(instance.id).deleteRecursively() }
    }

    private fun progress(step: InstallStep, done: Int, total: Int) =
        InstallProgress(step.code, step.text, 0, null, done, total)

    /**
     * Re-checks what the plan says before anything is written, since a plan can be stored and read back.
     * Entries in [packPaths] come from the pack's own overrides and are copied, not downloaded.
     */
    private fun downloads(plan: ModpackPlan, skip: Set<String>, packPaths: Set<String>): List<Pair<String, DownloadRequest>> {
        val seen = HashSet<String>()
        return plan.entries.filter { it.path !in skip && !it.blocked }.mapNotNull { e ->
            val path = SafePaths.relative(e.path, "modpack file path")
            if (PackReader.isLauncherOwned(path)) throw BadModpackException("This modpack file is damaged.", "Launcher file path $path")
            if (!seen.add(path)) throw BadModpackException("This modpack lists the same file twice.", "Duplicate path $path")
            if (path in packPaths) return@mapNotNull null
            val meta = e.meta
            meta.sha1?.let { checkHex(it, 40, path) }
            meta.sha512?.let { checkHex(it, 128, path) }
            meta.md5?.let { checkHex(it, 32, path) }
            if (meta.sha1 == null && meta.sha512 == null && meta.md5 == null) throw MissingHashException(path)
            checkSize(meta.sizeBytes, path)
            val url = meta.downloadUrl ?: throw BadModpackException("This modpack file is damaged.", "No download for $path")
            checkHost(url)
            path to DownloadRequest(url, "", sha1 = meta.sha1, sha512 = meta.sha512, sizeBytes = meta.sizeBytes, md5 = meta.md5)
        }
    }

    private fun sourceOf(contents: PackContents, plan: ModpackPlan): String {
        val source = when (contents) {
            is PackContents.Modrinth -> "modrinth"
            is PackContents.Prism -> if (contents.instance.managed?.type == "modrinth") "modrinth" else "prism"
            is PackContents.Technic -> "technic"
            is PackContents.ATLauncher -> "atlauncher"
        }
        return "$source:${plan.name}" + (plan.version?.let { "@$it" } ?: "")
    }

    private suspend fun checkEntries(plan: ModpackPlan, device: DeviceProfile, onDone: suspend (Int) -> Unit = {}): ModpackPlan {
        val ctx = compatContext(plan, device)
        val gate = Semaphore(PARALLEL_CHECKS)
        val progress = Mutex()
        var done = 0
        val verdicts = coroutineScope {
            plan.entries.map { e ->
                async {
                    val verdict = if (e.hasNote()) e.verdict else gate.withPermit { verdictFor(e, ctx) }
                    progress.withLock { onDone(++done) }
                    verdict
                }
            }.awaitAll()
        }
        return plan.copy(entries = plan.entries.zip(verdicts) { e, v -> e.copy(verdict = v) })
    }

    private suspend fun checkAll(plan: ModpackPlan, device: DeviceProfile, onDone: suspend (Int) -> Unit): ModpackPlan =
        addMissing(checkEntries(plan, device, onDone), device)

    /**
     * A mod the pack's files need and none provides is looked up on Modrinth and added to the list, so the pack can start.
     * The files that needed it, and Fabric jars that run through Sinytra Connector, are checked again with it in the list.
     */
    private suspend fun addMissing(plan: ModpackPlan, device: DeviceProfile): ModpackPlan {
        val finder = MissingFromPack(modrinth, ::allowedUrl)
        val tried = HashSet<String>()
        var current = plan
        repeat(MAX_ADD_ROUNDS) {
            val needs = finder.needs(current.entries, tried).take(MAX_ADDED_MODS)
            tried += needs.map { it.projectId }
            val taken = current.entries.map { it.path }.toSet()
            val added = needs.mapNotNull { finder.resolve(it, current.minecraftVersion, current.loader, taken) }
            if (added.isEmpty()) return current
            val all = current.entries + added
            val ctx = compatContext(current.copy(entries = all), device)
            current = current.copy(
                entries = all.map { e ->
                    val stale = e in added || e.verdict.reasons.any { it.code in RECHECK_CODES }
                    if (stale) e.copy(verdict = verdictFor(e, ctx)) else e
                },
            )
        }
        return current
    }

    private suspend fun compatContext(plan: ModpackPlan, device: DeviceProfile): CompatContext {
        val preview = Instance(
            id = PREVIEW_ID,
            name = plan.name,
            minecraftVersion = plan.minecraftVersion,
            loader = plan.loader,
            loaderVersion = plan.loaderVersion,
            createdAtEpochMs = 0,
        )
        // The other pack files count as installed, so a dependency the pack itself brings is found.
        val packMods = plan.entries.filter { !it.hasNote() }.map { e ->
            InstalledMod(
                fileName = e.path.substringAfterLast('/'),
                enabled = true,
                sha1 = e.meta.sha1 ?: e.meta.sha512.orEmpty(),
                sizeBytes = e.meta.sizeBytes ?: 0,
                metadata = e.meta,
            )
        }
        return CompatContext(
            instance = preview,
            device = device,
            config = autoSetup.recommend(device, preview),
            javaMajorVersion = cachedJavaVersion(plan.minecraftVersion),
            installedMods = packMods,
            modpack = true,
        )
    }

    /** An entry that already says why the launcher can't use it skips the compat check. */
    private fun ModpackEntry.hasNote() = verdict.reasons.isNotEmpty()

    /** Resource packs, shaders and config files aren't tied to a loader or one game version, so only mods are judged on those. */
    private suspend fun verdictFor(entry: ModpackEntry, ctx: CompatContext): CompatVerdict {
        val meta = if (entry.path.startsWith("mods/")) {
            entry.meta
        } else {
            entry.meta.copy(loaders = emptySet(), gameVersions = emptyList(), dependencies = emptyList())
        }
        return try {
            compat.quick(meta, ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CompatVerdict.UNKNOWN
        }
    }

    /** Only the deep scan reads the Java version, so the cached version JSON is enough; inspect stays off Mojang's servers. */
    private fun cachedJavaVersion(mc: String): Int {
        val file = File(paths.versionsDir, "$mc/$mc.json")
        return runCatching { ContentJson.decodeFromString(VersionJson.serializer(), file.readText()).javaVersion?.majorVersion }
            .getOrNull() ?: ProfileBuilder.DEFAULT_JAVA
    }

    /** With [localOnly] every file comes from the pack, so Modrinth only adds names and a failed lookup leaves the files local. */
    private suspend fun modrinthPlan(contents: PackContents.Modrinth, localOnly: Boolean = false): ModpackPlan {
        suspend fun <T> lookup(empty: T, block: suspend () -> T): T = if (!localOnly) block() else try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            empty
        }

        val index = contents.index
        if (index.formatVersion != 1) {
            throw BadModpackException("This modpack needs a newer version of the launcher.", "formatVersion ${index.formatVersion}")
        }
        if (index.game != "minecraft") {
            throw BadModpackException("This modpack is not for Minecraft: Java Edition.", "game ${index.game}")
        }
        val mc = index.dependencies["minecraft"]
            ?: throw BadModpackException("This modpack doesn't say which Minecraft version it needs.", "No minecraft dependency")
        SafePaths.id(mc, "Minecraft version")
        val loaders = index.dependencies.filterKeys { it != "minecraft" }.map { (key, value) ->
            val loader = PackLoaders.fromMrpackKey(key) ?: throw unsupportedLoader(key)
            loader to SafePaths.id(value, "loader version")
        }
        if (loaders.size > 1) {
            throw BadModpackException("This modpack asks for more than one mod loader.", "Loaders: ${loaders.map { it.first }}")
        }
        val (loader, loaderVersion) = loaders.firstOrNull() ?: (Loader.VANILLA to null)

        val overrideMods = contents.overrideMods.associateBy { it.path }
        val seen = HashSet<String>()
        val notOnModrinth = mutableListOf<String>()
        val allDrafts = index.files.filter { it.env?.client != "unsupported" }.mapNotNull { f ->
            val path = SafePaths.relative(f.path, "modpack file path")
            if (!seen.add(path)) throw BadModpackException("This modpack lists the same file twice.", "Duplicate path $path")
            val sha1 = f.hashes["sha1"]?.lowercase()?.also { checkHex(it, 40, path) }
            val sha512 = f.hashes["sha512"]?.lowercase()?.also { checkHex(it, 128, path) }
            if (sha1 == null && sha512 == null) throw MissingHashException(path)
            checkSize(f.fileSize, path)
            val url = f.downloads.firstOrNull(::allowedUrl)
            if (url == null) {
                // Older packs list CurseForge's CDN. Modrinth often holds the same file, so it is looked up by hash below.
                if (f.downloads.isEmpty() || !f.downloads.all(::onCurseForge)) {
                    throw BadModpackException("This modpack lists a file the launcher can't download.", "No allowed download for $path")
                }
                if (path in overrideMods) return@mapNotNull null
                return@mapNotNull Draft(path, sha1, sha512, null, f.fileSize, optional = f.env?.client == "optional", mirror = true)
            }
            Draft(path, sha1, sha512, url, f.fileSize, optional = f.env?.client == "optional")
        }.filter { it.path !in overrideMods } + overrideMods.values.map { Draft(it.path, it.sha1, null, null, it.size, fromPack = true) }

        val bySha1 = lookup(emptyMap()) { modrinth.versionsForHashes(allDrafts.mapNotNull { it.sha1 }.distinct(), "sha1") }
        val bySha512 = lookup(emptyMap()) {
            modrinth.versionsForHashes(
                allDrafts.filter { it.sha1 == null || (it.mirror && it.sha1 !in bySha1) }.mapNotNull { it.sha512 }.distinct(),
                "sha512",
            )
        }
        val versionOf = { d: Draft -> d.different ?: d.sha1?.let(bySha1::get) ?: d.sha512?.let(bySha512::get) }
        // Only the exact same file counts; a different version of the mod could break the pack.
        val mirrored = allDrafts.filter { it.mirror }.associateWith { d ->
            versionOf(d)?.files?.firstOrNull { f ->
                (d.sha1 != null && f.hashes["sha1"].equals(d.sha1, ignoreCase = true)) ||
                    (d.sha512 != null && f.hashes["sha512"].equals(d.sha512, ignoreCase = true))
            }?.url?.takeIf(::allowedUrl)
        }
        // Second tier: the same mod at the same version number, built for this game and loader, uploaded as another file.
        val twins = findTwins(allDrafts.filter { it.mirror && mirrored[it] == null && it.path.startsWith("mods/") }, mc, loader)
        notOnModrinth += mirrored.filterValues { it == null }.keys.filter { it !in twins }.map { it.path.substringAfterLast('/') }
        val drafts = allDrafts.filter { !it.mirror || mirrored[it] != null || it in twins }.map { d ->
            val twin = twins[d]
            when {
                twin != null -> d.copy(
                    url = twin.file.url,
                    sha1 = twin.file.hashes["sha1"]?.lowercase(),
                    sha512 = twin.file.hashes["sha512"]?.lowercase(),
                    size = twin.file.size ?: d.size,
                    different = twin.version,
                )
                else -> mirrored[d]?.let { d.copy(url = it) } ?: d
            }
        }
        val packProjects = drafts.mapNotNull { versionOf(it)?.projectId }.toSet()
        val outsideDeps = drafts.flatMap { versionOf(it)?.dependencies.orEmpty() }
            .filter { it.dependencyType == "required" }
            .mapNotNull { it.projectId }
            .filter { it !in packProjects }
        val projects = lookup(emptyList()) { modrinth.projects((packProjects + outsideDeps).toList()) }.associateBy { it.id }

        val entries = drafts.map { d ->
            val version = versionOf(d)
            val project = version?.let { projects[it.projectId] }
            val fileName = d.path.substringAfterLast('/')
            val meta = ModMetadata(
                source = if (version != null) ModSource.MODRINTH else ModSource.LOCAL,
                projectId = version?.projectId,
                versionId = version?.id,
                name = project?.title ?: version?.name ?: fileName,
                projectTitle = project?.title,
                version = version?.versionNumber,
                loaders = version?.loaders.orEmpty().mapNotNull(ModrinthRepository::loaderOf).toSet(),
                gameVersions = version?.takeUnless { ModrinthRepository.isDataPack(it.loaders) }?.gameVersions.orEmpty(),
                dependencies = version?.dependencies.orEmpty().mapNotNull { dep ->
                    val project = dep.projectId?.let(projects::get)
                    // A multi-loader version lists every loader's libraries; another loader's library is not needed here.
                    if (project != null && !ModrinthRepository.runsOn(project.loaders, loader, mc)) return@mapNotNull null
                    ModrinthRepository.dependencyKind(dep.dependencyType)?.let { kind ->
                        // Modrinth also lists libraries a mod bundles in its jar; their slug is usually the bundled mod's id.
                        val bundledId = project?.slug?.takeIf { dep.projectId !in packProjects }
                        val gone = kind == DependencyKind.REQUIRED && dep.projectId != null && project == null
                        ModDependency(kind = kind, projectId = dep.projectId, modId = bundledId, name = dep.fileName ?: project?.title, gone = gone)
                    }
                },
                fileName = fileName,
                downloadUrl = d.url,
                sha1 = d.sha1,
                sha512 = d.sha512,
                sizeBytes = d.size,
                iconUrl = project?.iconUrl,
                projectType = typeOfPath(d.path) ?: project?.projectType?.let(ModrinthRepository::projectTypeNamed),
            )
            ModpackEntry(meta = meta, path = d.path, optional = d.optional, differentBuild = d.different != null)
        }
        return ModpackPlan(
            name = index.name.ifBlank { "Modpack" },
            version = index.versionId,
            minecraftVersion = mc,
            loader = loader,
            loaderVersion = loaderVersion,
            entries = entries,
            overrideFiles = contents.overrides.size,
            notAvailable = notOnModrinth,
        )
    }

    /** A Prism instance is an .mrpack with nothing to download: its mods all come from the zip and are looked up by hash. */
    private suspend fun prismPlan(contents: PackContents.Prism): ModpackPlan {
        val p = contents.instance
        return zipPlan(p.name ?: "Instance", p.managed?.versionName, p.minecraftVersion, p.loader, p.loaderVersion, contents)
            .copy(settings = p.settings, droppedJvmArgs = p.droppedJvmArgs, notAvailable = contents.notAvailable)
    }

    /** A Technic zip is planned like a Prism instance: everything ships in the zip. */
    private suspend fun technicPlan(contents: PackContents.Technic): ModpackPlan {
        val t = contents.instance
        return zipPlan(t.name, null, t.minecraftVersion, t.loader, t.loaderVersion, contents)
    }

    private suspend fun zipPlan(
        name: String,
        version: String?,
        minecraft: String,
        loader: Loader,
        loaderVersion: String?,
        contents: PackContents,
    ): ModpackPlan {
        val deps = buildMap {
            put("minecraft", minecraft)
            PackLoaders.mrpackKey(loader)?.let { key ->
                put(key, loaderVersion ?: throw BadModpackException("This instance doesn't say which mod loader version it needs.", "No $loader version"))
            }
        }
        val index = MrpackIndex(formatVersion = 1, game = "minecraft", versionId = version, name = name, dependencies = deps)
        return modrinthPlan(PackContents.Modrinth(index, contents.overrides, contents.overrideMods), localOnly = true)
    }

    /**
     * An ATLauncher version lists each file with its MD5 and where ATLauncher's CDN keeps it. Files it sends the user to a
     * website for, or keeps on a host the launcher doesn't reach, are left out with a note; a Forge file is the loader.
     */
    private fun atlauncherPlan(contents: PackContents.ATLauncher): ModpackPlan {
        val c = contents.pack.configs
        val mc = SafePaths.id(c.minecraft, "Minecraft version")
        val (loader, loaderVersion) = AtlauncherFormat.loaderOf(c)
        val overrideMods = contents.overrideMods.associateBy { it.path }
        val seen = HashSet<String>()
        val entries = c.mods.filter { it.forClient }.mapNotNull { mod ->
            val folder = AtlauncherFormat.folderOf(mod, mc) ?: return@mapNotNull null
            if ('/' in mod.file) throw UnsafePathException("ATLauncher file name", mod.file)
            val path = SafePaths.relative(folder + mod.file, "modpack file path")
            if (path in overrideMods || !seen.add(path)) return@mapNotNull null
            checkSize(mod.filesize, path)
            val md5 = mod.md5?.lowercase()?.also { checkHex(it, 32, path) }
            val url = mod.downloadUrl()?.takeIf { md5 != null && allowedUrl(it) }
            val type = typeOfPath(path)
            val meta = ModMetadata(
                source = ModSource.LOCAL,
                name = mod.name,
                version = mod.version,
                loaders = if (type == ProjectType.MOD) setOf(loader) else emptySet(),
                gameVersions = if (type == ProjectType.MOD) listOf(mc) else emptyList(),
                fileName = mod.file,
                downloadUrl = url,
                md5 = md5,
                sizeBytes = mod.filesize,
                projectType = type,
                websiteUrl = mod.website?.takeIf { it.startsWith("https://") },
                browserUrl = if (url == null) (mod.pageUrl() ?: mod.website)?.takeIf { it.startsWith("https://") } else null,
            )
            val verdict = if (url == null) note(OFF_SITE_CODE, OFF_SITE_TEXT) else CompatVerdict.UNKNOWN
            ModpackEntry(meta, path, verdict, blocked = url == null, optional = mod.optional, offByDefault = mod.optional && !mod.selected, packSetsDefault = true)
        }
        val packMods = overrideMods.values.map { o ->
            val fileName = o.path.substringAfterLast('/')
            ModpackEntry(
                ModMetadata(source = ModSource.LOCAL, name = fileName, fileName = fileName, sha1 = o.sha1, sizeBytes = o.size, projectType = ProjectType.MOD),
                o.path,
            )
        }
        return ModpackPlan(
            name = contents.pack.name.ifBlank { "Modpack" },
            version = contents.pack.version,
            minecraftVersion = mc,
            loader = loader,
            loaderVersion = loaderVersion,
            entries = entries + packMods,
            overrideFiles = contents.overrides.size,
            iconUrl = contents.pack.iconUrl?.takeIf(::allowedUrl),
        )
    }

    private data class Draft(
        val path: String,
        val sha1: String?,
        val sha512: String?,
        val url: String?,
        val size: Long?,
        val optional: Boolean = false,
        val fromPack: Boolean = false,
        val mirror: Boolean = false,
        /** The Modrinth version that stands in for a pack file no Modrinth file matches by hash. */
        val different: ModrinthApi.Version? = null,
    )

    private fun unsupportedLoader(name: String) =
        BadModpackException("This modpack uses a mod loader the launcher doesn't support.", "Unsupported loader $name")

    private fun note(code: String, text: String) =
        CompatVerdict(Level.UNKNOWN, listOf(CompatReason(code, Level.UNKNOWN, ReasonSource.METADATA, text)), emptyList())

    private suspend fun findTwins(drafts: List<Draft>, mc: String, loader: Loader): Map<Draft, SameVersionFinder.Found> {
        if (drafts.isEmpty()) return emptyMap()
        val finder = SameVersionFinder(modrinth)
        val loaders = ModrinthRepository.loaderNames(loader, mc) ?: listOf(loader.name.lowercase())
        val gate = Semaphore(PARALLEL_TWIN_LOOKUPS)
        return coroutineScope {
            drafts.take(MAX_TWIN_LOOKUPS).map { d ->
                async {
                    val found = gate.withPermit { finder.find(d.path.substringAfterLast('/'), mc, loaders) }
                    found?.takeIf { allowedUrl(it.file.url) && (it.file.hashes["sha1"] != null || it.file.hashes["sha512"] != null) }?.let { d to it }
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }

    private fun allowedUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host in NetworkPolicy.ALLOWED
    }

    private fun onCurseForge(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.host in CURSEFORGE_HOSTS
    }

    private fun checkHost(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw BadModpackException("This modpack file is damaged.", "Bad URL $url")
        if (!parsed.isHttps || parsed.host !in NetworkPolicy.ALLOWED) throw BlockedHostException(parsed.host)
    }

    private fun checkHex(value: String, length: Int, path: String) {
        if (value.length != length || value.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            throw BadModpackException("This modpack file is damaged.", "Bad hash for $path")
        }
    }

    private fun checkSize(size: Long?, path: String) {
        if (size != null && size < 0) throw BadModpackException("This modpack file is damaged.", "Negative size for $path")
    }

    private fun typeOfPath(path: String): ProjectType? = when (path.substringBefore('/')) {
        "mods" -> ProjectType.MOD
        "resourcepacks" -> ProjectType.RESOURCEPACK
        "shaderpacks" -> ProjectType.SHADER
        else -> null
    }

    companion object {
        private val CURSEFORGE_HOSTS = setOf("edge.forgecdn.net", "media.forgecdn.net")
        private val instanceLocks = ConcurrentHashMap<String, Mutex>()

        /**
         * One update, recovery, rename, copy or delete per instance at a time, so a cancelled update's
         * cleanup can't run into the next change.
         */
        fun instanceLock(instanceId: String): Mutex = instanceLocks.computeIfAbsent(instanceId) { Mutex() }

        const val PARALLEL_CHECKS = 8
        private const val ICON_LOOKUP_MS = 10_000L
        private const val MAX_ICON_BYTES = 4L * 1024 * 1024
        const val PARALLEL_TWIN_LOOKUPS = 3
        const val MAX_TWIN_LOOKUPS = 80
        private const val MISSING_DEPENDENCY = "missing_dependency"
        private val RECHECK_CODES = setOf(MISSING_DEPENDENCY, "dependency_maybe_missing", "wrong_loader")
        const val MAX_ADD_ROUNDS = 3
        const val MAX_ADDED_MODS = 10
        const val PREVIEW_ID = "modpack-preview"
        const val UNSUPPORTED_CODE = "modpack_file_unsupported"
        const val UNSUPPORTED_TEXT = "The launcher can't install this kind of file yet."
        const val OFF_SITE_CODE = "modpack_file_off_site"
        const val OFF_SITE_TEXT = "This file is on a website the launcher doesn't download from, so the pack installs without it."
        /** An imported instance's icon, `icon.<ext>` in the instance folder. */
        const val ICON_FILE = "icon"
        private const val IMPORTED_PLAY_TIME = "import"
        /** Zips of what a modpack update replaced, in the instance folder. */
        const val BACKUP_DIR = "modpack-backups"
        const val STAGE_DIR = "modpack-update"
        /** Present while an update may need undoing, outside [STAGE_DIR] so a crash can't lose it with the staged files. */
        const val UPDATE_MARKER = "modpack-update.json"
        const val BROKEN_TEXT = "An earlier update of this instance stopped halfway and can't be undone. Its backups are in modpack-backups in the instance folder. To play it as it is, delete modpack-update.json in the instance folder with the Files app."

        /** What an interrupted update left in [instanceId]: null for nothing, else whether it can be undone. */
        fun pendingUpdate(paths: LauncherPaths, instanceId: String): PendingUpdate? = when (readMarker(paths, instanceId)) {
            MarkerRead.None -> null
            MarkerRead.Unusable -> PendingUpdate.BROKEN
            is MarkerRead.Usable -> PendingUpdate.RECOVERABLE
        }

        private fun markerFile(paths: LauncherPaths, instanceId: String) = File(File(paths.instancesDir, instanceId), UPDATE_MARKER)

        private fun readMarker(paths: LauncherPaths, instanceId: String): MarkerRead {
            val file = markerFile(paths, instanceId)
            if (!file.exists()) return MarkerRead.None
            val marker = runCatching { ContentJson.decodeFromString(UpdateMarker.serializer(), file.readText()) }.getOrNull() ?: return MarkerRead.Unusable
            val name = marker.backup
            val plain = name.endsWith(".zip") && !name.startsWith(".") && '/' !in name && '\\' !in name
            val zip = File(File(File(paths.instancesDir, instanceId), BACKUP_DIR), name).takeIf { plain && it.isFile } ?: return MarkerRead.Unusable
            if (runCatching { java.util.zip.ZipFile(zip).close() }.isFailure) return MarkerRead.Unusable
            return MarkerRead.Usable(marker, zip)
        }
        private const val KEEP_BACKUPS = 2
        private val PRISM_PACK_FOLDERS = setOf("mods", "resourcepacks", "shaderpacks")
        private val PRISM_ONLY_FILES = setOf("usercache.json", "usernamecache.json")
        private val PRISM_ONLY_FOLDERS = setOf("saves", "logs", "crash-reports", "screenshots")
        private const val OLD_VERSION_FILE = "modpack-recorded-version.tmp"
        private val log = java.util.logging.Logger.getLogger("DefaultModpackImporter")
        private const val BACKUP_GAME = "game/"
        private const val BACKUP_LAUNCHER = "launcher/"
        private const val DISABLED = ".disabled"
    }
}

enum class PendingUpdate { RECOVERABLE, BROKEN }

/**
 * Paths to leave unticked when the plan is first shown: the files the pack author made optional, as Prism does,
 * except where the pack itself says an optional file starts picked.
 */
fun ModpackPlan.defaultSkip(): Set<String> =
    entries.filter { it.optional && (!it.packSetsDefault || it.offByDefault) }.map { it.path }.toSet()

/**
 * The unticked paths in [skip] that still install, turned off: optional files the pack can fetch or carries, and
 * controller mods, so the user can turn one on later. Any other broken or blocked file stays out, as does any file the pack requires.
 */
fun ModpackPlan.turnedOff(skip: Set<String>): Set<String> =
    entries.filter { e ->
        val controller = e.verdict.isControllerMod
        (e.optional || controller) && e.path in skip && !e.blocked && (controller || e.verdict.level != Level.BROKEN) && !e.path.endsWith(".disabled")
    }.map { it.path }.toSet()

/** Controller mods in the pack. They always start turned off, whatever the "remove the ones that won't work" switch says. */
fun ModpackPlan.controllerMods(): Set<String> =
    entries.filter { !it.blocked && it.verdict.isControllerMod }.map { it.path }.toSet()

/**
 * Whether "remove the ones that won't work" starts on: only when the mod's own published info says each of
 * them is for another loader or for no loader. A missing library, a rule, a scan or a crash can be wrong
 * about a mod that works, and a store's game version list is often narrower than what the jar accepts.
 */
fun ModpackPlan.removeBrokenByDefault(): Boolean = entries.filter { it.verdict.level == Level.BROKEN && !it.verdict.isControllerMod }.all { e ->
    e.verdict.reasons.any {
        it.level == Level.BROKEN && (
            (it.source == ReasonSource.METADATA && it.code in SURE_BROKEN_CODES) ||
                it.source == ReasonSource.RULES_DB
            )
    }
}

private val SURE_BROKEN_CODES = setOf("wrong_loader", "needs_loader")

/** A bad path or a broken zip inside a pack is the pack's fault, so its text says so instead of blaming a download. */
private fun Throwable.packFailure(sink: ProgressSink? = null): InstallProgress {
    val base = toFailure(sink)
    return when {
        this is UnsafePathException -> base.copy(stepCode = UNSAFE_PACK_PATH_CODE, step = UNSAFE_PACK_PATH_TEXT)
        isDamagedPack() -> base.copy(
            stepCode = DAMAGED_PACK_CODE,
            step = if (this is InstallException) base.step else DAMAGED_PACK_TEXT,
            failure = base.failure?.copy(kind = FailureKind.DAMAGED, host = null, httpCode = null, resumable = false),
        )
        else -> base
    }
}

private fun Throwable.isDamagedPack(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it is ZipException || (it is InstallException && it.fallbackText == DAMAGED_PACK_TEXT) }

internal const val UNSAFE_PACK_PATH_TEXT = "This modpack contains an unsafe file path."
const val UNSAFE_PACK_PATH_CODE = "ERROR_UNSAFE_PACK_PATH"
const val DAMAGED_PACK_CODE = "ERROR_DAMAGED_MODPACK"
internal const val DAMAGED_PACK_TEXT = "This modpack file is damaged."
