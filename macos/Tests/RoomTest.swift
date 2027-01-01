import Foundation

private final class StreamFixture: URLProtocol {
    override class func canInit(with request:URLRequest) -> Bool { true }
    override class func canonicalRequest(for request:URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        precondition(url.host == "cdn.example.org" && request.value(forHTTPHeaderField:"Cookie") == nil)
        let hls = url.pathExtension == "m3u8"
        let range = request.value(forHTTPHeaderField:"Range")
        let data = hls ? Data("#EXTM3U\n#EXTINF:2,\npart.ts?private\n#EXT-X-ENDLIST".utf8)
            : Data((range == nil ? "012345" : "234").utf8)
        var headers = ["Content-Type":hls ? "application/vnd.apple.mpegurl" : "video/mp4",
                       "Content-Length":String(data.count)]
        if range != nil {
            precondition(range == "bytes=2-4")
            headers["Content-Range"] = "bytes 2-4/6"
        }
        let response = HTTPURLResponse(url:url,statusCode:range == nil ? 200 : 206,httpVersion:nil,headerFields:headers)!
        client?.urlProtocol(self,didReceive:response,cacheStoragePolicy:.notAllowed)
        client?.urlProtocol(self,didLoad:data)
        client?.urlProtocolDidFinishLoading(self)
    }
}

@main struct RoomTest {
    static func main() async throws {
        precondition(byteRange("bytes=-12", size: 10) == 0..<10)
        precondition(byteRange("bytes=2-10", size: 10) == 2..<10)
        precondition(byteRange("bytes=2-1", size: 10) == nil)
        let server = RoomServer(html: try Data(contentsOf: URL(fileURLWithPath: "../shared/web/Guest.html")))
        let link: String = try await withCheckedThrowingContinuation { continuation in
            server.start(ip: "127.0.0.1", status: { continuation.resume(with: $0) }, count: { _ in })
        }
        let parts = link.split(separator: "#")
        let root = String(parts[0]), base = root + parts[1] + "/"
        func request(_ url: String, _ status: Int = 200, method: String = "GET", bytes: String? = nil) async throws -> Data {
            var req = URLRequest(url: URL(string: url)!, timeoutInterval: 3)
            req.httpMethod = method
            req.setValue(bytes, forHTTPHeaderField: "Range")
            let (data, response) = try await URLSession.shared.data(for: req)
            precondition((response as? HTTPURLResponse)?.statusCode == status)
            return data
        }
        let state = base + "state/" + UUID().uuidString
        func snapshot() async throws -> [String:Any] {
            try JSONSerialization.jsonObject(with: await request(state)) as! [String:Any]
        }
        _ = try await request(root)
        _ = try await request(root+"state",404)
        _ = try await request(state,405,method:"POST")
        let empty = try await snapshot()
        precondition(empty["src"] as? String == "")
        let file = URL(fileURLWithPath: ".build/media.mp4")
        let data = Data((0..<900000).map{UInt8($0 % 251)})
        try data.write(to:file)
        server.update(Playback(url:file, title:"Серия", seconds:21, rate:1.5))
        let playing = try await snapshot()
        precondition(playing["rate"] as? Double == 1.5 && playing["time"] as! Double >= 21)
        let route = playing["src"] as! String
        precondition(!route.contains("media.mp4"))
        let url = String(root.dropLast()) + route
        _ = try await request(url,method:"HEAD")
        let piece = try await request(url,206,bytes:"bytes=17-524300")
        precondition(piece == data[17...524300])
        let tail = try await request(url,206,bytes:"bytes=-7")
        precondition(tail == data.suffix(7))
        let whole = try await request(url)
        precondition(whole == data)
        _ = try await request(url,416,bytes:"bytes=900000-")
        server.update(Playback(url:file,title:"Серия",seconds:3,rate:0))
        let paused = try await snapshot()
        precondition(paused["time"] as? Double == 3)
        server.update(Playback(url:URL(string:"https://example.org/2.mp4")))
        _ = try await request(url,404)
        server.stop()
        try await Task.sleep(for:.milliseconds(100))
        do { _ = try await request(state); fatalError("Room still open") } catch { }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [StreamFixture.self]
        let online = RoomServer(html:Data(),online:true,upstream:config)
        defer { online.stop() }
        let invite: String = try await withCheckedThrowingContinuation { continuation in
            online.start(ip:"127.0.0.1",status:{continuation.resume(with:$0)},count:{_ in})
        }
        let address = invite.components(separatedBy:"/#")
        func asset(_ name:String) async throws -> String {
            online.update(Playback(url:URL(string:"https://cdn.example.org/\(name)?private")))
            let state = try await request("\(address[0])/\(address[1])/state/\(UUID().uuidString)")
            let json = try JSONSerialization.jsonObject(with:state) as! [String:Any]
            let src = json["src"] as! String
            precondition(src.hasPrefix("/\(address[1])/video/") && !src.contains("private"))
            return address[0] + src
        }
        let mp4 = try await asset("film.mp4")
        let bytes = try await request(mp4,206,bytes:"bytes=2-4")
        precondition(bytes == Data("234".utf8))
        let hls = try await asset("media.m3u8")
        _ = try await request(mp4,404)
        let text = String(decoding:try await request(hls),as:UTF8.self)
        precondition(!text.contains("private"))
        let path = text.split(separator:"\n").first { $0.hasPrefix("/") }!
        let segment = try await request(address[0] + path)
        precondition(segment == Data("012345".utf8))
        print("LAN and online room tests passed")
    }
}
