package com.phonelauncher.app.domain

import com.phonelauncher.core.model.ModRepository
import com.phonelauncher.core.model.ModSource
import com.phonelauncher.core.model.ProjectType

/** The mod sites the user can browse. Modrinth is the only one. */
class ModSources(private val repos: List<ModRepository>) {
    /** Sites with content for an instance; modpack-only sites are left out. */
    val sources: List<ModSource> get() = sourcesFor(ProjectType.MOD)

    val packSources: List<ModSource> get() = sourcesFor(ProjectType.MODPACK)

    fun sourcesFor(type: ProjectType): List<ModSource> = repos.filter { type in it.types }.map { it.source }

    /** Sources that aren't sites, like files added by hand, get the first site. */
    fun of(source: ModSource): ModRepository = repos.firstOrNull { it.source == source } ?: repos.first()
}
