package org.flowtranslate

import org.junit.Assert.assertEquals
import org.junit.Test

class RegionGeometryTest {
    @Test fun reverseDragAndCornerResizeClampToSafeBounds() {
        val selected = RegionGesture(290, 460, null, 300, 500, 24, 24).update(70, 90)
        assertEquals(RegionBox(70, 90, 290, 460), selected)
        assertEquals(RegionBox(70, 90, 300, 500),
            RegionGesture(288, 456, selected, 300, 500, 24, 24).update(550, 900))
        assertEquals(RegionBox(266, 436, 290, 460),
            RegionGesture(70, 90, selected, 300, 500, 24, 24).update(500, 750))
    }

    @Test fun movingSelectionPreservesSizeAtScreenEdge() {
        val selected = RegionBox(20, 50, 150, 150)
        val drag = RegionGesture(75, 90, selected, 300, 500, 24, 24)
        assertEquals(RegionBox(170, 400, 300, 500), drag.update(500, 900))
        assertEquals(RegionBox(0, 0, 130, 100), drag.update(-100, -100))
    }

    @Test fun screenshotCropAccountsForWindowOffsetAndScaling() {
        val window = RegionBox(80, 120, 680, 920)
        val selection = RegionBox(140, 200, 380, 360)
        assertEquals(RegionBox(120, 160, 600, 480), cropBox(selection, window, 1200, 1600))
        assertEquals(RegionBox(0, 0, 1200, 1600), cropBox(RegionBox(0, 0, 800, 1000), window, 1200, 1600))
    }
}
