package me.laumss.docucraft

import me.laumss.docucraft.host.*
import org.junit.Assert.*
import org.junit.Test

class HostLifecycleTest {
    @Test fun printingRoutesAreAlwaysAvailableInTheirOwnHost() {
        assertEquals(PanelWorkflow.CONVERSION, PanelRoute.resolve(2, PanelHost.NOTE).workflow)
        assertEquals(PanelWorkflow.PRINTING, PanelRoute.resolve(0, PanelHost.NOTE).workflow)
        assertEquals(PanelWorkflow.CONVERSION, PanelRoute.resolve(0, PanelHost.DOCUMENT).workflow)
        assertEquals(PanelWorkflow.PRINTING, PanelRoute.resolve(5, PanelHost.DOCUMENT).workflow)
        assertEquals(PanelWorkflow.CONVERSION, PanelRoute.resolve(5, PanelHost.NOTE).workflow)
        assertEquals(PanelWorkflow.PRINTING, PanelRoute.resolve(2, PanelHost.DOCUMENT).workflow)
        assertEquals(PanelWorkflow.PAGE_GRID, PanelRoute.resolve(3, PanelHost.NOTE).workflow)
        assertEquals(PanelWorkflow.SETTINGS, PanelRoute.resolve(4, PanelHost.NOTE).workflow)
        assertEquals(PanelWorkflow.CONVERSION, PanelRoute.resolve(null, PanelHost.DOCUMENT).workflow)
    }

    @Test fun onlyConversionSurvivesHidingAndExplicitCancelRetiresEveryEpoch() {
        for (retain in listOf(false, true)) {
            val jobs = PanelJobLifetime(retain)
            val epoch = jobs.start()
            jobs.hide()
            assertEquals(retain, jobs.isCurrent(epoch, false))
            jobs.cancel()
            assertFalse(jobs.isCurrent(epoch, true))
        }
    }

    @Test fun hostPermissionValuesAndResponseGettersAreInterpreted() {
        for (granted in listOf(1, 2.0, "1", "2")) assertTrue(PluginPermissions.granted(granted))
        for (denied in listOf(0, 3, "0", "rejected", null)) assertFalse(PluginPermissions.granted(denied))
        class Response(val isSuccess: Boolean, val result: Int, val error: Throwable?)
        assertEquals("denied", HostResponse(Response(false, 0, Exception("denied"))).message)
        assertTrue(HostResponse(Response(true, 1, null)).isSuccess)
    }
}
