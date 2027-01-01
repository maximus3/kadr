import Foundation

extension String {
    var clean: String { trimmingCharacters(in:.whitespacesAndNewlines) }
    var filled: String? { clean.isEmpty ? nil : clean }
    func match(_ regex: String) -> [String] {
        let text = self as NSString
        guard let found = try? NSRegularExpression(pattern:regex).firstMatch(in:self,range:NSRange(location:0,length:text.length)) else { return [] }
        return (0..<found.numberOfRanges).map { found.range(at:$0).location == NSNotFound ? "" : text.substring(with:found.range(at:$0)) }
    }
    var normalized: String {
        lowercased().replacingOccurrences(of:"ё",with:"е").replacingOccurrences(of:#"[^\p{L}\d]+"#,with:" ",options:.regularExpression).clean
    }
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
        guard all.contains(self), number < Int.max, season < Int.max else { return nil }
        let next = Episode(season:season,number:number+1)
        if all.contains(next) { return next }
        if all.contains(where:{$0.season==season && $0.number>number}) { return nil }
        return all.first { $0.season == season+1 && $0.number==1 }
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
    var subtitle: String { [episode?.label ?? "",dub,quality].filter{!$0.isEmpty}.joined(separator:"  ·  ") }
    var name: String { [title,subtitle].filter{!$0.isEmpty}.joined(separator:" · ") }
    var stored: Movie {
        var item = self
        if page != nil && url?.isFileURL != true { item.url = nil }
        return item
    }
    static func file(_ url: URL) -> Movie {
        let raw = url.deletingPathExtension().lastPathComponent
        let parts = raw.match(#"(?i)^(.*?)[\s._-]*(?:s(\d{1,3})[ ._-]*e(\d{1,4})|(\d{1,3})[xх](\d{1,4})|(\d{1,3})\s*сезон[\s._-]+(\d{1,4})\s*серия|сезон\s*(\d{1,3})[\s._-]+серия\s*(\d{1,4}))(?!\d)(.*)$"#)
        let nums = parts.dropFirst(2).dropLast().compactMap { Int($0) }
        guard nums.count == 2, let title = parts[1].filled else { return Movie(title:raw,url:url) }
        return Movie(title:title,url:url,dub:parts.last!.normalized,episode:Episode(season:nums[0],number:nums[1]))
    }
}

struct Record: Codable, Identifiable {
    var movie: Movie
    var position: Double
    var length: Double
    var done: Bool { length>0 && length-position <= min(60,0.2*length) }
    var id: String { movie.id }
}

func stamp(_ seconds: Double) -> String {
    let n = Int(max(0,seconds))
    return n >= 3600 ? String(format:"%d:%02d:%02d",n/3600,n/60%60,n%60) : String(format:"%02d:%02d",n/60,n%60)
}
