import Foundation
import AVFoundation

struct ClockFilter {
    private var samples = [(delay: Double, offset: Double)]()
    var offset = 0.0
    var roundTrip = 0.0
    var warmed: Bool { samples.count >= 5 }

    // Four timestamps, as in NTP. Prefer short round trips to reduce Wi-Fi queueing bias.
    mutating func record(_ t1: Double, _ t2: Double, _ t3: Double, _ t4: Double) {
        let delay = max(0, (t4 - t1) - (t3 - t2))
        guard delay < 1, t3 >= t2 else { return }
        samples.append((delay, ((t2 - t1) + (t3 - t4)) / 2))
        if samples.count > 40 { samples.removeFirst() }
        let best = samples.sorted { $0.delay < $1.delay }.prefix(5)
        roundTrip = best.first!.delay
        offset = best.map(\.offset).sorted()[best.count / 2]
    }
}

struct Snapshot: Decodable {
    let src, title: String
    let position, rate, speed, anchor, received, sent: Double
    let revision: Int
    let preparing: Bool
}

struct Invite {
    let base: URL
    let state: URL
    let token: String
    init?(_ raw: String, loopback: Bool = false) {
        guard let c = URLComponents(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme == "http", let ip = c.host, c.user == nil, c.password == nil, c.query == nil,
              c.path == "/", let port = c.port, (1...65535).contains(port),
              let token = c.fragment, UUID(uuidString: token) != nil else { return nil }
        let octets = ip.split(separator: ".").compactMap { UInt8($0) }
        guard octets.count == 4, octets.map(String.init).joined(separator: ".") == ip,
              octets.first == 10 || octets.starts(with:[192,168]) || octets.starts(with:[169,254]) ||
              (octets[0] == 172 && (16...31).contains(octets[1])) || (loopback && ip == "127.0.0.1") else { return nil }
        base = URL(string:"http://\(ip):\(port)")!
        self.token = token
        state = base.appending(path:"\(token)/state/\(UUID().uuidString)")
    }

    func media(_ src: String) -> URL? {
        let prefix = "/\(token)/video/"
        if src.hasPrefix(prefix), UUID(uuidString:String(src.dropFirst(prefix.count))) != nil {
            return URL(string:base.absoluteString + src)
        }
        guard let url = URL(string:src), url.scheme == "https", url.user == nil,
              url.password == nil, url.host != nil else { return nil }
        return url
    }
}

func mediaTime(_ seconds: Double) -> CMTime { CMTime(seconds:seconds, preferredTimescale:60000) }

extension AVPlayer {
    var position: Double {
        let value = currentTime().seconds
        return value.isFinite ? max(0, value) : 0
    }
    var length: Double {
        let value = currentItem?.duration.seconds ?? 0
        return value.isFinite ? max(0, value) : 0
    }

    @MainActor func prepare(_ seconds: Double, speed: Double) async throws {
        pause()
        cancelPendingPrerolls()
        guard let item = currentItem else { throw Failure("Нет видео.") }
        item.cancelPendingSeeks()
        item.audioTimePitchAlgorithm = .varispeed
        for _ in 0..<600 {
            if item.status == .failed || status == .failed { break }
            if item.status == .readyToPlay && status == .readyToPlay { break }
            try await Task.sleep(for:.milliseconds(50))
        }
        try Task.checkCancellation()
        guard currentItem === item, item.status == .readyToPlay, status == .readyToPlay else {
            throw Failure("Не удалось открыть видео. Проверьте сеть или выберите другое качество.")
        }
        let ok = await seek(to: mediaTime(seconds), toleranceBefore:.zero, toleranceAfter:.zero)
        try Task.checkCancellation()
        guard ok, currentItem === item else { throw Failure("Нет доступа к этой позиции.") }
        if speed > 0 && rate == 0 && status == .readyToPlay {
            _ = await preroll(atRate:Float(speed))
            try Task.checkCancellation()
        }
    }

    @MainActor func start(at position: Double, rate: Double, clock: Double) {
        automaticallyWaitsToMinimizeStalling = false
        setRate(Float(rate), time:mediaTime(position), atHostTime:mediaTime(clock))
    }
}

struct Failure: LocalizedError {
    var errorDescription: String?
    init(_ text: String) { errorDescription = text }
}

final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor final class Follower: ObservableObject {
    let player = AVPlayer()
    @Published var title = "Совместный просмотр"
    @Published var message = "Сверяем часы…"
    @Published var drift: Int?
    @Published var ping = 0
    @Published var trim = 0.0
    private var filter = ClockFilter()
    private var polling: Task<Void,Never>?
    private var preparation: Task<Void,Never>?
    private var ready = -1
    private var revision = -1
    private var source = ""
    private var running = false
    private var checkAfter = 0.0
    private var bias = 0.0
    private var lastTrim = 0.0
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.connectionProxyDictionary = [:]
        config.timeoutIntervalForRequest = 1.5
        return URLSession(configuration:config, delegate:NoRedirect(), delegateQueue:nil)
    }()

    func connect(_ room: Invite) {
        player.automaticallyWaitsToMinimizeStalling = false
        polling = Task {
            var failures = 0
            while !Task.isCancelled {
                var request = URLRequest(url:room.state)
                request.setValue(String(ready), forHTTPHeaderField:"X-Kadr-Ready")
                let sent = clockTime()
                do {
                    let (data, response) = try await session.data(for:request)
                    let received = clockTime()
                    try Task.checkCancellation()
                    if (response as? HTTPURLResponse)?.statusCode == 404 {
                        stop()
                        message = "Ссылка устарела. Запросите новую у ведущего."
                        return
                    }
                    let state = try JSONDecoder().decode(Snapshot.self, from:data)
                    guard (0...3).contains(state.rate), (0.25...3).contains(state.speed),
                          (0...1e8).contains(state.position), abs(state.anchor-state.sent)<86400 || state.src.isEmpty else {
                        throw Failure("Некорректная позиция.")
                    }
                    failures = 0
                    filter.record(sent, state.received, state.sent, received)
                    ping = Int(filter.roundTrip*1000)
                    if filter.warmed { follow(state, room:room) }
                } catch {
                    if Task.isCancelled { return }
                    failures += 1
                    if failures >= 2 {
                        clear()
                        filter = ClockFilter()
                        message = "Комната закрыта или пропала связь. Подключаемся…"
                    }
                }
                try? await Task.sleep(for:.milliseconds(failures > 1 ? 900 : filter.warmed ? 100 : 30))
            }
        }
    }

    private func follow(_ s: Snapshot, room: Invite) {
        guard !s.src.isEmpty else {
            if !source.isEmpty { clear() }
            message = "Ведущий выбирает видео"
            return
        }
        guard let url = room.media(s.src) else { clear(); message = "Неверный источник"; return }
        let now = clockTime()
        let deadline = s.anchor - filter.offset + trim/1000
        let target = s.position + max(0, now - deadline) * s.rate
        if source != s.src || revision != s.revision {
            preparation?.cancel()
            player.pause()
            if source != s.src { player.replaceCurrentItem(with:AVPlayerItem(url:url)) }
            source = s.src
            title = s.title
            revision = s.revision
            ready = -1
            running = false
            drift = nil
            message = "Готовим видео…"
            preparation = Task {
                do {
                    try await player.prepare(target, speed:s.preparing || s.rate>0 ? s.speed : 0)
                    try Task.checkCancellation()
                    ready = s.revision
                    message = "Ожидаем ведущего"
                } catch {
                    if !Task.isCancelled { message = error.localizedDescription }
                }
            }
            return
        }
        guard ready == s.revision else { return }
        if s.preparing { return }
        if s.rate == 0 {
            player.pause()
            running = false
            message = "Пауза"
            return
        }
        if !running {
            running = true
            lastTrim = trim
            bias = 0
            let start = max(deadline, now + 0.055)
            player.start(at:s.position + (start-deadline)*s.rate,rate:s.rate,clock:start)
            checkAfter = start + 0.45
            message = "Синхронизация"
            return
        }
        guard now >= checkAfter else { return }
        let error = target - player.position
        drift = Int((error * 1000).rounded())
        bias = 0.7*bias + 0.3*error
        message = "Ведущий управляет просмотром"
        if abs(bias) > 0.012 || abs(error) > 0.09 || player.rate == 0 || lastTrim != trim {
            lastTrim = trim
            player.start(at:target + 0.08*s.rate, rate:s.rate, clock:now + 0.08)
            checkAfter = now + 0.6
            bias = 0
        }
    }

    private func clear() {
        preparation?.cancel()
        player.pause()
        player.replaceCurrentItem(with:nil)
        source = ""
        revision = -1
        ready = -1
        running = false
        drift = nil
    }
    func stop() { polling?.cancel(); clear(); session.invalidateAndCancel() }
}
