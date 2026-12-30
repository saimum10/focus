package com.focus.app.domain

import kotlinx.coroutines.flow.Flow

/**
 * The app list as the "Always allowed" screen needs it: apps that are already allowed are
 * offered as selectable again (so they can be unticked), everything else is unchanged.
 */
class AllowedCandidatesSource(private val source: InstalledAppsSource) : InstalledAppsSource {
    override suspend fun loadApps(): List<DiscoveredApp> = source.loadApps().map {
        if (it.protection == ProtectionReason.AlwaysAllowed) it.copy(protection = null) else it
    }

    override fun changes(): Flow<Unit> = source.changes()
}
