package dev.frame.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class UpdateTest {
    @Test fun unsignedUpdateIsRejected() {
        val hash = "a".repeat(64)
        val feed = "Kadr-update-v1 9.0.0 999 $hash $hash $hash\n" + "A".repeat(512)
        assertNotNull(UpdateFeed.parse(feed))
        assertTrue(runCatching { verifiedRelease(feed) }.isFailure)
    }

    @Test fun verifyLocalReleaseIfProvided() {
        val path = System.getenv("KADR_TEST_UPDATE")
        assumeTrue(!path.isNullOrEmpty())
        val data = File(requireNotNull(path)).readText()
        val release = verifiedRelease(data)
        assertTrue(release.newerThan("0.8.1",9))
        val modified = data.replaceFirst(release.version,"9.9.9")
        assertTrue(runCatching { verifiedRelease(modified) }.isFailure)
    }
}
