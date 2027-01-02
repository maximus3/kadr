import KadrCore
import Foundation
import Network
import CoreMedia
import UniformTypeIdentifiers

struct LAN: Identifiable {
    let name: String
    let ip: String
    var id: String { ip }

    static var available: [LAN] { addresses(online:false) }

    static func addresses(online: Bool) -> [LAN] {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return [] }
        defer { freeifaddrs(list) }
        var result: [LAN] = []
        var cursor = list
        while let p = cursor {
            let item = p.pointee
            cursor = item.ifa_next
            let name = String(cString: item.ifa_name)
            guard (online ? name.hasPrefix("utun") : name.hasPrefix("en")), let addr = item.ifa_addr, addr.pointee.sa_family == AF_INET,
                  item.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
            var buf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &buf, socklen_t(buf.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: buf)
            if online {
                if RoomProtocol.shared.onlineAddress(ip:ip) { result.append(LAN(name:name,ip:ip)) }
                continue
            }
            let octets = ip.split(separator: ".").compactMap { Int($0) }
            guard octets.count == 4, octets[0] == 10 || octets.starts(with: [192,168]) ||
                    (octets[0] == 172 && (16...31).contains(octets[1])) || octets.starts(with: [169,254]) else { continue }
            result.append(LAN(name: name, ip: ip))
        }
        return result.sorted { $0.name < $1.name }
    }
}

func clockTime() -> Double { CMClockGetTime(CMClockGetHostTimeClock()).seconds }

struct Playback {
    var url: URL?
    var title = ""
    var seconds = 0.0
    var rate = 0.0
    var sampled = clockTime()
    var revision = 0
    var preparing = false
    var speed = 1.0
}

// Only single byte ranges are needed by HTML video. End is exclusive.
func byteRange(_ header: String?, size: Int64) -> Range<Int64>? {
    guard let slice = RoomProtocol.shared.slice(header:header,size:size) else { return nil }
    return slice.start..<slice.endExclusive
}

// All mutable state and connection callbacks live on one serial queue.
final class RoomServer: @unchecked Sendable {
    private let queue = DispatchQueue(label: "dev.frame.kadr.room")
    private let token = UUID().uuidString
    private let html: Data
    private var listener: NWListener?
    private var connections = [ObjectIdentifier: NWConnection]()
    private var sending = Set<ObjectIdentifier>()
    private var viewers = [UUID: Double]()
    private var native = [UUID: (time: Double, ready: Int)]()
    private var onReady: ((Int,Int) -> Void)?
    private var timer: DispatchSourceTimer?
    private var video = Playback()
    private var generation = UUID().uuidString

    private let online: Bool
    private var streams: RoomStreams?
    private var transfers = [ObjectIdentifier: StreamTransfer]()

    private let upstream: URLSessionConfiguration
    private let rewind: RewindCache?
    private var roomFile = false

    init(html: Data, online: Bool = false, upstream: URLSessionConfiguration = .ephemeral, rewind: RewindCache? = nil) {
        self.rewind = rewind
        self.upstream = upstream
        self.html = html
        self.online = online
    }

    // A separate loopback-only listener for AVPlayer. Invitations and room
    // state always refer to the original source, never to this endpoint.
    func localURL(for url: URL) async -> URL {
        guard rewind != nil, ["https","http"].contains(url.scheme),
              var components = URLComponents(url:url,resolvingAgainstBaseURL:false) else { return url }
        components.scheme = "https"
        guard let source = components.string else { return url }
        let pair = AsyncStream<URL>.makeStream()
        queue.async { [self] in
            // RoomStreams indexes HTTPS references only. The guest's HTTP
            // transport is restored solely for paths on the invited server.
            roomFile = url.scheme == "http"
            streams = RoomStreams(root:"/\(token)/video/\(generation)",source:source)
        }
        start(ip:"127.0.0.1",status:{ [weak self] result in
            if case .success(let address) = result, let entry = self?.streams?.entry,
               let base = URL(string:address), let local = URL(string:entry,relativeTo:base)?.absoluteURL {
                pair.continuation.yield(local)
            }
            pair.continuation.finish()
        }, count:{ _ in })
        queue.asyncAfter(deadline:.now()+2) { pair.continuation.finish() }
        for await address in pair.stream { return address }
        return url
    }

    func start(ip: String, status: @escaping (Result<String,Error>) -> Void, count: @escaping (Int) -> Void, readiness: @escaping (Int,Int) -> Void = { _,_ in }) {
        precondition(rewind == nil || ip == "127.0.0.1")
        queue.async { self.onReady = readiness }
        queue.async { [self] in
            do {
                let params = NWParameters.tcp
                params.requiredLocalEndpoint = .hostPort(host: .init(ip), port: .any)
                let server = try NWListener(using: params)
                listener = server
                server.newConnectionHandler = { [weak self] c in self?.accept(c) }
                server.stateUpdateHandler = { [weak self, weak server] state in
                    guard let self, self.listener != nil else { return }
                    switch state {
                    case .ready:
                        if let port = server?.port { status(.success("http://\(ip):\(port)/#\(self.token)")) }
                    case .failed(let error), .waiting(let error): status(.failure(error))
                    default: break
                    }
                }
                let clock = DispatchSource.makeTimerSource(queue: queue)
                clock.schedule(deadline: .now(), repeating: 1)
                clock.setEventHandler { [weak self] in
                    guard let self else { return }
                    let now = clockTime()
                    self.native = self.native.filter { now - $0.value.time < 3 }
                    self.viewers = self.viewers.filter { now - $0.value < 5 }
                    count(self.viewers.count)
                }
                clock.resume()
                timer = clock
                server.start(queue: queue)
            } catch { status(.failure(error)) }
        }
    }

    func update(_ next: Playback) {
        queue.async { [self] in
            if video.url != next.url {
                for key in sending { connections[key]?.cancel() }
                generation = UUID().uuidString
                streams = nil
                if online, let url = next.url, url.scheme == "https", url.user == nil, url.password == nil {
                    streams = RoomStreams(root:"/\(token)/video/\(generation)",source:url.absoluteString)
                }
            }
            video = next
        }
    }

    func stop() {
        queue.async { [self] in
            timer?.cancel()
            listener?.cancel()
            listener = nil
            connections.values.forEach { $0.cancel() }
            connections.removeAll()
            transfers.values.forEach { $0.cancel() }
            transfers.removeAll()
            streams = nil
            video = Playback()
        }
    }

    private func accept(_ c: NWConnection) {
        guard listener != nil, connections.count < 48 else { c.cancel(); return }
        let key = ObjectIdentifier(c)
        connections[key] = c
        c.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed, .cancelled:
                self?.connections.removeValue(forKey: key)?.cancel()
                self?.sending.remove(key)
                self?.transfers.removeValue(forKey:key)?.cancel()
            default: break
            }
        }
        c.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 8) { [weak self, weak c] in
            if self?.sending.contains(key) != true { c?.cancel() }
        }
        read(c, Data())
    }

    private func read(_ c: NWConnection, _ input: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, done, error in
            guard let self, let data, error == nil, self.listener != nil else { c.cancel(); return }
            let bytes = input + data
            guard bytes.count <= 16384 else { c.cancel(); return }
            if let end = bytes.range(of: Data("\r\n\r\n".utf8)) {
                self.respond(c, String(decoding: bytes[..<end.lowerBound], as: UTF8.self))
            } else if done { c.cancel() }
            else { self.read(c, bytes) }
        }
    }

    private func respond(_ c: NWConnection, _ request: String) {
        let received = clockTime()
        let lines = request.components(separatedBy: "\r\n")
        let cmd = lines[0].split(separator: " ")
        let head = cmd.first == "HEAD"
        let headers = "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nConnection: close\r\n"
        func reply(_ code: String, _ type: String = "text/plain", _ bytes: Data = Data(), extra: String = "") {
            var out = Data("HTTP/1.1 \(code)\r\n\(headers)\(extra)Content-Type: \(type)\r\nContent-Length: \(bytes.count)\r\n\r\n".utf8)
            if !head { out += bytes }
            c.send(content: out, completion: .contentProcessed { _ in c.cancel() })
        }
        guard cmd.count == 3, head || cmd[0] == "GET" else { reply("405 Method Not Allowed"); return }
        let path = String(cmd[1])
        if rewind == nil && path == "/" { reply("200 OK", "text/html; charset=utf-8", html); return }
        let prefix = "/\(token)/"
        guard path.hasPrefix(prefix) else { reply("404 Not Found"); return }
        let route = String(path.dropFirst(prefix.count))
        if rewind == nil, route.hasPrefix("state/"), let id = UUID(uuidString: String(route.dropFirst(6))) {
            let now = clockTime()
            if viewers.count < 128 || viewers[id] != nil { viewers[id] = now }
            if let header = lines.first(where: { $0.lowercased().hasPrefix("x-kadr-ready:") }),
               let n = Int(header.dropFirst("x-kadr-ready:".count).trimmingCharacters(in: .whitespaces)),
               native.count < 16 || native[id] != nil {
                native[id] = (now, n)
                let revision = video.revision
                onReady?(native.count, native.values.allSatisfy { $0.ready == revision } ? revision : -1)
            }
            var src = ""
            if let url = video.url {
                if url.isFileURL { src = prefix + "video/" + generation }
                else if url.scheme == "https" { src = online ? streams?.entry ?? "" : url.absoluteString }
            }
            let state: [String:Any] = ["src":src, "title":video.title, "rate":video.rate,
                "time":video.seconds + max(0, now - video.sampled) * video.rate,
                "position":video.seconds, "anchor":video.sampled, "revision":video.revision,
                "online":online, "preparing":video.preparing, "speed":video.speed, "received":received, "sent":clockTime()]
            reply("200 OK", "application/json", (try? JSONSerialization.data(withJSONObject: state)) ?? Data())
            return
        }
        let range = lines.first { $0.lowercased().hasPrefix("range:") }?.dropFirst(6).trimmingCharacters(in: .whitespaces)
        if let streams, let raw = streams.lookup(path:path), var target = URLComponents(string:raw) {
            if roomFile { target.scheme = "http" }
            guard let url = target.url else { reply("404 Not Found"); return }
            let key = ObjectIdentifier(c)
            let transfer = StreamTransfer(connection:c,streams:streams,path:path,headers:headers,head:head,rewind:rewind)
            sending.insert(key)
            transfers[key] = transfer
            transfer.start(url:url,range:range,queue:queue,config:upstream)
            return
        }
        guard route == "video/" + generation, let file = video.url, file.isFileURL,
              let handle = try? FileHandle(forReadingFrom: file),
              let length = try? handle.seekToEnd(), length <= Int64.max else { reply("404 Not Found"); return }
        let size = Int64(length)
        guard let bytes = byteRange(range, size: size), (try? handle.seek(toOffset: UInt64(bytes.lowerBound))) != nil else {
            reply("416 Range Not Satisfiable", extra: "Content-Range: bytes */\(size)\r\n")
            return
        }
        let code = range == nil ? "200 OK" : "206 Partial Content"
        let bounds = range == nil ? "" : "Content-Range: bytes \(bytes.lowerBound)-\(bytes.upperBound - 1)/\(size)\r\n"
        let mime = UTType(filenameExtension: file.pathExtension)?.preferredMIMEType ?? "video/mp4"
        let response = "HTTP/1.1 \(code)\r\n\(headers)\(bounds)Accept-Ranges: bytes\r\nContent-Type: \(mime)\r\nContent-Length: \(bytes.count)\r\n\r\n"
        sending.insert(ObjectIdentifier(c))
        c.send(content: Data(response.utf8), completion: .contentProcessed { [weak self] error in
            guard !head, error == nil else { c.cancel(); return }
            self?.pump(c, handle, bytes.count)
        })
    }

    private func pump(_ c: NWConnection, _ file: FileHandle, _ remaining: Int) {
        guard remaining > 0, let data = try? file.read(upToCount: min(remaining, 256 * 1024)), !data.isEmpty else { c.cancel(); return }
        c.send(content: data, completion: .contentProcessed { [weak self] error in
            guard error == nil else { c.cancel(); return }
            self?.pump(c, file, remaining - data.count)
        })
    }
}
