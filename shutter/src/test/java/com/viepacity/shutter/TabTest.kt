package com.viepacity.shutter

import org.junit.Assert.assertEquals
import org.junit.Test

/** Checked on every build, before anything reaches the tablet. */
class TabTest {
    private val pull = 40f
    @Test fun holdFoldsAndStaysFolded() = assertEquals(Release.NONE, tabRelease(tucked = true, held = true, moved = false, pulledPx = 0f, pullNeededPx = pull))
    @Test fun tapOnTabBringsItBack() = assertEquals(Release.UNTUCK, tabRelease(tucked = true, held = false, moved = false, pulledPx = 0f, pullNeededPx = pull))
    @Test fun pullFromTabBringsItBack() = assertEquals(Release.UNTUCK, tabRelease(tucked = true, held = false, moved = true, pulledPx = 80f, pullNeededPx = pull))
    @Test fun slideAlongEdgeKeepsTab() = assertEquals(Release.SAVE, tabRelease(tucked = true, held = false, moved = true, pulledPx = 5f, pullNeededPx = pull))
    @Test fun tapOnButtonShoots() = assertEquals(Release.SHOOT, tabRelease(tucked = false, held = false, moved = false, pulledPx = 0f, pullNeededPx = pull))
    @Test fun dragButtonSaves() = assertEquals(Release.SAVE, tabRelease(tucked = false, held = false, moved = true, pulledPx = 100f, pullNeededPx = pull))
}
