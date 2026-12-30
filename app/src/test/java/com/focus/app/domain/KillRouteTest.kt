package com.focus.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class KillRouteTest {
    private fun route(setting: KillMethod, owner: Boolean, shizuku: Boolean, verdict: OwnerKillVerdict) =
        resolveKillRoute(setting, owner, shizuku, verdict)

    @Test
    fun autoPrefersShizukuThenATestedOwner() {
        val kills = OwnerKillVerdict.Kills
        assertEquals(KillRoute.Use(KillMethod.Shizuku), route(KillMethod.Auto, true, true, kills))
        assertEquals(KillRoute.Use(KillMethod.DeviceOwner), route(KillMethod.Auto, true, false, kills))
        assertEquals(KillRoute.Blocked(KillBlocker.NoBackend), route(KillMethod.Auto, false, false, kills))
    }

    @Test
    fun aChosenMethodNeverFallsBack() {
        assertEquals(
            KillRoute.Blocked(KillBlocker.ShizukuNeeded),
            route(KillMethod.Shizuku, true, false, OwnerKillVerdict.Kills),
        )
        assertEquals(
            KillRoute.Blocked(KillBlocker.OwnerCannotKill),
            route(KillMethod.DeviceOwner, true, true, OwnerKillVerdict.DoesNotKill),
        )
    }
}
