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

    init(connection: NWConnection, streams: RoomStreams, path: String, headers: String, head: Bool) {
        self.connection = connection
        self.streams = streams
        self.path = path
        self.headers = headers
        self.head = head
    }

    func start(url: URL, range: String?, queue: DispatchQueue, config: URLSessionConfiguration) {
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForRequest = 20
        let callbacks = OperationQueue()
        callbacks.maxConcurrentOperationCount = 1
        callbacks.underlyingQueue = queue
        let session = URLSession(configuration:config,delegate:self,delegateQueue:callbacks)
        self.session = session
        var request = URLRequest(url:url)
        request.setValue("identity",forHTTPHeaderField:"Accept-Encoding")
        if !playlist {
            request.httpMethod = head ? "HEAD" : "GET"
            if let range {
                guard range.range(of:"^bytes=([0-9]+-[0-9]*|-[0-9]+)$",options:.regularExpression) != nil else {
                    fail(); return
                }
                request.setValue(range,forHTTPHeaderField:"Range")
            }
        }
        session.dataTask(with:request).resume()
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
        completionHandler(nil)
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
            // Backpressure keeps a slow viewer from buffering a whole movie in RAM.
            dataTask.suspend()
            connection.send(content:data,completion:.contentProcessed { error in
                if error == nil { dataTask.resume() } else { dataTask.cancel() }
            })
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard self.session != nil else { return }
        guard error == nil else { fail(); return }
        if playlist {
            guard let text = String(data:pending,encoding:.utf8),
                  let body = streams.playlist(path:path,text:text) else { fail(); return }
            var response = Data("HTTP/1.1 200 OK\r\n\(headers)Content-Type: application/vnd.apple.mpegurl\r\nContent-Length: \(body.utf8.count)\r\n\r\n".utf8)
            if !head { response.append(contentsOf:body.utf8) }
            finish(response)
        } else {
            finish(Data())
        }
    }
}
