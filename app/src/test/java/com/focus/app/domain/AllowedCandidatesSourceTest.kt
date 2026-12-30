package com.focus.app.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AllowedCandidatesSourceTest {
    @Test
    fun onlyAllowedAppsBecomeSelectableAgain() = runBlocking {
        val source = object : InstalledAppsSource {
            override suspend fun loadApps() = listOf(
                DiscoveredApp("com.pay", "Pay", ProtectionReason.AlwaysAllowed),
                DiscoveredApp("com.phone", "Phone", ProtectionReason.Phone),
            )

            override fun changes(): Flow<Unit> = emptyFlow()
        }
        assertEquals(
            listOf(null, ProtectionReason.Phone),
            AllowedCandidatesSource(source).loadApps().map { it.protection },
        )
    }
}
