import SwiftUI
import KadrCore
import UniformTypeIdentifiers
import Combine

enum Page:String,CaseIterable {
    case home = "Главная", catalog = "Каталог", favorites = "Закладки", resume = "Досмотреть", library = "Загрузки", history = "История", room = "Смотреть вместе", settings = "Настройки"
    var icon:String {
        switch self {
        case .home: "house.fill"
        case .catalog: "square.grid.2x2.fill"
        case .favorites: "bookmark.fill"
        case .resume: "play.rectangle.fill"
        case .library: "arrow.down.circle.fill"
        case .history: "clock.fill"
        case .room: "person.2.fill"
        case .settings: "gearshape.fill"
        }
    }
}

@MainActor final class Model: ObservableObject {
    let host = Host()
    let transfers = Transfers()
    let site = Site.shared
    @Published var guest:Follower?
    @Published var page = Page.home
    @Published var playing: Movie?
    @Published private(set) var qualities = [Movie]()
    @Published var history: [Record] { didSet { save(history,"history") } }
    @Published var error = ""
    @Published var loading = ""
    @Published var direct = false
    @Published var roomSheet = false
    @Published var web:URL?
    @Published var film:URL?
    @Published var revision = 0
    @Published var countdown = 0
    @Published var next: Movie?
    @Published var auto = UserDefaults.standard.object(forKey:"auto") as? Bool ?? true { didSet{UserDefaults.standard.set(auto,forKey:"auto")} }
    private var task:Task<Void,Never>?
    private var timer:AnyCancellable?
    private var ticks = 0
    private var converted:URL?
    private var alternatives = [Movie]()
    private var sources = [Source]()
    private var ended = false

    init() {
        let stored = load([Record].self,"history") ?? []
        history = Record.latest(stored)
        if history.count != stored.count { save(history,"history") }
        host.onEnd = { [weak self] in self?.finish() }
        host.onFailure = { [weak self] position in
            guard let self, let next = self.alternatives.first, let url = next.url else { return false }
            self.alternatives.removeFirst()
            self.playing = next
            self.host.open(url,title:next.name,at:position,play:self.host.playing)
            return true
        }
        timer = Timer.publish(every:1,on:.main,in:.common).autoconnect().sink { [weak self] _ in
            guard let self else { return }
            self.ticks += 1
            if self.ticks%5==0 { self.checkpoint(send:self.ticks%30==0) }
            if self.ticks%60==0 { Task { await self.site.flush() } }
            if self.countdown > 0 && NSApp.isActive {
                self.countdown -= 1
                if self.countdown==0, let item = self.next { self.play(item) }
            }
        }
        Task { await site.flush() }
    }

    func choose(importOnly:Bool = false) {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.movie,.video] + ["mkv","webm","avi","ts"].compactMap{UTType(filenameExtension:$0)}
        panel.allowsMultipleSelection = true
        if panel.runModal() == .OK {
            transfers.addFiles(panel.urls)
            if !importOnly, let url = panel.urls.first { play(transfers.files.first(where:{$0.url==url}) ?? Movie.file(url)) }
        }
    }
    func join(_ text:String) {
        guard let invite = Invite(text) else { error = "Вставьте полную ссылку комнаты, включая часть после #.";return }
        close()
        host.closeRoom()
        let follower = Follower()
        guest = follower
        follower.connect(invite)
    }

    func play(_ movie:Movie, sources:[Source] = []) {
        close()
        roomSheet = false
        let target = transfers.files.first { $0.id == movie.id && FileManager.default.fileExists(atPath:$0.url?.path ?? "") } ?? movie
        let id = movie.playbackID
        let saved = history.first{$0.id == id}
        let at = saved?.done == false ? saved!.position : 0
        task = Task {
            do {
                loading = "Открываем видео…"
                let (item,available) = try await site.playbackInfo(target,sources:sources)
                try Task.checkCancellation()
                var options = item.playbackOptions(available)
                // The old resolution may have disappeared entirely from the
                // catalogue. Allow resume even if only higher qualities remain.
                if options.isEmpty, let lowest = item.qualityMenu(sources:available,files:[]).last {
                    options = lowest.playbackOptions(available)
                }
                guard let resolved = options.first, var url = resolved.url else { throw Failure("Источник недоступен. Выберите другое качество.") }
                if url.isFileURL && !FileManager.default.fileExists(atPath:url.path) { throw Failure("Файл перемещён или удалён.") }
                if ["mkv","webm","avi","flv","wmv","ts"].contains(url.pathExtension.lowercased()) {
                    loading = "Готовим MP4 с помощью FFmpeg…"
                    let output = FileManager.default.temporaryDirectory.appendingPathComponent("Kadr-\(UUID()).mp4")
                    try await transcode(url,to:output)
                    converted = output
                    url = output
                }
                try Task.checkCancellation()
                loading = ""
                playing = resolved
                self.sources = available
                let copies = transfers.files.filter {
                    $0.playbackID == id && FileManager.default.fileExists(atPath:$0.url?.path ?? "")
                }
                qualities = resolved.qualityMenu(sources:available,files:copies)
                alternatives = Array(options.dropFirst().prefix(3))
                ended = false
                host.open(url,title:resolved.name,at:at)
            } catch {
                if !Task.isCancelled { loading = ""; self.error = error.localizedDescription }
            }
        }
    }

    func changeQuality(_ quality: String) {
        guard let current = playing, current.quality != quality, countdown == 0,
              let selected = qualities.first(where:{ $0.quality == quality }), let url = selected.url
        else { return }
        checkpoint(send:false)
        let backups = selected.playbackOptions(sources).dropFirst()
        alternatives = Array((backups.filter { $0.quality == quality } + [current] +
                              backups.filter { $0.quality != quality && $0.url != current.url }).prefix(3))
        if let page = selected.page {
            UserDefaults.standard.set(quality,forKey:"quality-"+page.absoluteString)
        }
        ended = false
        playing = selected
        host.changeSource(url,title:selected.name)
    }

    func checkpoint(send:Bool = true) {
        guard let movie = playing, host.duration>0,host.time>0,!host.preparing,host.problem.isEmpty else { return }
        let record = Record(movie:movie.stored,position:host.time,length:host.duration)
        let id = record.id
        history = [record] + history.filter{$0.id != id}
        if send { Task { await site.enqueue(record) } }
    }
    func following(_ item:Movie) -> Movie? {
        guard let ep = item.episode, ep.number < Int.max else { return nil }
        let wanted = item.next ?? Episode(season:ep.season,number:ep.number+1)
        let copies = transfers.files.filter{$0.group==item.group && $0.episode==wanted && $0.dub==item.dub}
        if let file = copies.first(where:{$0.quality==item.quality}) ?? (copies.count==1 ? copies.first : nil) { return file }
        guard item.page != nil, item.next != nil, item.url?.isFileURL != true else { return nil }
        var copy = item.stored
        copy.episode = wanted
        copy.next = nil
        return copy
    }
    var continuing:[Movie] {
        let points = history.enumerated().map { index, record in
            WatchPoint(index:Int32(index),group:record.movie.group,episode:record.movie.episode?.core,
                       watched:record.done,position:Int64(record.position*1000))
        }
        return PlaybackKt.continueHeads(history:points).compactMap { point in
            let movie = history[Int(point.index)].movie
            return point.watched ? following(movie) : movie
        }
    }
    private func finish() {
        checkpoint()
        ended = true
        guard auto,let movie = playing,let item = following(movie) else {return}
        next = item
        countdown = 10
    }
    func close() {
        task?.cancel()
        alternatives.removeAll()
        sources.removeAll()
        qualities.removeAll()
        guest?.stop()
        guest = nil
        if !ended { checkpoint() }
        host.unload()
        if let converted { try? FileManager.default.removeItem(at:converted);self.converted = nil }
        playing = nil
        countdown = 0
        next = nil
        loading = ""
    }
}
