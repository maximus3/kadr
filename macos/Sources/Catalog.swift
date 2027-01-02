import Foundation
import KadrCore

struct Card: Identifiable {
    let title: String, url: URL
    var info = ""
    var cover: URL?
    var id: URL { url }
}

struct Catalog {
    let cards: [Card], folders: [Card], next: URL?, login: Bool
    init(_ html: String, _ url: URL) throws {
        let listing = try ListingKt.catalogPage(html:html,site:url.origin,url:url.absoluteString)
        func local(_ raw: String) -> URL? {
            guard let target = secure(raw),target.origin == url.origin else { return nil }
            return target
        }
        cards = listing.films.compactMap { item in
            guard let page = local(item.url) else { return nil }
            return Card(title:item.title,url:page,info:item.info,cover:secure(item.cover ?? ""))
        }
        folders = listing.folders.compactMap { folder in
            local(folder.url).map { Card(title:folder.name,url:$0) }
        }
        next = listing.next.flatMap(local)
        login = listing.login
    }
}

struct Voice: Identifiable {
    let core: KadrCore.Voice
    var id: String { core.id }
    var name: String { core.name }
}
struct Source: Identifiable {
    let quality:String, url:URL
    var id:URL { url }
    init?(_ core: KadrCore.Source) {
        guard let address = secure(core.url) else { return nil }
        quality = core.quality
        url = address
    }
    static func parse(_ raw:String) -> [Source] {
        PlayerPageKt.parseSources(raw:raw).compactMap(Source.init)
    }
}

extension Movie {
    // Unlike automatic recovery, an explicit choice may raise the resolution.
    // Prefer a downloaded copy when there are multiple links for one label.
    func qualityMenu(sources: [Source], files: [Movie]) -> [Movie] {
        guard page != nil else { return [] }
        let copies = files.filter { $0.samePlayback(as:self) && $0.url?.isFileURL == true }
        let streams = sources.map { source in
            var movie = self
            movie.url = source.url
            movie.quality = source.quality
            return movie
        }
        var seen = Set<String>()
        return (copies + [self] + streams).filter {
            $0.url != nil && !$0.quality.isEmpty && seen.insert($0.quality).inserted
        }.sorted { $0.quality.localizedStandardCompare($1.quality) == .orderedDescending }
    }

    func playbackOptions(_ sources: [Source]) -> [Movie] {
        guard page != nil, url?.isFileURL != true else { return [self] }
        var options: [Movie] = url == nil ? [] : [self]
        func height(_ label: String) -> Int {
            Int(label.drop(while:{ !$0.isNumber }).prefix(while:{ $0.isNumber })) ?? 0
        }
        let preferred = height(quality)
        let same = sources.filter { $0.quality == quality }
        let lower = sources.filter {
            $0.quality != quality && (preferred == 0 || height($0.quality) <= preferred)
        }.sorted { height($0.quality) > height($1.quality) }
        for source in same + lower {
            guard !options.contains(where:{ $0.url == source.url }) else { continue }
            var option = self
            option.quality = source.quality
            option.url = source.url
            options.append(option)
        }
        return options
    }
}

struct Film {
    let url:URL, title:String, post:String, summary:String, favs:String, cover:URL?, meta:String
    let ratings:[FilmRating], facts:[FilmFact], parts:[FilmPart]
    let voices:[Voice], selected:String, episodes:[Episode], current:Episode?, serial:Bool, sources:[Source]
    static func lineup(_ html:String) throws -> [Episode] {
        try PlayerPageKt.episodesOf(html:html).compactMap(Episode.init).sorted()
    }
    init(_ html:String,_ page:URL) throws {
        let details = try PlayerPageKt.parseDetails(html:html,url:page.absoluteString)
        url = page
        title = details.title
        post = details.id
        summary = details.summary
        favs = details.favs
        cover = secure(details.cover ?? "")
        meta = details.meta
        ratings = details.ratings
        facts = details.facts
        parts = details.parts
        voices = details.voices.map(Voice.init)
        selected = details.voice
        episodes = details.episodes.compactMap(Episode.init).sorted()
        current = details.active.flatMap(Episode.init)
        serial = details.serial
        sources = details.initial.compactMap(Source.init)
    }
}
