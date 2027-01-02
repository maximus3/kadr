import AVFoundation
import Combine

@MainActor final class Host: ObservableObject {
    let player = AVPlayer()
    @Published var link = ""
    @Published var viewers = 0
    @Published var time = 0.0
    @Published var duration = 0.0
    @Published var speed = 1.0
    @Published var playing = false
    @Published var preparing = false
    @Published var buffering = false
    @Published var problem = ""
    @Published var title = ""
    @Published var active = false
    @Published private(set) var online = false
    private var room: RoomServer?
    private var recovery = StallRecovery()
    private var native = 0
    private var acknowledged = -1
    private var revision = 0
    private var url: URL?
    private var playback: PlaybackSource?
    private var preparation: Task<Void,Never>?
    private var timer: AnyCancellable?
    private var timeline = Playback()
    private var end: AnyCancellable?
    var onEnd: (() -> Void)?
    var onFailure: ((Double) -> Bool)?

    init() {
        player.automaticallyWaitsToMinimizeStalling = false
        timer = Timer.publish(every:0.06, on:.main, in:.common).autoconnect().sink { [weak self] _ in self?.tick() }
    }

    func create(ip: String, html: Data, online: Bool = false) {
        closeRoom()
        problem = ""
        self.online = online
        active = true
        let server = RoomServer(html: html, online:online)
        room = server
        server.update(timeline)
        server.start(ip:ip, status:{ [weak self, weak server] result in
            Task { @MainActor in
                guard let self, self.room === server else { return }
                switch result {
                case .success(let url): self.link = url
                case .failure(let error):
                    self.closeRoom()
                    self.problem = "Не удалось создать комнату. " + error.localizedDescription
                }
            }
        }, count:{ [weak self, weak server] count in
            Task { @MainActor in
                guard let self, self.room === server else { return }
                self.viewers = count
                if count == 0 { self.native = 0 }
            }
        }, readiness:{ [weak self, weak server] count, revision in
            Task { @MainActor in
                guard let self, self.room === server else { return }
                self.native = count
                self.acknowledged = revision
            }
        })
    }

    func closeRoom() {
        room?.stop()
        room = nil
        active = false
        online = false
        viewers = 0
        native = 0
        acknowledged = -1
        link = ""
    }

    func open(_ url: URL, title: String, at: Double = 0, play: Bool = true) {
        unload()
        self.title = title
        self.url = url
        playback = PlaybackSource(url)
        command(at,play:play)
    }

    func changeSource(_ url: URL, title: String) {
        // A pending seek already has a destination even if AVPlayer still
        // reports the previous frame. Otherwise sample the live clock.
        let at = playing && !preparing && player.currentItem?.status == .readyToPlay
            ? player.position : time
        open(url,title:title,at:at,play:playing || !problem.isEmpty)
    }

    private func install(_ item: AVPlayerItem) {
        player.replaceCurrentItem(with:item)
        end = NotificationCenter.default.publisher(for:AVPlayerItem.didPlayToEndTimeNotification,object:item)
            .receive(on:DispatchQueue.main).sink { [weak self, weak item] _ in
                guard let self, let item, self.player.currentItem === item else { return }
                self.buffering = false
                self.playing = false
                self.time = self.player.length
                self.broadcast(position:self.time,rate:0)
                self.onEnd?()
            }
    }

    func unload() {
        buffering = false
        preparation?.cancel()
        end = nil
        player.pause()
        player.replaceCurrentItem(with:nil)
        playback = nil
        preparing = false
        playing = false
        url = nil
        title = ""
        time = 0
        duration = 0
        problem = ""
        broadcast(position:0,rate:0)
    }

    func toggle() {
        if !problem.isEmpty, let url {
            open(url,title:title,at:time)
            return
        }
        if playing && !preparing && player.currentItem?.status == .readyToPlay {
            preparation?.cancel()
            player.pause()
            time = player.position
            playing = false
            buffering = false
            revision += 1
            broadcast(position:time,rate:0)
            return
        }
        command(!playing && duration>0 && time >= duration-0.1 ? 0 : time, play:!playing)
    }
    func seek(_ target: Double) { command(target, play:playing) }
    func changeSpeed(_ value: Double) { speed = value; command(time,play:playing) }

    private func broadcast(position: Double, rate: Double, anchor: Double = clockTime()) {
        timeline = Playback(url:url, title:title, seconds:position, rate:rate, sampled:anchor,
                            revision:revision, preparing:preparing, speed:speed)
        room?.update(timeline)
    }

    private func command(_ target: Double, play: Bool) {
        guard url != nil else { return }
        buffering = false
        recovery = StallRecovery()
        preparation?.cancel()
        player.pause()
        revision += 1
        time = max(0, duration > 0 ? min(target,duration) : target)
        playing = play
        preparing = play || player.currentItem == nil
        problem = ""
        broadcast(position:time, rate:0)
        let destination = time
        preparation = Task {
            do {
                guard let playback else { return }
                let prime = native > 0 || viewers > 0
                try await playback.prepare(player,at:destination,speed:play && prime ? speed : 0, install:install)
                try Task.checkCancellation()
                guard play else {
                    if preparing {
                        preparing = false
                        broadcast(position:destination,rate:0)
                    }
                    return
                }
                if native == 0 && viewers == 0 {
                    preparing = false
                    player.automaticallyWaitsToMinimizeStalling = false
                    player.playImmediately(atRate:Float(speed))
                    broadcast(position:destination,rate:speed)
                    return
                }
                // Do not let a disconnected or broken client permanently block the host.
                let timeout = clockTime() + 8
                while native > 0 && acknowledged != revision && clockTime() < timeout {
                    try await Task.sleep(for:.milliseconds(20))
                }
                try Task.checkCancellation()
                let start = clockTime() + (online ? 1.2 : 0.35)
                preparing = false
                broadcast(position:destination,rate:speed,anchor:start)
                try await player.startTogether(at:destination, rate:speed, clock:start)
            } catch {
                if Task.isCancelled { return }
                fail(error.localizedDescription,at:destination)
            }
        }
    }

    private func fail(_ message: String, at position: Double) {
        if onFailure?(position) == true { return }
        player.pause()
        problem = message
        playing = false
        buffering = false
        preparing = false
        time = position
        broadcast(position:position,rate:0)
    }

    private func tick() {
        guard url != nil else { return }
        if player.length != duration { duration = player.length }
        guard !preparing, playing, clockTime() >= timeline.sampled else { return }
        let sampled = clockTime()
        if player.currentItem?.status == .readyToPlay { time = player.position }
        if duration > 0 && duration - time <= 0.1 { return }
        switch player.recover(&recovery,at:sampled,speed:speed) {
        case .playing:
            if buffering { buffering = false }
            broadcast(position:time,rate:speed,anchor:sampled)
        case .failed:
            if let direct = playback?.directItem() {
                install(direct)
                command(time,play:true)
            } else {
                fail("Не удалось продолжить видео. Проверьте соединение или выберите другое качество.",at:time)
            }
        default:
            guard !buffering else { return }
            // Notify guests immediately, even for stalls shorter than a second.
            buffering = true
            broadcast(position:time,rate:0)
        }
    }
}
