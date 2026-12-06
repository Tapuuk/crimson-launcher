package com.phonelauncher.app

import com.phonelauncher.core.model.PhoneSafeEntry
import com.phonelauncher.core.model.PhoneSafeKind
import com.phonelauncher.core.model.PhoneSafeStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class FakePhoneSafeStore : PhoneSafeStore {
    val rows = MutableStateFlow<List<PhoneSafeEntry>>(emptyList())

    override fun observe(instanceId: String): Flow<List<PhoneSafeEntry>> = rows.map { all -> all.filter { it.instanceId == instanceId } }

    override suspend fun forInstance(instanceId: String) = rows.value.filter { it.instanceId == instanceId }

    override suspend fun save(entry: PhoneSafeEntry) = rows.update { all ->
        all.filterNot { it.instanceId == entry.instanceId && it.kind == entry.kind && it.key == entry.key } + entry
    }

    override suspend fun delete(instanceId: String, kind: PhoneSafeKind, key: String) = rows.update { all ->
        all.filterNot { it.instanceId == instanceId && it.kind == kind && it.key == key }
    }

    override suspend fun markSeen(instanceId: String) = rows.update { all -> all.map { if (it.instanceId == instanceId) it.copy(seen = true) else it } }
}
