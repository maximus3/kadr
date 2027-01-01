import Foundation
import libxml2

private final class Document {
    let doc: htmlDocPtr
    init(_ html: String) throws {
        let options = HTML_PARSE_RECOVER.rawValue | HTML_PARSE_NOERROR.rawValue | HTML_PARSE_NOWARNING.rawValue | HTML_PARSE_NONET.rawValue
        guard let parsed = htmlReadMemory(html,Int32(html.utf8.count),nil,"UTF-8",Int32(options)) else { throw Failure("Пустая страница") }
        doc = parsed
    }
    deinit { xmlFreeDoc(doc) }
    var root: Node { Node(document:self,node:xmlDocGetRootElement(doc)) }
}

private struct Node {
    let document: Document
    let node: xmlNodePtr?
    func all(_ path:String) -> [Node] {
        guard let ctx = xmlXPathNewContext(document.doc) else { return [] }
        defer { xmlXPathFreeContext(ctx) }
        ctx.pointee.node = node
        guard let value = xmlXPathEvalExpression(path,ctx) else { return [] }
        defer { xmlXPathFreeObject(value) }
        guard let set = value.pointee.nodesetval?.pointee, set.nodeNr>0 else { return [] }
        return (0..<Int(set.nodeNr)).map { Node(document:document,node:set.nodeTab[$0]) }
    }
    func first(_ path:String) -> Node? { all(path).first }
    private func string(_ xml: UnsafeMutablePointer<xmlChar>?) -> String {
        guard let xml else { return "" }
        defer { xmlFree(xml) }
        return String(cString:xml).split(whereSeparator:\.isWhitespace).joined(separator:" ")
    }
    var text:String { string(xmlNodeGetContent(node)) }
    subscript(_ name:String) -> String { string(xmlGetProp(node,name)) }
    var active:Bool { self["class"].split(separator:" ").contains("active") }
}

struct Card: Identifiable {
    let title: String, url:URL
    var info = ""
    var cover:URL?
    var id:URL { url }
}
struct Catalog {
    var cards = [Card]()
    var folders = [Card]()
    var next: URL?
    var login: Bool
    init(_ html:String, _ url:URL) throws {
        let doc = try Document(html).root
        login = doc.first("//input[@name='login_password']") != nil
        func link(_ node: Node?) -> URL? {
            guard let u = secure(node?["href"] ?? "",base:url), u.origin == url.origin else { return nil }
            return u
        }
        let saved = doc.all("//*[contains(@class,'b-videosaves__list_item')]")
        let rows = saved.isEmpty ? doc.all("//*[contains(concat(' ',normalize-space(@class),' '),' b-content__inline_item ')]") : saved
        let box = saved.isEmpty ? ".//*[contains(@class,'b-content__inline_item-link')]" : ".//*[contains(@class,'title')]"
        for row in rows {
            guard let a = row.first(box+"//a"), let target = link(a), !a.text.isEmpty, !cards.contains(where:{$0.url==target}) else { continue }
            let image = row.first(".//img")
            let cover = ["data-src","data-original","src"].compactMap{secure(image?[$0] ?? "",base:url)}.first
            let info = row.first(box+"//div | .//small | .//*[@class='info']")?.text ?? ""
            cards.append(Card(title:a.text,url:target,info:info,cover:cover))
        }
        for a in doc.all("//a[contains(@class,'b-favorites_content__cats_list_link')]") {
            if let target = link(a) { folders.append(Card(title:a.first(".//*[@class='name']")?.text ?? a.text,url:target)) }
        }
        next = link(doc.first("//a[@rel='next' or contains(@class,'b-navigation__next')] | //*[contains(@class,'b-navigation__next')]/a | //*[contains(@class,'b-navigation')]/*[@class='current']/following-sibling::*[1][self::a]"))
        if next == url { next = nil }
    }
}

struct Voice: Identifiable {
    let id:String, name:String
    var flags = [String:String]()
}
struct Source: Identifiable {
    let quality:String, url:URL
    var id:URL { url }
    static func parse(_ raw:String) -> [Source] {
        var text = raw.clean.replacingOccurrences(of:"\\/",with:"/")
        if text.hasPrefix("#") {
            text = String(text.dropFirst(2))
            for token in ["$$!!@$$@^!@#$$@", "@@@@@!##!^^^", "####^!!##!@@", "^^^!@##!!##", "$$#!!@#!@##"] {
                text = text.replacingOccurrences(of:"//_//"+Data(token.utf8).base64EncodedString(),with:"")
            }
            guard let decoded = Data(base64Encoded:text) else { return [] }
            text = String(decoding:decoded,as:UTF8.self)
        }
        var result = [Source]()
        for part in text.components(separatedBy:"[") {
            let pair = part.components(separatedBy:"]")
            let label = pair.count>1 ? pair[0].clean : "Авто"
            for rawURL in (pair.last ?? "").components(separatedBy:" or ") {
                let address = rawURL.clean.trimmingCharacters(in:CharacterSet(charactersIn:",")).replacingOccurrences(of:"#EXT-X-STREAM-INF:",with:"")
                if let url = secure(address), !result.contains(where:{$0.url==url}) {
                    result.append(Source(quality:label,url:url))
                }
            }
        }
        return result.sorted {
            let a = Int($0.quality.filter(\.isNumber)) ?? 0, b = Int($1.quality.filter(\.isNumber)) ?? 0
            return a == b ? !$0.url.isPlaylist && $1.url.isPlaylist : a>b
        }
    }
}

struct Film {
    let url:URL, title:String, post:String, summary:String, favs:String, cover:URL?, meta:String
    var voices = [Voice]()
    var selected = ""
    var episodes = [Episode]()
    var current: Episode?
    var serial: Bool
    var sources = [Source]()
    private static func ep(_ row:Node) -> Episode? {
        let season = row["data-season_id"].filled ?? row.first("ancestor::*[starts-with(@id,'simple-episodes-list-')]")?["id"].components(separatedBy:"-").last
        guard let s = Int(season ?? ""), let e = Int(row["data-episode_id"]) else { return nil }
        return Episode(season:s,number:e)
    }
    static func lineup(_ html:String) throws -> [Episode] {
        Array(Set(try Document(html).root.all("//*[@data-episode_id]").compactMap(ep))).sorted()
    }
    init(_ html:String,_ page:URL) throws {
        url = page
        let doc = try Document(html).root
        guard let heading = doc.first("//*[contains(@class,'b-post__title')]//h1 | //h1[@itemprop='name']")?.text ?? doc.first("//meta[@property='og:title']")?["content"] ?? doc.first("//h1")?.text else { throw Failure("Карточка недоступна. Проверьте вход на сайт.") }
        title = heading.replacingOccurrences(of:#"(?i)\s+(смотреть онлайн|на HDrezka|[|–—-] HDrezka).*"#,with:"",options:.regularExpression)
        cover = secure(doc.first("//*[contains(@class,'b-sidecover')]//img")?["src"] ?? doc.first("//meta[@property='og:image']")?["content"] ?? "",base:page)
        summary = doc.first("//*[contains(@class,'b-post__description_text') or @itemprop='description']")?.text ?? doc.first("//meta[@name='description']")?["content"] ?? ""
        meta = doc.all("//*[contains(@class,'b-post__origtitle') or @itemprop='datePublished'] | //span[@class='imdb']/span").map(\.text).joined(separator:"  ·  ")
        favs = doc.first("//*[@id='ctrl_favs' or @name='favs']")?["value"] ?? ""
        let args = html.match(#"initCDN(Series|Movies)Events\s*\(\s*['"]?(\d+)['"]?\s*,\s*['"]?(\d+)['"]?(?:\s*,\s*['"]?(\d+)['"]?\s*,\s*['"]?(\d+))?"#)
        let rows = doc.all("//*[@data-translator_id]")
        post = args.isEmpty ? (rows.first?["data-id"].filled ?? doc.first("//*[@id='post_id' or @name='post_id']")?["value"].filled ?? String(page.lastPathComponent.prefix(while:\.isNumber))) : args[2]
        for row in rows {
            let id = row["data-translator_id"]
            guard Int(id) != nil, !voices.contains(where:{$0.id==id}) else { continue }
            var voice = Voice(id:id,name:row["title"].filled ?? row.text.filled ?? "Озвучка \(id)")
            for flag in ["camrip","ads","director"] { voice.flags["is_"+flag] = row["data-"+flag].filled ?? "0" }
            voices.append(voice)
            if row.active { selected = id }
        }
        if selected.isEmpty && !args.isEmpty { selected = args[3] }
        if voices.isEmpty { voices = [Voice(id:selected,name:"Основная")] }
        if selected.isEmpty { selected = voices[0].id }
        let entries = doc.all("//*[@data-episode_id]")
        episodes = Array(Set(entries.compactMap(Self.ep))).sorted()
        serial = !episodes.isEmpty || args.dropFirst().first == "Series" || ["video.tv_show","video.episode"].contains(doc.first("//meta[@property='og:type']")?["content"] ?? "")
        current = entries.first(where:\.active).flatMap(Self.ep)
        if current == nil, !args.isEmpty, let s = Int(args[4]),let e = Int(args[5]) { current = Episode(season:s,number:e) }
        if let streams = html.match(#"["']streams["']\s*:\s*"([^"]*)""#).dropFirst().first { sources = Source.parse(streams) }
        if sources.isEmpty {
            sources = doc.all("//*[@id='player' or contains(@class,'b-player')]//video//*[@src] | //video[@src]").compactMap {
                guard let url = secure($0["src"],base:page) else {return nil}
                return Source(quality:$0["label"].filled ?? "Авто",url:url)
            }
        }
    }
}
