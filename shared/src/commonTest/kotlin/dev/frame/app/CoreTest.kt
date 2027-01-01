package dev.frame.app

import kotlin.test.*

class CoreTest {
    private val id = "C3DD05FC-4381-4E1E-835E-78EE44CE119A"

    @Test fun roomAddressesNeverBecomeSearchQueries() {
        val link = "http://192.168.1.12:49250/#$id"
        assertEquals(InputKind.ROOM, classifyInput(link, ""))
        assertEquals(InputKind.INCOMPLETE_ROOM, classifyInput(link.substringBefore('#'), ""))
        for (host in listOf("127.0.0.1","172.32.0.1","192.168.1.256","10.0.0.01","router.local","10.0.0.1@site.com")) {
            val invalid = link.replace("192.168.1.12",host)
            assertFalse(isInvite(invalid))
            assertNotEquals(InputKind.TITLE, classifyInput(invalid, ""))
        }
        assertFalse(isInvite(link.replace("49250","65536")))
        assertEquals(InputKind.MEDIA,classifyInput("https://example.org/a.mp4?foo=bar",""))
        assertEquals(InputKind.TITLE,classifyInput("Три плюс два",""))
    }

    @Test fun playbackBySeries() {
        val one = Episode("1","1")
        val ten = Episode("1","10")
        val eps = listOf(ten,one,one,Episode("2","1"))
        assertEquals(listOf(one,ten),selectedEpisodes(eps,"1",setOf("1","10")))
        assertNull(one.following(eps))
        assertEquals(Episode("2","1"),ten.following(eps))
        val points = listOf(WatchPoint(0,"a",one,false,3000),WatchPoint(1,"b",null,false,1234),
            WatchPoint(2,"a",ten,true,0),WatchPoint(3,"b",null,true,0))
        assertEquals(listOf(2,1),continueHeads(points).map { it.index })
        assertEquals(10,titleInfo("Сериал S01E10.mp4",null,null).number)
    }

    @Test fun byteRanges() {
        assertTrue(RoomProtocol.localVideo("/$id/video/$id",id))
        assertFalse(RoomProtocol.localVideo("/$id/video/../$id",id))
        assertEquals(ByteSlice(12,20),RoomProtocol.slice("bytes=12-99",20))
        assertEquals(ByteSlice(17,20),RoomProtocol.slice("bytes=-3",20))
        for (range in listOf("bytes=-0","bytes=2-1","bytes=20-","bytes=0-1,4-5","bytes=+1-","bytes=0-9223372036854775808")) {
            assertNull(RoomProtocol.slice(range,20))
        }
    }
}
