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

    @Test fun onlineInvitesAndOpaquePlaylists() {
        for (ip in listOf("100.64.0.1","100.127.255.254")) assertTrue(isInvite("http://$ip:52344/#$id"))
        for (ip in listOf("100.63.1.1","100.128.1.1","100.100.100.100","8.8.8.8")) assertFalse(isInvite("http://$ip:52344/#$id"))
        val root = "/$id/video/$id"
        val streams = RoomStreams(root,"https://media.example.org/stream/main.m3u8?secret")
        val master = streams.playlist(streams.entry,"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=222\nhi/index.m3u8?t=secret")!!
        assertFalse("secret" in master)
        val child = master.trim().substringAfterLast('\n')
        val body = streams.playlist(child,"#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5,\nseg.ts?secret")!!
        assertFalse("secret" in body)
        val segment = body.trim().substringAfterLast('\n')
        assertTrue(RoomProtocol.localVideo(segment,id))
        assertEquals("https://media.example.org/stream/hi/seg.ts?secret",streams.lookup(segment))
        assertNull(streams.lookup("$root/../video"))
        for (line in listOf("https://other.example.org/x","http://127.0.0.1/x","file:///tmp/x","#EXT-X-KEY:METHOD=AES-128,URI=\"secret\"")) {
            assertNull(streams.playlist(child,"#EXTM3U\n$line"))
        }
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
