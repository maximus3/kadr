package dev.frame.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID

class RoomTransportTest {
    @Test fun liveRoom() {
        val host = RoomHost("127.0.0.1","Kadr".toByteArray(),loopback=true)
        val client = RoomClient(host.link,loopback=true)
        host.use {
            val base = host.link.substringBefore("/#")
            fun request(path: String, method: String = "GET", bytes: String? = null): Int {
                val c = URL(base+path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
                c.requestMethod = method
                if (bytes != null) c.setRequestProperty("Range",bytes)
                return try { c.responseCode } finally { c.disconnect() }
            }
            assertThrows(IllegalArgumentException::class.java) { RoomClient(host.link) }
            assertEquals(200,request("/"))
            assertEquals(405,request("/","POST"))
            assertEquals(404,request("/state/"+UUID.randomUUID()))
            assertEquals("",client.state(-1).getString("src"))
            val data = ByteArray(210000) { (it%251).toByte() }
            val file = RoomFile(data.size.toLong(),"video/mp4") { offset ->
                ByteArrayInputStream(data,offset.toInt(),data.size-offset.toInt())
            }
            host.video = Broadcast(title="Файл",file=file,position=10.0,revision=1,preparing=true)
            val state = client.state(-1)
            assertTrue(state.getBoolean("preparing"))
            assertTrue(host.waiting(1))
            val path = state.getString("src")
            assertTrue(client.isFile(path))
            assertEquals(200,request(path,"HEAD"))
            assertEquals(416,request(path,bytes="bytes=210000-"))
            client.file(path,11,190000).first.use { assertArrayEquals(data.copyOfRange(11,190011),it.readBytes()) }
            host.video = host.video.copy(rate=1.5,anchor=monotonic()+1,preparing=false)
            assertEquals(10.0,client.state(1).getDouble("time"),0.001)
            assertFalse(host.waiting(1))
            assertEquals(1,host.viewers())
            host.video = Broadcast(remote="https://example.org/2.mp4",revision=2)
            assertEquals("https://example.org/2.mp4",client.state(1).getString("src"))
            assertEquals(404,request(path))
        }
        assertThrows(IOException::class.java) { client.state(2) }
    }
}
