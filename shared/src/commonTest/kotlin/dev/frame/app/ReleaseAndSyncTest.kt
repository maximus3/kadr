package dev.frame.app

import kotlin.test.*

class ReleaseAndSyncTest {
    @Test fun onlySustainedDriftInOneDirectionCounts() {
        val lan = RoomDrift(false)
        assertFalse(lan.confirmed(0.9,1.0))
        assertFalse(lan.confirmed(-0.02,1.0))
        assertTrue(lan.confirmed(-0.02,1.0))
        lan.reset()
        repeat(5) { assertFalse(lan.confirmed(0.014,1.5)) }
        assertFalse(lan.confirmed(0.024,1.5))
        assertTrue(lan.confirmed(0.024,1.5))
        val online = RoomDrift(true)
        repeat(10) { assertFalse(online.confirmed(0.05,1.0)) }
        repeat(2) { assertFalse(online.confirmed(0.3,1.0)) }
        assertFalse(online.confirmed(0.0,1.0))
        repeat(2) { assertFalse(online.confirmed(0.3,1.0)) }
        assertTrue(online.confirmed(0.3,1.0))
        assertFalse(online.confirmed(1.0,0.0))
    }

    @Test fun stableUpdatesMustIncreaseVersionAndBuild() {
        val sha = "a".repeat(64)
        val message = "Kadr-update-v1 0.10.0 11 $sha $sha $sha"
        val feed = message + "\n" + "A".repeat(512) + "\n"
        val release = assertNotNull(UpdateFeed.parse(feed))
        assertEquals(message,release.message)
        assertTrue(release.newerThan("0.9.9",10))
        assertFalse(release.newerThan("0.10.0",10))
        assertFalse(release.newerThan("1.0.0",10))
        assertFalse(release.newerThan("0.9.9",11))
        assertEquals("https://github.com/maximus3/kadr/releases/download/v0.10.0/Kadr-0.10.0.apk",release.apkUrl)
        for (invalid in listOf("../a","v0.10.0","0.10.0-rc","0.010.0","0.1.0/../x")) {
            assertNull(UpdateFeed.parse(feed.replace("0.10.0",invalid)))
        }
        assertNull(UpdateFeed.parse(feed + "extra"))
        assertNull(UpdateFeed.parse(feed.replace(sha,"bad")))
        assertNull(UpdateFeed.parse(message))
    }
}
