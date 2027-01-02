import KadrCore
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
    let online: Bool
    init?(_ raw: String, loopback: Bool = false) {
        guard SearchKt.isInvite(raw:raw,allowLoopback:loopback),
              let c = URLComponents(string:raw.trimmingCharacters(in:.whitespacesAndNewlines)),
              let ip = c.host, let port = c.port, let token = c.fragment else { return nil }
        base = URL(string:"http://\(ip):\(port)")!
        self.token = token
        online = RoomProtocol.shared.onlineAddress(ip:ip)
        state = base.appending(path:"\(token)/state/\(UUID().uuidString)")
    }

    func media(_ src: String) -> URL? {
        if RoomProtocol.shared.localVideo(path:src,token:token) {
            return URL(string:base.absoluteString + src)
        }
        guard !online, let url = URL(string:src), url.scheme == "https", url.user == nil,
              url.password == nil, url.host != nil else { return nil }
        return url
    }
}

func mediaTime(_ seconds: Double) -> CMTime { CMTime(seconds:seconds, preferredTimescale:60000) }

enum RewindSettings {
    static let key = "rewindMiB"
    static let initial = Int(RewindLimits.shared.defaultMiB)
    static var selected: Int {
        let value = UserDefaults.standard.object(forKey:key) as? Int ?? initial
        return Int(RewindLimits.shared.option(mib:Int32(clamping:value)).mib)
    }
}

// Keep one cache across every pause, seek and revision for the same movie.
@MainActor final class PlaybackSource {
    private var server: RoomServer?
    private let address: Task<URL,Never>
    private let original: URL

    init(_ url: URL) {
        original = url
        let limit = RewindSettings.selected
        let proxy = url.isFileURL || limit == 0 ? nil :
            RewindCache(capacity:limit).map { RoomServer(html:Data(),rewind:$0) }
        server = proxy
        address = Task { await proxy?.localURL(for:url) ?? url }
    }

    private func item(_ url: URL) -> AVPlayerItem {
        let item = AVPlayerItem(url:url)
        item.audioTimePitchAlgorithm = .varispeed
        item.preferredForwardBufferDuration = 25
        return item
    }

    func prepare(_ player: AVPlayer, at position: Double, speed: Double,
                 install: (AVPlayerItem) -> Void) async throws {
        try Task.checkCancellation()
        if player.currentItem == nil {
            let url = await address.value
            try Task.checkCancellation()
            if url == original { server?.stop(); server = nil }
            install(item(url))
        }
        do {
            try await player.prepare(position,speed:speed)
        } catch {
            try Task.checkCancellation()
            // Some CDNs require AVFoundation's native transport. Retry once
            // without the cache, preserving the original room URL and position.
            guard let direct = directItem() else { throw error }
            install(direct)
            try await player.prepare(position,speed:speed)
        }
    }

    func directItem() -> AVPlayerItem? {
        guard let server else { return nil }
        self.server = nil
        server.stop()
        return item(original)
    }

    deinit { address.cancel(); server?.stop() }
}

// Keep the room paused until the media clock advances again. AVPlayer may
// report a positive rate while waiting for enough data after a seek.
struct StallRecovery {
    enum Action { case playing, waiting, refill, resume, failed }
    private var lastPosition = -1.0
    private var lastMotion = 0.0
    private var since: Double?
    private var nextAttempt = 0.0

    mutating func update(now: Double, position: Double, running: Bool, playable: @autoclosure () -> Bool) -> Action {
        let moved = position != lastPosition
        if moved { lastMotion = now; lastPosition = position }
        if running && (moved || (since == nil && now - lastMotion < 0.65)) {
            since = nil
            return .playing
        }
        guard let since else {
            self.since = now
            nextAttempt = now + 0.25
            return .waiting
        }
        if now - since >= 10 { return .failed }
        guard now >= nextAttempt else { return .waiting }
        nextAttempt = now + 0.8
        return playable() ? .resume : .refill
    }
}

extension AVPlayerItem {
    var bufferedRanges: [Range<Double>] {
        loadedTimeRanges.compactMap {
            let range = $0.timeRangeValue
            let a = range.start.seconds, b = range.end.seconds
            guard a.isFinite, b.isFinite, b > max(0,a) else { return nil }
            return max(0,a)..<b
        }
    }
    var localFile: Bool { (asset as? AVURLAsset)?.url.isFileURL == true }
}

extension AVPlayer {
    @MainActor func recover(_ state: inout StallRecovery, at now: Double, speed: Double) -> StallRecovery.Action {
        let current = position
        let running = timeControlStatus == .playing && rate > 0
        guard let item = currentItem, item.status != .failed else { return .failed }
        let action = state.update(now:now,position:current,running:running,
            playable:item.isPlaybackLikelyToKeepUp || item.isPlaybackBufferFull || item.localFile ||
                item.bufferedRanges.contains { $0.contains(current) && $0.upperBound - current >= 0.35 })
        switch action {
        case .refill:
            if !automaticallyWaitsToMinimizeStalling || rate == 0 {
                automaticallyWaitsToMinimizeStalling = true
                rate = Float(speed)
            }
        case .resume:
            automaticallyWaitsToMinimizeStalling = false
            playImmediately(atRate:Float(speed))
        default: break
        }
        return action
    }

    var position: Double {
        let value = currentTime().seconds
        return value.isFinite ? max(0, value) : 0
    }
    var length: Double {
        let value = currentItem?.duration.seconds ?? 0
        return value.isFinite ? max(0, value) : 0
    }

    @MainActor func prepare(_ seconds: Double, speed: Double) async throws {
        try Task.checkCancellation()
        pause()
        cancelPendingPrerolls()
        guard let item = currentItem else { throw Failure("Нет видео.") }
        item.cancelPendingSeeks()
        for _ in 0..<200 {
            if item.status == .failed || status == .failed { break }
            if item.status == .readyToPlay && status == .readyToPlay { break }
            try await Task.sleep(for:.milliseconds(50))
        }
        try Task.checkCancellation()
        guard currentItem === item, item.status == .readyToPlay, status == .readyToPlay else {
            throw Failure("Не удалось открыть видео. Проверьте сеть или выберите другое качество.")
        }
        // Re-seeking to the frame we just paused on flushes the decoder.
        if abs(position - seconds) >= 0.001 {
            let deadline = Task { @MainActor in
                try await Task.sleep(for:.seconds(8))
                if !Task.isCancelled && currentItem === item { item.cancelPendingSeeks() }
            }
            defer { deadline.cancel() }
            let ok = await seek(to: mediaTime(seconds), toleranceBefore:.zero, toleranceAfter:.zero)
            try Task.checkCancellation()
            guard ok, currentItem === item else { throw Failure("Нет доступа к этой позиции.") }
        }
        if speed > 0 && rate == 0 && status == .readyToPlay {
            let deadline = Task { @MainActor in
                try await Task.sleep(for:.seconds(3))
                if !Task.isCancelled && currentItem === item { cancelPendingPrerolls() }
            }
            defer { deadline.cancel() }
            _ = await preroll(atRate:Float(speed))
            try Task.checkCancellation()
            guard currentItem === item, item.status != .failed else { throw Failure("Не удалось подготовить видео.") }
        }
    }

    // With non-unit rates, AVPlayer's effective start depends on how early
    // setRate is called, even with an explicit host clock. Preroll immediately
    // but give both players the same short scheduling lead.
    @MainActor func startTogether(at position: Double, rate: Double, clock: Double) async throws {
        let wait = clock - clockTime() - 0.05
        if wait > 0 && rate != 1 {
            try await Task.sleep(for:.seconds(wait), tolerance:.milliseconds(1))
        }
        try Task.checkCancellation()
        start(at:position, rate:rate, clock:clock)
    }

    @MainActor func start(at position: Double, rate: Double, clock: Double) {
        automaticallyWaitsToMinimizeStalling = false
        // Exact seeking and preroll already put the player on the requested frame.
        // Preserve the primed audio pipeline when only the start clock changes.
        let itemTime = abs(self.position - position) < 0.001 ? CMTime.invalid : mediaTime(position)
        setRate(Float(rate), time:itemTime, atHostTime:mediaTime(clock))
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
    @Published private(set) var preparing = false
    @Published var drift: Int?
    @Published var ping = 0
    @Published var trim = 0.0
    private var filter = ClockFilter()
    private var polling: Task<Void,Never>?
    private var preparation: Task<Void,Never>?
    private var ready = -1
    private var revision = -1
    private var source = ""
    private var playback: PlaybackSource?
    private var running = false
    private var recovery = StallRecovery()
    private var checkAfter = 0.0
    private var driftFilter = RoomDrift(online:false)
    private var correctionLead = 0.0
    private var lastTrim = 0.0
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.connectionProxyDictionary = [:]
        config.timeoutIntervalForRequest = 1.5
        return URLSession(configuration:config, delegate:NoRedirect(), delegateQueue:nil)
    }()

    func connect(_ room: Invite) {
        driftFilter = RoomDrift(online:room.online)
        player.automaticallyWaitsToMinimizeStalling = false
        polling = Task {
            var lastSuccess = clockTime()
            var disconnected = false
            while !Task.isCancelled {
                if room.online && LAN.addresses(online:true).isEmpty {
                    if !disconnected { clear(); filter = ClockFilter(); disconnected = true }
                    message = "Включите Tailscale для подключения к онлайн-комнате."
                    try? await Task.sleep(for:.seconds(1))
                    continue
                }
                var request = URLRequest(url:room.state)
                if room.online { request.timeoutInterval = 4 }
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
                    lastSuccess = received
                    disconnected = false
                    filter.record(sent, state.received, state.sent, received)
                    ping = Int(filter.roundTrip*1000)
                    if filter.warmed { follow(state, room:room) }
                } catch {
                    if Task.isCancelled { return }
                    driftFilter.reset()
                    if !disconnected && clockTime() - lastSuccess >= 5 {
                        disconnected = true
                        clear()
                        filter = ClockFilter()
                        message = "Комната закрыта или пропала связь. Подключаемся…"
                    }
                }
                try? await Task.sleep(for:.milliseconds(disconnected ? 900 : filter.warmed ? 100 : 30))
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
            if source != s.src {
                player.replaceCurrentItem(with:nil)
                playback = PlaybackSource(url)
            }
            source = s.src
            title = s.title
            revision = s.revision
            ready = -1
            running = false
            drift = nil
            message = "Готовим видео…"
            preparing = true
            preparation = Task {
                defer { if !Task.isCancelled { preparing = false } }
                do {
                    guard let playback else { return }
                    try await playback.prepare(player,at:target,speed:s.preparing || s.rate>0 ? s.speed : 0) {
                        player.replaceCurrentItem(with:$0)
                    }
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
            if running { preparation?.cancel(); player.pause() }
            running = false
            drift = nil
            message = "Пауза"
            return
        }
        if !running {
            running = true
            recovery = StallRecovery()
            driftFilter.reset()
            correctionLead = 0
            lastTrim = trim
            let start = max(deadline, now + 0.055)
            preparation = Task {
                try? await player.startTogether(at:s.position + (start-deadline)*s.rate,rate:s.rate,clock:start)
            }
            checkAfter = start + 0.12
            message = "Синхронизация"
            return
        }
        guard now >= checkAfter else { return }
        switch player.recover(&recovery,at:now,speed:s.rate) {
        case .playing: break
        case .failed:
            player.pause()
            running = false
            ready = -1
            drift = nil
            if let direct = playback?.directItem() {
                player.replaceCurrentItem(with:direct)
                revision = -1
            } else {
                message = "Не удалось продолжить видео. Переподключитесь к комнате."
            }
            return
        default:
            driftFilter.reset()
            message = "Буферизация…"
            drift = nil
            return
        }
        let error = target - player.position
        drift = Int((error * 1000).rounded())
        message = "Ведущий управляет просмотром"
        if driftFilter.confirmed(gap:error,rate:s.rate) || player.rate == 0 || lastTrim != trim {
            lastTrim = trim
            // Rate changes can leave a repeatable audio-pipeline delay. Learn
            // only the persistent residual, never a seek or network outage.
            if !room.online && abs(error) < 0.09 && s.rate != 1 && player.rate > 0 {
                correctionLead = min(0.055, max(-0.055,correctionLead + 0.8*error))
            } else {
                correctionLead = 0
            }
            player.start(at:max(0,target + correctionLead), rate:s.rate, clock:now)
            driftFilter.reset()
            checkAfter = now + 0.6
        }
    }

    private func clear() {
        preparation?.cancel()
        preparing = false
        player.pause()
        player.replaceCurrentItem(with:nil)
        playback = nil
        source = ""
        revision = -1
        ready = -1
        running = false
        drift = nil
    }
    func stop() { polling?.cancel(); clear(); session.invalidateAndCancel() }
}
