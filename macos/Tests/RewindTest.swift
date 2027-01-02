import Foundation
import AVFoundation

// The media origin is a fixture. Requests from AVPlayer to the local player
// endpoint still use real HTTP and byte ranges, including after disconnection.
private final class FilmOrigin: URLProtocol {
    static let movie = try! Data(contentsOf:URL(fileURLWithPath:".build/rewind.mp4"))
    private static let lock = NSLock()
    private static var ranges = [String]()
    private static var offline = false
    static func disconnect() { lock.withLock { offline = true } }
    static var requests: [String] { lock.withLock { ranges } }
    override class func canInit(with request:URLRequest) -> Bool { true }
    override class func canonicalRequest(for request:URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        let header = request.value(forHTTPHeaderField:"Range")
        let name = url.lastPathComponent
        Self.lock.withLock { Self.ranges.append(name + " " + (header ?? "all")) }
        if Self.lock.withLock({ Self.offline }) {
            client?.urlProtocol(self,didFailWithError:URLError(.notConnectedToInternet))
            return
        }
        let hls = name == "vod.m3u8"
        let bytes = hls ? Data("#EXTM3U\n#EXTINF:3,\npart.ts\n#EXT-X-ENDLIST".utf8) : Self.movie
        let span = byteRange(header,size:Int64(bytes.count))!
        let body = bytes.subdata(in:Int(span.lowerBound)..<Int(span.upperBound))
        var headers = ["Content-Type":hls ? "application/vnd.apple.mpegurl" : "video/mp4",
                       "Content-Length":String(body.count),"Accept-Ranges":"bytes"]
        if header != nil { headers["Content-Range"] = "bytes \(span.lowerBound)-\(span.upperBound-1)/\(bytes.count)" }
        let response = HTTPURLResponse(url:url,statusCode:header == nil ? 200 : 206,httpVersion:nil,headerFields:headers)!
        client?.urlProtocol(self,didReceive:response,cacheStoragePolicy:.notAllowed)
        if name == "interrupted.mp4" && span.lowerBound == 20 {
            // End the response early. An immediate URLProtocol error can
            // discard pending didLoad callbacks before URLSession sees them.
            client?.urlProtocol(self,didLoad:Data(body.prefix(100)))
            client?.urlProtocolDidFinishLoading(self)
            return
        }
        if name == "interrupted.mp4" && span.lowerBound == 500 &&
            Self.requests.filter({ $0 == "interrupted.mp4 bytes=500-699" }).count == 1 {
            client?.urlProtocol(self,didFailWithError:URLError(.networkConnectionLost))
            return
        }
        client?.urlProtocol(self,didLoad:body)
        client?.urlProtocolDidFinishLoading(self)
    }
}

@main struct RewindTest {
    @MainActor static func main() async throws {
        let small = RewindCache(capacity:2,blockSize:4)!
        small.register(.init(size:20,mime:"video/mp4",validator:nil),for:"movie")
        small.write(Data([2,3,4,5,6]),path:"movie",offset:2)
        precondition(small.read(path:"movie",offset:0,limit:8) == nil)
        precondition(small.read(path:"movie",offset:2,limit:8) == Data([2,3]))
        small.write(Data([9,10]),path:"movie",offset:9)
        precondition(small.nextCached(path:"movie",after:4,end:20) == 9)
        precondition(small.read(path:"movie",offset:4,limit:3) == nil)
        precondition(small.read(path:"movie",offset:2,limit:8) == Data([2,3]))

        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FilmOrigin.self]
        let proxy = RoomServer(html:Data(),upstream:config,rewind:RewindCache()!)
        let hls = RoomServer(html:Data(),upstream:config,rewind:RewindCache()!)
        defer { proxy.stop(); hls.stop() }
        func get(_ url: URL,_ range: String? = nil) async throws -> Data {
            var req = URLRequest(url:url,timeoutInterval:5)
            req.setValue(range,forHTTPHeaderField:"Range")
            let (bytes,response) = try await URLSession.shared.data(for:req)
            precondition((response as! HTTPURLResponse).statusCode == (range == nil ? 200 : 206))
            return bytes
        }
        let file = await proxy.localURL(for:URL(string:"https://cdn.example.org/movie.mp4")!)
        precondition(file.host == "127.0.0.1")
        _ = try await get(file,"bytes=0-1")
        _ = try await get(file,"bytes=1000-2999")
        let full = try await get(file,"bytes=0-")
        precondition(full == FilmOrigin.movie)
        precondition(FilmOrigin.requests == ["movie.mp4 bytes=0-1","movie.mp4 bytes=1000-2999",
            "movie.mp4 bytes=2-999","movie.mp4 bytes=3000-\(full.count-1)"])
        let tail = try await get(file,"bytes=-300")
        precondition(tail == full.suffix(300) && FilmOrigin.requests.count == 4)

        let index = await hls.localURL(for:URL(string:"https://cdn.example.org/vod.m3u8")!)
        let playlist = String(decoding:try await get(index),as:UTF8.self)
        let segment = URL(string:String(playlist.split(separator:"\n").first { $0.hasPrefix("/") }!),relativeTo:index)!
        let first = try await get(segment)
        let second = try await get(segment)
        precondition(first == second && FilmOrigin.requests.filter { $0.hasPrefix("part.ts") }.count == 1)
        print("MP4 gaps, eviction, repeated HLS segment and suffix ranges passed")

        let interrupted = RoomServer(html:Data(),upstream:config,rewind:RewindCache()!)
        defer { interrupted.stop() }
        let broken = await interrupted.localURL(for:URL(string:"https://cdn.example.org/interrupted.mp4")!)
        let recovered = try await get(broken,"bytes=20-499")
        precondition(recovered == full.subdata(in:20..<500))
        precondition(FilmOrigin.requests.suffix(2) == ["interrupted.mp4 bytes=20-499","interrupted.mp4 bytes=120-499"])
        let retried = try await get(broken,"bytes=500-699")
        precondition(retried == full.subdata(in:500..<700))
        precondition(FilmOrigin.requests.suffix(2) == Array(repeating:"interrupted.mp4 bytes=500-699",count:2))
        print("Interrupted range continued at the first missing byte")

        let count = FilmOrigin.requests.count
        FilmOrigin.disconnect()
        let player = AVPlayer(url:file)
        player.isMuted = true
        player.automaticallyWaitsToMinimizeStalling = false
        let output = AVPlayerItemVideoOutput(pixelBufferAttributes:nil)
        player.currentItem!.add(output)
        for seconds in [145.0,135.0,15.0,15.0] {
            player.pause()
            let start = clockTime()
            try await player.prepare(seconds,speed:0)
            player.playImmediately(atRate:1)
            var seen = 0
            var frame = CMTime.invalid
            var last = -1.0
            for _ in 0..<120 {
                try await Task.sleep(for:.milliseconds(25))
                if output.copyPixelBuffer(forItemTime:player.currentTime(),itemTimeForDisplay:&frame) != nil,
                   frame.seconds >= seconds-0.1, frame.seconds > last {
                    seen += 1
                    last = frame.seconds
                }
                if seen == 4 { break }
            }
            precondition(seen == 4 && FilmOrigin.requests.count == count)
            print("Decoded 4 new frames from disk at",seconds,"in",Int((clockTime()-start)*1000),"ms without network")
        }
        player.pause()
        player.replaceCurrentItem(with:nil)
    }
}
