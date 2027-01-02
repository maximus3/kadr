import Foundation
import KadrCore
import Network

// A viewer never supplies a URL. RoomServer resolves this generation's opaque
// path and owns the transfer until the connection or the room closes.
final class StreamTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let connection: NWConnection
    private let streams: RoomStreams
    private let path: String
    private let headers: String
    private let head: Bool
    private var session: URLSession?
    private var pending = Data()
    private var sentHeaders = false
    private var playlist: Bool { path.hasSuffix(".m3u8") }
    private let rewind: RewindCache?
    private var original: URL?
    private var resource: RewindCache.Info?
    private var cursor: Int64 = 0
    private var replayEnd: Int64?
    private var networkEnd: Int64?
    private var retried = false

    init(connection: NWConnection, streams: RoomStreams, path: String, headers: String, head: Bool, rewind: RewindCache? = nil) {
        self.rewind = rewind
        self.connection = connection
        self.streams = streams
        self.path = path
        self.headers = headers
        self.head = head
    }

    func start(url: URL, range: String?, queue: DispatchQueue, config: URLSessionConfiguration) {
        original = url
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 20
        let callbacks = OperationQueue()
        callbacks.maxConcurrentOperationCount = 1
        callbacks.underlyingQueue = queue
        let session = URLSession(configuration:config,delegate:self,delegateQueue:callbacks)
        self.session = session
        if !playlist, let info = rewind?.info[path], let bytes = byteRange(range,size:info.size) {
            resource = info
            cursor = bytes.lowerBound
            replayEnd = bytes.upperBound
            let status = range == nil ? "200 OK" : "206 Partial Content"
            let bounds = range == nil ? "" : "Content-Range: bytes \(cursor)-\(bytes.upperBound-1)/\(info.size)\r\n"
            let header = "HTTP/1.1 \(status)\r\n\(headers)\(bounds)Content-Type: \(info.mime)\r\nAccept-Ranges: bytes\r\nContent-Length: \(bytes.count)\r\n\r\n"
            sentHeaders = true
            if head { finish(Data(header.utf8)); return }
            connection.send(content:Data(header.utf8),completion:.idempotent)
            replay()
            return
        }
        fetch(url,range)
    }

    // Serve a cached prefix immediately, even for "bytes=N-". Only request
    // a hole when AVPlayer actually consumes the bytes leading up to it.
    private func replay() {
        guard session != nil, let rewind, let end = replayEnd, let original,
              resource == rewind.info[path] else { fail(); return }
        guard cursor < end else { finish(Data()); return }
        if let data = rewind.read(path:path,offset:cursor,limit:Int(min(end-cursor,256*1024))) {
            cursor += Int64(data.count)
            connection.send(content:data,completion:.contentProcessed { [weak self] error in
                if error == nil { self?.replay() } else { self?.cancel() }
            })
        } else {
            let limit = rewind.nextCached(path:path,after:cursor,end:end)
            guard limit > cursor else { fail(); return }
            networkEnd = limit
            fetch(original,"bytes=\(cursor)-\(limit-1)")
        }
    }

    private func fetch(_ url: URL, _ range: String?) {
        var request = URLRequest(url:url)
        request.setValue("identity",forHTTPHeaderField:"Accept-Encoding")
        if !playlist {
            request.httpMethod = head ? "HEAD" : "GET"
            if let range {
                guard range.range(of:"^bytes=([0-9]+-[0-9]*|-[0-9]+)$",options:.regularExpression) != nil else {
                    fail(); return
                }
                request.setValue(range,forHTTPHeaderField:"Range")
                request.setValue(resource?.validator,forHTTPHeaderField:"If-Range")
            }
        }
        session?.dataTask(with:request).resume()
    }

    func cancel() {
        session?.invalidateAndCancel()
        session = nil
    }

    private func finish(_ bytes: Data) {
        cancel()
        connection.send(content:bytes, completion:.contentProcessed { [connection] _ in connection.cancel() })
    }

    private func fail() {
        if sentHeaders { cancel(); connection.cancel(); return }
        finish(Data("HTTP/1.1 502 Bad Gateway\r\n\(headers)Content-Length: 0\r\n\r\n".utf8))
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        // The public room never follows redirects. Only the player's private
        // loopback listener may follow an HTTPS CDN redirect.
        completionHandler(rewind != nil && original?.scheme == "https" && request.url?.scheme == "https"
                          && request.url?.user == nil && request.url?.password == nil ? request : nil)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard self.session != nil, let http = response as? HTTPURLResponse, [200,206].contains(http.statusCode)
        else { completionHandler(.cancel); return }
        if playlist { completionHandler(.allow); return }
        let mime = http.mimeType ?? "application/octet-stream"
        guard mime.hasPrefix("video/") || mime.hasPrefix("audio/") ||
                ["application/octet-stream","application/mp4","text/vtt","binary/octet-stream"].contains(mime)
        else { completionHandler(.cancel); return }
        if let rewind {
            if let (bytes,size) = RewindCache.extent(http) {
                let etag = http.value(forHTTPHeaderField:"ETag")
                let info = RewindCache.Info(size:size,mime:mime,
                    validator:etag?.hasPrefix("\"") == true ? etag : http.value(forHTTPHeaderField:"Last-Modified"))
                if let networkEnd {
                    guard resource == info, cursor == bytes.lowerBound, bytes.upperBound <= networkEnd
                    else { completionHandler(.cancel); return }
                    // Some CDNs split one open-ended request into smaller ranges.
                    self.networkEnd = bytes.upperBound
                    completionHandler(.allow)
                    return
                }
                rewind.register(info,for:path)
                resource = info
                cursor = bytes.lowerBound
                if !head {
                    replayEnd = bytes.upperBound
                    networkEnd = bytes.upperBound
                }
            } else if replayEnd != nil { completionHandler(.cancel); return }
        }
        let status = http.statusCode == 206 ? "206 Partial Content" : "200 OK"
        var header = "HTTP/1.1 \(status)\r\n\(headers)Content-Type: \(mime)\r\nAccept-Ranges: bytes\r\n"
        if http.expectedContentLength >= 0 { header += "Content-Length: \(http.expectedContentLength)\r\n" }
        if let value = http.value(forHTTPHeaderField:"Content-Range"),
           value.range(of:"^bytes [0-9]+-[0-9]+/[0-9]+$",options:.regularExpression) != nil {
            header += "Content-Range: \(value)\r\n"
        }
        sentHeaders = true
        connection.send(content:Data((header + "\r\n").utf8),completion:.idempotent)
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard self.session != nil else { return }
        if playlist {
            guard pending.count + data.count <= 1_048_576 else { fail(); return }
            pending.append(data)
        } else if !head {
            if let rewind, let resource, rewind.info[path] == resource {
                rewind.write(data,path:path,offset:cursor)
                cursor += Int64(data.count)
            }
            // Backpressure keeps a slow viewer from buffering a whole movie in RAM.
            dataTask.suspend()
            connection.send(content:data,completion:.contentProcessed { error in
                if error == nil { dataTask.resume() } else { dataTask.cancel() }
            })
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard self.session != nil else { return }
        // Keep AVPlayer's response open across a dropped connection. replay()
        // resumes at the first missing byte and validates the new response.
        if let end = networkEnd, cursor < end, !retried,
           error == nil || (error as? URLError)?.code == .networkConnectionLost ||
                           (error as? URLError)?.code == .timedOut {
            retried = true
            networkEnd = nil
            replay()
            return
        }
        guard error == nil else { fail(); return }
        if playlist {
            guard let text = String(data:pending,encoding:.utf8),
                  let body = streams.playlist(path:path,text:text) else {
                // Preserve AVPlayer's native support for encrypted and
                // cross-origin playlists outside the cache.
                if rewind != nil, let url = original, url.scheme == "https" {
                    finish(Data("HTTP/1.1 302 Found\r\n\(headers)Location: \(url.absoluteString)\r\nContent-Length: 0\r\n\r\n".utf8))
                } else { fail() }
                return
            }
            var response = Data("HTTP/1.1 200 OK\r\n\(headers)Content-Type: application/vnd.apple.mpegurl\r\nContent-Length: \(body.utf8.count)\r\n\r\n".utf8)
            if !head { response.append(contentsOf:body.utf8) }
            finish(response)
        } else if let networkEnd {
            guard cursor == networkEnd else { fail(); return }
            self.networkEnd = nil
            replay()
        } else {
            finish(Data())
        }
    }
}
