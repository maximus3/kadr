import Foundation

@main struct CatalogTest {
    static func main() throws {
        let url = URL(string:"https://example.org/series/55-orbit.html")!
        let link = "http://192.168.1.7:54321/#" + UUID().uuidString
        let site = url.origin
        let video = Movie(title:"Фильм",page:url,voice:"7",quality:"1080p",episode:Episode(season:1,number:4))
        let sources = Source.parse("[2160p]https://cdn.example/4k.mp4,[1080p]https://cdn.example/movie.mp4 or https://cdn.example/list.m3u8,[720p]https://cdn.example/720.mp4,[480p]https://cdn.example/480.mp4")
        let candidates = video.playbackOptions(sources)
        precondition(candidates.map(\.quality) == ["1080p","1080p","720p","480p"])
        precondition(candidates[1].playbackOptions(sources).map(\.url) == [candidates[1].url,candidates[0].url,candidates[2].url,candidates[3].url])
        precondition(video.playbackOptions(sources.filter { $0.quality != "1080p" }).first?.quality == "720p")
        precondition(video.samePlayback(as:candidates[2]))
        var other = candidates[2]
        other.voice = "8"
        precondition(!video.samePlayback(as:other))
        other.voice = "7"
        other.episode?.number = 5
        precondition(!video.samePlayback(as:other))
        var copy1080 = candidates[0]
        copy1080.url = URL(fileURLWithPath:"/example/1080.mp4")
        let menu = candidates[2].qualityMenu(sources:sources,files:[copy1080,other])
        precondition(menu.map(\.quality) == ["2160p","1080p","720p","480p"])
        precondition(menu[1].url == copy1080.url && menu[2].url == candidates[2].url)
        precondition(menu[1].id != menu[2].id && menu[1].playbackID == menu[2].playbackID)
        let recent = Record(movie:menu[2],position:42,length:900)
        let older = Record(movie:copy1080,position:172,length:900)
        let separate = Record(movie:other,position:55,length:900)
        precondition(Record.latest([recent,older,separate]).map(\.position) == [42,55])
        precondition(Record.latest([Record(movie:copy1080,position:899,length:900),recent]).first?.done == true)
        print("Playback source order and resume identity passed")
        precondition(SearchInput("  " + link + "\n", site:site) == .room(link))
        for input in ["http://192.168.1.7:54321/", "192.168.1.7:54321/#abc", "Ссылка " + link,
                      "https://other.example/movie.html", "file:///Users/movie.mp4", "example.org/page"] {
            precondition(!SearchInput(input, site:site).isTitle)
        }
        precondition(SearchInput(url.absoluteString, site:site) == .film(url))
        for path in ["video.mp4?token=abc","playlist.m3u8"] {
            let video = URL(string:"https://cdn.example/" + path)!
            precondition(SearchInput(video.absoluteString, site:site) == .video(video))
        }
        precondition(SearchInput("  Орбита 2 ", site:site) == .title("Орбита 2"))
        print("Search input tests passed")
        let f = try Film("""
        <div class=b-post__title><h1>Орбита</h1></div>
        <input id=ctrl_favs value=abc>
        <li class="b-translator__item active" data-translator_id=7 title="Первая"></li>
        <li class=b-translator__item data-translator_id=8 title="Вторая" data-director=1></li>
        <ul id="simple-episodes-list-2">
           <li class=active data-episode_id=3></li><li data-episode_id=4 data-season_id=2></li>
        </ul>
        <script>sof.tv.initCDNSeriesEvents(55,7,2,3,{"streams":"[720p]https://test.org/3.mp4"});</script>
        """,url)
        precondition(f.serial && f.title=="Орбита" && f.voices.count==2 && f.current?.number==3)
        precondition(f.sources.first?.quality=="720p" && f.current?.following(f.episodes)?.number==4)
        let catalog = try Catalog("""
        <a class=b-favorites_content__cats_list_link href="/favorites/3/"><span class=name>Кино</span></a>
        <div class=b-videosaves__list_item><div class=title><a href="/film">Фильм</a><small>7 серия</small></div></div>
        <a rel=next href="/continue/page/2/">→</a>
        """,url)
        precondition(catalog.cards.first?.info=="7 серия" && catalog.folders.first?.title=="Кино" && catalog.next?.path=="/continue/page/2")
        let data = "[480p]https://test.org/v.mp4,[1080p]https://test.org/h.m3u8 or https://test.org/f.mp4,[360p]http://test.org/v.mp4"
        let options = Source.parse("#h"+Data(data.utf8).base64EncodedString())
        precondition(options.count==3 && options.first?.url.lastPathComponent=="f.mp4")
        let local = Movie.file(URL(fileURLWithPath:"Орбита.S01E02.mp4"))
        precondition(local.episode?.number==2 && local.title=="Орбита")
        let movie = try Film("""
        <h1>Орбита</h1>
        <table class=b-post__info><tr><td>Жанр:</td><td>Фантастика</td></tr>
          <tr><td>Рейтинги:</td><td><span class="b-post__info_rates imdb">IMDb: <span>7.8</span> (123)</span></td></tr></table>
        <div class=b-post__description_text>Описание фильма</div>
        <div class=b-post__rating><span class=num>8.75</span> (17546)</div>
        <div class=b-post__partcontent>
          <div class=b-post__partcontent_item data-url="/films/2-next.html">
            <span class=title>Орбита 2</span><span class=year>2025 год</span><span class=rating>6.70</span></div>
          <div class="b-post__partcontent_item current"><span class=title>Орбита</span></div>
        </div>
        """,url)
        precondition(movie.facts.first?.value == "Фантастика" && movie.summary == "Описание фильма")
        precondition(movie.ratings.map { $0.score } == ["8.75","7.8"] && movie.ratings.first?.votes == "17 546")
        precondition(movie.parts.count == 2 && movie.parts.last?.current == true)
        precondition(movie.parts.first?.url == site+"/films/2-next.html" && movie.parts.first?.score == "6.70")
        print("Catalog tests passed")
    }
}
