import KadrCore
import WebKit

struct ProgressUpdate: Codable, Equatable {
    let owner: String
    let fields: [String:String]
}

@MainActor final class Site: ObservableObject {
    static let shared = Site()
    @Published var base = UserDefaults.standard.string(forKey:"site") ?? "https://rezka.fi"
    @Published var sync = UserDefaults.standard.object(forKey:"sync") as? Bool ?? true {
        didSet { UserDefaults.standard.set(sync,forKey:"sync"); if !sync { discard() } }
    }
    @Published var pending = load([String:ProgressUpdate].self,"pending") ?? [:] {
        didSet { save(pending,"pending") }
    }
    private var sending = false
    private var epoch = 0
    private let session:URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.timeoutIntervalForRequest = 18
        return URLSession(configuration:config, delegate:NoRedirect(),delegateQueue:nil)
    }()
    func discard() { epoch += 1; pending = [:] }
    func configure(_ text:String) throws {
        guard let url = secure(text.contains("://") ? text : "https://"+text),
              ["","/"].contains(url.path), url.query==nil, url.fragment==nil else { throw Failure("Введите домен или адрес HTTPS без пути.") }
        if url.origin != base {
            discard()
            base = url.origin
            UserDefaults.standard.set(base,forKey:"site")
        }
    }

    var cookies: WKHTTPCookieStore { WKWebsiteDataStore.default().httpCookieStore }
    func siteCookies(_ url: URL) async -> [HTTPCookie] {
        guard let host = url.host, url.origin == base else { return [] }
        return await cookies.allCookies().filter {
            let domain = $0.domain
            return (domain == host || domain.hasPrefix(".") && (host.hasSuffix(domain) || host == String(domain.dropFirst()))) &&
              (url.path.isEmpty ? "/" : url.path).hasPrefix($0.path) && ($0.expiresDate ?? .distantFuture)>Date()
        }
    }
    func logout() async {
        discard()
        await WKWebsiteDataStore.default().removeData(ofTypes:WKWebsiteDataStore.allWebsiteDataTypes(),modifiedSince:.distantPast)
    }
    func request(_ url:URL, fields:[String:String]? = nil, ref:URL? = nil, owner:String? = nil) async throws -> String {
        guard url.origin == base, secure(url.absoluteString) != nil else { throw Failure("Проверьте адрес сайта.") }
        var req = URLRequest(url:url)
        let values = await siteCookies(url)
        if let owner, values.first(where:{$0.name=="dle_user_id"})?.value != owner || !sync { throw Failure("Проверьте аккаунт.") }
        req.allHTTPHeaderFields = HTTPCookie.requestHeaderFields(with:values)
        req.setValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",forHTTPHeaderField:"User-Agent")
        if let fields {
            req.httpMethod = "POST"
            req.setValue(base,forHTTPHeaderField:"Origin")
            req.setValue(ref?.absoluteString ?? base+"/",forHTTPHeaderField:"Referer")
            req.setValue("XMLHttpRequest",forHTTPHeaderField:"X-Requested-With")
            req.setValue("application/x-www-form-urlencoded",forHTTPHeaderField:"Content-Type")
            var query = URLComponents()
            query.queryItems = fields.map { URLQueryItem(name:$0.key,value:$0.value) }
            req.httpBody = query.percentEncodedQuery?.replacingOccurrences(of:"+",with:"%2B").data(using:.utf8)
        }
        let (data,response) = try await session.data(for:req)
        guard url.origin == base, let http = response as? HTTPURLResponse else { throw Failure("Сайт недоступен.") }
        if let headers = http.allHeaderFields as? [String:String] {
            for cookie in HTTPCookie.cookies(withResponseHeaderFields:headers,for:url) { await cookies.setCookie(cookie) }
        }
        if (301...308).contains(http.statusCode), fields == nil, ref == nil,
           let location = http.value(forHTTPHeaderField:"Location"), let target = secure(location,base:url),target.origin == base {
            return try await request(target,ref:url)
        }
        guard (200...299).contains(http.statusCode) else { throw Failure("Сайт ответил HTTP \(http.statusCode). Проверьте адрес или войдите на сайт.") }
        return String(decoding:data.prefix(5_000_000),as:UTF8.self)
    }

    func post(_ path:String, _ fields:[String:String], ref:URL? = nil, owner:String? = nil) async throws -> [String:Any] {
        let url = URL(string:base+"/ajax/"+path+"/?t="+String(Int(Date().timeIntervalSince1970*1000)))!
        let result = try await request(url,fields:fields,ref:ref,owner:owner)
        guard let json = try? JSONSerialization.jsonObject(with:Data(result.utf8)) as? [String:Any],
              json["success"] as? Bool == true || ["1","true"].contains(json["success"] as? String ?? "") else {
            throw Failure("Сайт не подтвердил запрос. Проверьте вход или выберите другую озвучку.")
        }
        return json
    }
    func film(_ url:URL) async throws -> Film {
        let html = try await request(url)
        return try await Task.detached(priority:.userInitiated) { try Film(html,url) }.value
    }
    func choices(_ film:Film,_ voice:Voice,_ ep:Episode?) async throws -> [String:Any] {
        guard film.url.origin == base, Int(film.post) != nil, Int(voice.id) != nil else { throw Failure("Нет данных плеера. Откройте страницу на сайте.") }
        let fields = PlayerPageKt.requestFields(post:film.post,favs:film.favs,serial:film.serial,v:voice.core,ep:ep?.core)
        return try await post("get_cdn_series",fields,ref:film.url)
    }
    func lineup(_ f:Film, _ v:Voice) async throws -> [Episode] {
        guard f.serial else { return [] }
        if f.selected==v.id && !f.episodes.isEmpty { return f.episodes }
        return try Film.lineup(await choices(f,v,nil)["episodes"] as? String ?? "")
    }
    func sources(_ f:Film,_ v:Voice,_ ep:Episode?) async throws -> [Source] {
        if v.id==f.selected && ep==f.current && !f.sources.isEmpty { return f.sources }
        let json = try await choices(f,v,ep)
        return Source.parse((json["url"] as? String)?.filled ?? json["streams"] as? String ?? "")
    }
    func playbackInfo(_ movie:Movie, sources available:[Source] = []) async throws -> (Movie,[Source]) {
        guard movie.url == nil, let page = movie.page else { return (movie,available) }
        let film = try await film(page)
        guard let voice = film.voices.first(where:{$0.id==movie.voice}) else { throw Failure("Озвучка недоступна.") }
        let list = try await lineup(film,voice)
        let all = try await sources(film,voice,movie.episode)
        var copy = movie
        copy.next = movie.episode?.following(list)
        return (copy,all)
    }
    func resolve(_ movie:Movie) async throws -> Movie {
        // A download must still match the quality explicitly queued.
        let (target, sources) = try await playbackInfo(movie)
        guard let exact = target.playbackOptions(sources).first, exact.quality == movie.quality
        else { throw Failure("Качество \(movie.quality) недоступно.") }
        return exact
    }

    func enqueue(_ record:Record) async {
        let movie = record.movie
        let generation = epoch
        guard sync, let page = movie.page, page.origin == base, Int(movie.post) != nil, Int(movie.voice) != nil,
              record.length>0, record.position>0, let owner = await siteCookies(page).first(where:{$0.name=="dle_user_id"})?.value,
              (Int(owner) ?? 0)>0, generation==epoch else { return }
        let ref = SiteMedia(page:page.absoluteString,post:movie.post,voice:movie.voice,
                            episode:movie.episode?.core,next:movie.next?.core,quality:movie.quality)
        guard let fields = PlaybackKt.playbackFields(ref:ref,position:Int64((record.done ? record.length : record.position)*1000),
                                                      duration:Int64(record.length*1000)) else { return }
        // Replace queued updates written under the pre-0.9.5 quality-specific keys too.
        var updates = pending.filter { _, update in
            update.owner != owner || ["post_id","translator_id","season","episode"].contains {
                update.fields[$0] != fields[$0]
            }
        }
        updates[owner+"|"+record.id] = ProgressUpdate(owner:owner,fields:fields)
        pending = updates
        await flush()
    }
    func flush() async {
        guard sync, !sending else { return }
        sending = true
        defer { sending = false }
        for (key,value) in pending {
            guard pending[key] == value, sync else { continue }
            do {
                _ = try await post("send_save",value.fields,owner:value.owner)
                if pending[key] == value { pending.removeValue(forKey:key) }
            } catch { continue }
        }
    }
}

func load<T:Decodable>(_ type:T.Type,_ key:String) -> T? {
    guard let data = UserDefaults.standard.data(forKey:key) else { return nil }
    return try? JSONDecoder().decode(type,from:data)
}
func save<T:Encodable>(_ value:T,_ key:String) { UserDefaults.standard.set(try? JSONEncoder().encode(value),forKey:key) }
