import Foundation

private final class SlowUpdate: URLProtocol {
    static let chunk = Data(repeating:0x42,count:64 * 1024)
    static let count = 12
    static var size: Int64 { Int64(chunk.count * count) }

    override class func canInit(with request:URLRequest) -> Bool { request.url?.host == "updates.example" }
    override class func canonicalRequest(for request:URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        let headers = url.path == "/known" ? ["Content-Length":String(Self.size)] : [:]
        let reply = HTTPURLResponse(url:url,statusCode:200,httpVersion:"HTTP/1.1",headerFields:headers)!
        client?.urlProtocol(self,didReceive:reply,cacheStoragePolicy:.notAllowed)
        DispatchQueue.global().async { [self] in
            for _ in 0..<Self.count {
                Thread.sleep(forTimeInterval:0.1)
                client?.urlProtocol(self,didLoad:Self.chunk)
            }
            client?.urlProtocolDidFinishLoading(self)
        }
    }
}

@main struct UpdateProgressTest {
    @MainActor static func main() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SlowUpdate.self]
        let session = URLSession(configuration:config)
        defer { session.invalidateAndCancel() }
        for path in ["known","unknown"] {
            var samples = [TransferStats]()
            let url = URL(string:"https://updates.example/" + path)!
            let (file,_) = try await UpdateFiles.download(url,session:session) { bytes,total in
                var next = samples.last ?? TransferStats()
                next.record(bytes,expected:total,now:ProcessInfo.processInfo.systemUptime)
                samples.append(next)
            }
            defer { try? FileManager.default.removeItem(at:file) }
            let actual = try Data(contentsOf:file)
            precondition(actual.count == SlowUpdate.size)
            let partial = samples.filter { $0.received > 0 && $0.received < SlowUpdate.size }
            precondition(partial.count >= 2 && partial.contains { ($0.speed ?? 0) > 0 })
            if path == "known" {
                precondition(partial.allSatisfy { $0.remaining == SlowUpdate.size - $0.received })
                precondition(partial.contains { $0.eta != nil && $0.fraction != nil })
            } else {
                precondition(partial.allSatisfy { $0.remaining == nil && $0.fraction == nil && $0.eta == nil })
            }
            let count = samples.count
            try await Task.sleep(for:.milliseconds(250))
            precondition(samples.count == count)
            print("Download",path,partial.last!.summary(active:true))
        }
    }
}
