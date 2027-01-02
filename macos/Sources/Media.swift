import Foundation
import KadrCore

extension String {
    var clean: String { trimmingCharacters(in:.whitespacesAndNewlines) }
    var filled: String? { clean.isEmpty ? nil : clean }
    var normalized: String { ListingKt.titleKey(value:self) }
}

func secure(_ text: String, base: URL? = nil) -> URL? {
    guard !text.clean.isEmpty, !text.contains("\\"), let url = URL(string:text.clean,relativeTo:base)?.absoluteURL,
          url.scheme == "https", url.host != nil, url.user == nil, url.password == nil else { return nil }
    return url
}

extension URL {
    var origin: String { "\(scheme ?? "")://\(host ?? "")" + (port.map{":\($0)"} ?? "") }
    var isPlaylist: Bool { pathExtension.lowercased() == "m3u8" }
    var videoFile: Bool { ["mp4","m4v","mov","mkv","webm","avi","ts","flv","wmv","3gp"].contains(pathExtension.lowercased()) }
}

struct Episode: Hashable,Codable,Comparable {
    var season: Int
    var number: Int
    var label: String { "Сезон \(season) · Серия \(number)" }
    static func < (a:Self,b:Self) -> Bool { (a.season,a.number) < (b.season,b.number) }
    func following(_ all: [Episode]) -> Episode? {
        core.following(available:all.map(\.core)).flatMap(Episode.init)
    }
}

extension Episode {
    var core: KadrCore.Episode { KadrCore.Episode(season:String(season),number:String(number)) }
    init?(_ item: KadrCore.Episode) {
        guard let s = Int(item.season),let n = Int(item.number) else { return nil }
        self.init(season:s,number:n)
    }
}

struct Movie: Codable, Identifiable {
    var title: String
    var url: URL?
    var page: URL?
    var cover: URL?
    var post = ""
    var voice = ""
    var dub = ""
    var quality = ""
    var episode: Episode?
    var next: Episode?
    var id: String {
        guard let page else { return url?.absoluteString ?? title }
        return [page.absoluteString,voice,quality,episode?.label ?? ""].joined(separator:"|")
    }
    var group: String { page?.absoluteString ?? title.normalized }
    // Downloads are identified by quality, but a viewing position belongs
    // to the same cut of an episode across all its resolutions.
    var playbackID: String {
        guard let page else { return id }
        return SiteMedia(page:page.absoluteString,post:post,voice:voice,episode:episode?.core,
                         next:nil,quality:quality).playbackKey
    }
    func samePlayback(as other: Movie) -> Bool { playbackID == other.playbackID }
    var subtitle: String { [episode?.label ?? "",dub,quality].filter{!$0.isEmpty}.joined(separator:"  ·  ") }
    var name: String { [title,subtitle].filter{!$0.isEmpty}.joined(separator:" · ") }
    var stored: Movie {
        var item = self
        if page != nil && url?.isFileURL != true { item.url = nil }
        return item
    }
    static func file(_ url: URL) -> Movie {
        let raw = url.deletingPathExtension().lastPathComponent
        let info = PlaybackKt.titleInfo(title:raw,ref:nil,seriesName:nil)
        guard let season = info.season, let number = info.number else { return Movie(title:raw,url:url) }
        return Movie(title:info.name,url:url,dub:info.voice,quality:info.quality,
                     episode:Episode(season:season.intValue,number:number.intValue))
    }
}

struct Record: Codable, Identifiable {
    var movie: Movie
    var position: Double
    var length: Double
    var done: Bool { PlaybackKt.nearEnd(position:Int64(position*1000),duration:Int64(length*1000)) }
    var id: String { movie.playbackID }

    static func latest(_ history: [Record]) -> [Record] {
        // History is newest first. Even a rewind or a watched entry wins.
        var seen = Set<String>()
        return history.filter { seen.insert($0.id).inserted }
    }
}

func stamp(_ seconds: Double) -> String {
    let n = Int(max(0,seconds))
    return n >= 3600 ? String(format:"%d:%02d:%02d",n/3600,n/60%60,n%60) : String(format:"%02d:%02d",n/60,n%60)
}
