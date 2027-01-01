package dev.frame.app

import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal fun monotonic() = System.nanoTime() / 1e9

private fun InputStream.headers(): List<String> {
    val result = mutableListOf<String>()
    val line = StringBuilder()
    repeat(16384) {
        when (val c = read()) {
            -1 -> throw EOFException()
            13 -> Unit
            10 -> {
                if (line.isEmpty()) return result
                result.add(line.toString())
                line.clear()
            }
            else -> line.append(c.toChar())
        }
    }
    throw IOException("Headers too large")
}

private fun List<String>.field(key: String) = firstOrNull { it.startsWith("$key:", true) }
    ?.substringAfter(':')?.trim()

// Only the two endpoints of a validated room invitation. No redirects, DNS,
// arbitrary HTTP URLs, site cookies or changes to the app's network policy.
internal class RoomClient(invite: String, loopback: Boolean = false) {
    private val url = URL(invite.also { require(isInvite(it, loopback)) })
    val online = RoomProtocol.onlineAddress(url.host)
    private val viewer = UUID.randomUUID().toString()
    private val endpoint = InetSocketAddress(InetAddress.getByAddress(url.host.split('.').map { it.toInt().toByte() }.toByteArray()),url.port)
    fun isFile(src: String) = RoomProtocol.localVideo(src, url.ref)
    private fun get(path: String, extra: String, status: Int): Pair<InputStream, Long> {
        val socket = Socket()
        try {
            socket.connect(endpoint, if (online) 4000 else 1600)
            socket.soTimeout = if (path.startsWith("/${url.ref}/state/")) (if (online) 4000 else 1800) else 20000
            val request = "GET $path HTTP/1.1\r\nHost: ${url.authority}\r\nConnection: close\r\n$extra\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            val input = socket.getInputStream().buffered()
            val headers = input.headers()
            if (headers.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() != status) throw IOException("Room response")
            val size = headers.field("Content-Length")?.toLongOrNull() ?: -1L
            return input to size
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    fun state(ready: Int): JSONObject {
        val (input,size) = get("/${url.ref}/state/$viewer", "X-Kadr-Ready: $ready",200)
        return input.use {
            if (size !in 1..65536L) throw IOException("Invalid state")
            val bytes = ByteArray(size.toInt())
            DataInputStream(it).readFully(bytes)
            JSONObject(String(bytes, Charsets.UTF_8))
        }
    }
    fun file(src: String, start: Long, length: Long): Pair<InputStream, Long> {
        if (!isFile(src) || start < 0) throw IOException("Invalid source")
        val end = if (length > 0) (start + length - 1).toString() else ""
        if (start == 0L && length < 0 && src.count { it == '/' } == 4) return get(src,"",200)
        return get(src, "Range: bytes=$start-$end",206)
    }
}

internal data class RoomFile(val size: Long, val mime: String, val open: (Long) -> InputStream)
internal data class Broadcast(
    val title: String = "", val remote: String = "", val file: RoomFile? = null,
    val position: Double = 0.0, val rate: Double = 0.0, val anchor: Double = monotonic(),
    val revision: Int = 0, val speed: Double = 1.0, val preparing: Boolean = false,
    val generation: String = UUID.randomUUID().toString()
)

internal class RoomHost(ip: String, private val html: ByteArray, loopback: Boolean = false,
                        val online: Boolean = RoomProtocol.onlineAddress(ip),
                        private val upstream: OkHttpClient = OkHttpClient.Builder()
                            .followRedirects(false).readTimeout(20,TimeUnit.SECONDS).build()) : Closeable {
    private val token = UUID.randomUUID().toString()
    private val server = ServerSocket().apply {
        require(isInvite("http://$ip:1/#$token",loopback))
        bind(InetSocketAddress(InetAddress.getByName(ip),0))
    }
    val link = "http://$ip:${server.localPort}/#$token"
    private var streams: RoomStreams? = null
    @Volatile var video = Broadcast()
        @Synchronized set(value) {
            if (value.generation != field.generation) {
                upstream.dispatcher.cancelAll()
                streams = if (online && value.file == null && secure(value.remote) != null)
                    RoomStreams("/$token/video/" + value.generation, value.remote) else null
            }
            field = value
        }
    private val viewers = ConcurrentHashMap<String,Pair<Double,Int?>>()
    fun viewers(): Int {
        viewers.entries.removeAll { monotonic() - it.value.first > 5 }
        return viewers.size
    }
    fun hasNativeViewer() = viewers.values.any { (time,ready) ->
        ready != null && monotonic() - time < 3
    }
    fun waiting(revision: Int) = viewers.values.any { (time,ready) ->
        ready != null && ready != revision && monotonic() - time < 3
    }
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val pool = ThreadPoolExecutor(0,24,10,TimeUnit.SECONDS,SynchronousQueue())
    init {
        thread(name="Kadr room", isDaemon=true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: IOException) { break }
                clients.add(client)
                try {
                    pool.execute {
                        try { client.use { it.soTimeout = 6000; respond(it) } }
                        catch (_: IOException) { /* viewer disconnected */ }
                        catch (_: SecurityException) { /* content permission was revoked */ }
                        finally { clients.remove(client) }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    clients.remove(client)
                    client.close()
                }
            }
        }
    }

    private fun respond(socket: Socket) {
        val request = socket.getInputStream().buffered().headers()
        val received = monotonic()
        val cmd = request.firstOrNull()?.split(" ") ?: return
        val out = socket.getOutputStream()
        fun header(code: String, type: String, length: Long, extra: String = "") {
            val size = if (length >= 0) "Content-Length: $length\r\n" else ""
            out.write(("HTTP/1.1 $code\r\nContent-Type: $type\r\n$size" +
                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n" +
                "X-Content-Type-Options: nosniff\r\nConnection: close\r\n$extra\r\n").toByteArray())
        }
        fun body(type: String, data: ByteArray) {
            header("200 OK",type,data.size.toLong())
            if (cmd[0] == "GET") out.write(data)
        }
        if (cmd.size != 3 || cmd[0] !in listOf("HEAD","GET")) return header("405 Method Not Allowed","text/plain",0)
        val path = cmd[1]
        if (path == "/") return body("text/html; charset=utf-8",html)
        val (current, index) = synchronized(this) { video to streams }
        val file = current.file
        val resource = "/$token/video/${current.generation}"
        if (path.startsWith("/$token/state/") && runCatching { UUID.fromString(path.substringAfter("/state/")) }.isSuccess) {
            if (viewers.size >= 128) viewers()
            if (viewers.size < 128 || viewers.containsKey(path)) viewers[path] = received to request.field("X-Kadr-Ready")?.toIntOrNull()
            val state = JSONObject().put("src", if (file != null) resource else if (online) index?.entry.orEmpty() else current.remote)
                .put("title",current.title).put("rate",current.rate).put("speed",current.speed)
                .put("time",current.position + maxOf(0.0, received-current.anchor)*current.rate)
                .put("position",current.position).put("anchor",current.anchor).put("revision",current.revision)
                .put("online",online).put("preparing",current.preparing).put("received",received).put("sent",monotonic())
            return body("application/json",state.toString().toByteArray())
        }
        val range = request.field("Range")
        if (index != null) {
            val url = synchronized(index) { index.lookup(path) } ?: return header("404 Not Found","text/plain",0)
            val playlist = path.endsWith(".m3u8")
            val builder = Request.Builder().url(url).header("Accept-Encoding","identity")
            if (!playlist) {
                if (cmd[0] == "HEAD") builder.head()
                if (range != null) {
                    if (!range.matches(Regex("bytes=([0-9]+-[0-9]*|-[0-9]+)"))) return header("416 Range Not Satisfiable","text/plain",0)
                    builder.header("Range",range)
                }
            }
            fun failed() = header("502 Bad Gateway","text/plain",0)
            val response = try { upstream.newCall(builder.build()).execute() } catch (_: IOException) { return failed() }
            response.use {
                val source = it.body ?: return failed()
                if (it.code !in listOf(200,206) || current.generation != video.generation) return failed()
                if (playlist) {
                    val bytes = it.peekBody(1048577).bytes()
                    if (bytes.size > 1048576) return failed()
                    val text = synchronized(index) { index.playlist(path,bytes.decodeToString()) } ?: return failed()
                    return body("application/vnd.apple.mpegurl",text.toByteArray())
                }
                val mime = it.header("Content-Type")?.substringBefore(';')?.lowercase() ?: "application/octet-stream"
                if (!mime.matches(Regex("(video|audio)/[a-z0-9.+-]+")) &&
                    mime !in listOf("application/octet-stream","application/mp4","binary/octet-stream","text/vtt")) return failed()
                val bounds = it.header("Content-Range")?.takeIf { value -> value.matches(Regex("bytes [0-9]+-[0-9]+/[0-9]+")) }
                val extra = "Accept-Ranges: bytes\r\n" + (bounds?.let { value -> "Content-Range: $value\r\n" } ?: "")
                val length = it.header("Content-Length")?.toLongOrNull() ?: source.contentLength()
                header(if (it.code == 206) "206 Partial Content" else "200 OK",mime,length,extra)
                if (cmd[0] == "HEAD") return
                val stream = source.byteStream()
                val bytes = ByteArray(128*1024)
                while (current.generation == video.generation) {
                    val count = stream.read(bytes)
                    if (count < 0) break
                    out.write(bytes,0,count)
                }
            }
            return
        }
        if (file == null || path != resource) return header("404 Not Found","text/plain",0)
        val slice = RoomProtocol.slice(range,file.size)
            ?: return header("416 Range Not Satisfiable","text/plain",0,"Content-Range: bytes */${file.size}\r\n")
        val bounds = if (range == null) "" else "Content-Range: bytes ${slice.start}-${slice.endExclusive-1}/${file.size}\r\n"
        header(if (range == null) "200 OK" else "206 Partial Content",file.mime,slice.length,"Accept-Ranges: bytes\r\n$bounds")
        if (cmd[0] == "HEAD") return
        file.open(slice.start).use { stream ->
            var remaining = slice.length
            val bytes = ByteArray(128*1024)
            while (remaining > 0 && video.generation == current.generation) {
                val n = stream.read(bytes,0,minOf(remaining,bytes.size.toLong()).toInt())
                if (n <= 0) break
                out.write(bytes,0,n)
                remaining -= n
            }
        }
    }

    override fun close() {
        server.close()
        pool.shutdownNow()
        clients.forEach { runCatching { it.close() } }
        video = Broadcast()
    }
}
