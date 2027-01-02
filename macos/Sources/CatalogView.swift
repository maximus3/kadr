import SwiftUI
import WebKit
import KadrCore

struct Poster:View {
    let url:URL?
    var body:some View {
        Color.clear.aspectRatio(0.69,contentMode:.fit).overlay {
            AsyncImage(url:url){ phase in
                if let image=phase.image { image.resizable().scaledToFill() }
                else { ZStack{panel;Image(systemName:"film").font(.title).foregroundStyle(muted)} }
            }
        }.clipShape(RoundedRectangle(cornerRadius:13))
    }
}
struct CatalogView:View {
    @EnvironmentObject var model:Model
    @State private var term = ""
    @State private var address:URL?
    @State private var catalog:Catalog?
    @State private var message=""
    @State private var busy=false
    @State private var items=[Card]()
    private var input: SearchInput { SearchInput(term, site:model.site.base) }
    var body:some View {
        HStack(spacing:14) {
            HStack{
                Image(systemName:"magnifyingglass").foregroundStyle(muted)
                TextField("Фильмы и сериалы",text:$term).textFieldStyle(.plain).onSubmit{search()}
                if !term.isEmpty {Button{term="";address=nil}label:{Image(systemName:"xmark.circle.fill")}.buttonStyle(.plain)}
            }.padding(12).background(panel,in:Capsule())
            Button("Найти"){search()}.disabled(!input.isTitle)
            Secondary("Сайт и вход","person.circle"){model.web=URL(string:model.site.base)}
        }
        if !input.isTitle {
            HStack(spacing:14) {
                Image(systemName:"link").foregroundStyle(lime)
                switch input {
                case .room(let invitation):
                    if model.host.active {
                        Text("У вас открыта комната. Чтобы присоединиться к другой, сначала закройте свою в разделе «Смотреть вместе».")
                    } else {
                        Text("Это приглашение в «Смотреть вместе». Подключиться к комнате?")
                        Spacer()
                        Primary("Подключиться","person.2.fill") { model.join(invitation) }
                    }
                case .film(let url):
                    Text("Это ссылка на страницу в каталоге.")
                    Spacer()
                    Primary("Открыть карточку","film") { model.film=url }
                case .video(let url):
                    Text("Это прямая ссылка на видео.")
                    Spacer()
                    Primary("Смотреть","play.fill") {
                        model.play(Movie(title:url.deletingPathExtension().lastPathComponent,url:url))
                    }
                case .hint(let text): Text(text)
                case .title: EmptyView()
                }
            }.padding(16).frame(maxWidth:.infinity,alignment:.leading)
                .background(lime.opacity(0.09),in:RoundedRectangle(cornerRadius:14))
        }
        if let catalog,!catalog.folders.isEmpty {
            ScrollView(.horizontal){HStack{ForEach(catalog.folders){folder in Button(folder.title){address=folder.url}}}}
        }
        if !message.isEmpty && input.isTitle {
            HStack{Text(message).foregroundStyle(muted);Button("Обновить"){model.revision+=1}}
        }
        LazyVGrid(columns:[GridItem(.adaptive(minimum:135),spacing:16)],alignment:.leading,spacing:22){
            ForEach(items){card in
                Button{model.film=card.url}label:{
                    VStack(alignment:.leading,spacing:7){
                        Poster(url:card.cover)
                        Text(card.title).font(.headline).lineLimit(1)
                        Text(card.info).foregroundStyle(muted).lineLimit(1).font(.caption)
                    }
                }.buttonStyle(.plain)
            }
        }
        if busy { ProgressView() }
        else if let next=catalog?.next { Button("Показать ещё"){address=next} }
        Color.clear.frame(height:1).task(id:address){await fetch()}
    }
    func search() {
        // Never send a room address or a signed video link as a catalog query.
        guard case .title(let query) = input else { return }
        var url=URLComponents(string:model.site.base+"/search/")!
        url.queryItems=[URLQueryItem(name:"do",value:"search"),URLQueryItem(name:"subaction",value:"search"),URLQueryItem(name:"q",value:query)]
        address=query.isEmpty ? nil : url.url
    }
    func fetch() async {
        let path = model.page == .favorites ? "/favorites/" : model.page == .resume ? "/continue/" : "/"
        let url = address ?? URL(string:model.site.base+path)!
        if address==nil || address != catalog?.next { items=[];catalog=nil }
        message="";busy=true
        do {
            let html = try await model.site.request(url)
            let result = try await Task.detached(priority:.userInitiated) { try Catalog(html,url) }.value
            try Task.checkCancellation()
            catalog=result
            for card in result.cards where !items.contains(where:{$0.url==card.url}) { items.append(card) }
            if items.isEmpty { message=result.login ? "Войдите на сайт, чтобы открыть каталог." : "Ничего не найдено. Проверьте адрес сайта в настройках." }
        } catch { if Task.isCancelled{return};message=error.localizedDescription }
        busy=false
    }
}

struct DetailsView:View {
    let url:URL
    @State private var trail = [URL]()
    var body:some View {
        let current = trail.last ?? url
        FilmPage(canGoBack:!trail.isEmpty,back:{ _ = trail.popLast() },open:{ target in
            guard target.origin == url.origin, target != current else { return }
            if target == url { trail.removeAll() }
            else if let i = trail.firstIndex(of:target) { trail = Array(trail.prefix(i+1)) }
            else { trail.append(target) }
        },url:current).id(current)
    }
}

private struct FilmPage:View {
    let canGoBack:Bool
    let back:()->Void
    let open:(URL)->Void
    @EnvironmentObject var model:Model
    let url:URL
    @State private var film:Film?
    @State private var voice=""
    @State private var list=[Episode]()
    @State private var ep:Episode?
    @State private var sources=[Source]()
    @State private var chosen:URL?
    @State private var errorText=""
    @State private var pick=false
    @State private var selection=Set<Episode>()
    @State private var busy=true
    var voiceItem:Voice? {film?.voices.first{$0.id==voice}}
    var season:[Episode]{list.filter{$0.season==ep?.season}}
    var source:Source?{sources.first{$0.url==chosen}}
    var body:some View {
        VStack {
            HStack{
                if canGoBack { Button(action:back) { Label("Назад",systemImage:"chevron.left") } }
                Button("Закрыть"){model.film=nil}.keyboardShortcut(.cancelAction)
                Spacer()
                Button("На сайте"){model.film=nil;model.web=url}
            }
            ScrollView {
                HStack(alignment:.top,spacing:24){
                    Poster(url:film?.cover).frame(width:210)
                    VStack(alignment:.leading,spacing:15) {
                        if let f=film {
                            Text(f.title).font(.title.bold())
                            if !f.meta.isEmpty { Text(f.meta).foregroundStyle(lime) }
                            if !f.ratings.isEmpty {
                                HStack(spacing:10) {
                                    ForEach(f.ratings,id:\.label) { rating in
                                        VStack(alignment:.leading,spacing:4) {
                                            Text(rating.label).font(.caption).foregroundStyle(muted)
                                            HStack(spacing:5) {
                                                Image(systemName:"star.fill").font(.caption).foregroundStyle(lime)
                                                Text(rating.score).font(.headline.monospacedDigit())
                                                if !rating.votes.isEmpty {
                                                    Text("(" + rating.votes + ")").font(.caption).foregroundStyle(muted)
                                                }
                                            }
                                        }.padding(.horizontal,12).padding(.vertical,8)
                                            .background(panel,in:RoundedRectangle(cornerRadius:12))
                                    }
                                }
                            }
                            Picker("Озвучка",selection:$voice){ForEach(f.voices){v in Text(v.name).tag(v.id)}}
                            if !list.isEmpty {
                                HStack{
                                    Picker("Сезон",selection:Binding(get:{ep?.season ?? 1},set:{ n in ep=list.first{$0.season==n}})){
                                        ForEach(Array(Set(list.map(\.season))).sorted(),id:\.self){s in Text("\(s)").tag(s)}
                                    }
                                    Picker("Серия",selection:$ep){ForEach(season,id:\.self){e in Text("\(e.number)").tag(Optional(e))}}
                                }
                            }
                            if !sources.isEmpty {
                                Picker("Качество",selection:$chosen){ForEach(sources){s in Text(s.quality+(s.url.isPlaylist ? " · HLS":"")).tag(Optional(s.url))}}
                                HStack {
                                    Primary("Смотреть","play.fill"){choose(false)}
                                    Secondary("Скачать","arrow.down"){choose(true)}
                                }
                                if !season.isEmpty {
                                    Button("Скачать сезон или выбрать серии"){
                                        selection=Set(season.filter{e in !model.transfers.files.contains{$0.id==item(e)?.id} && !model.transfers.jobs.contains{$0.id==item(e)?.id}})
                                        pick=true
                                    }
                                }
                            }
                            ForEach(model.transfers.files.filter{$0.page==url || $0.title.normalized==f.title.normalized}){m in
                                Button("На Mac · "+m.name){model.film=nil;model.play(m)}
                            }
                        }
                        if busy {ProgressView()}
                        if !errorText.isEmpty {Text(errorText).foregroundStyle(.orange)}
                    }.frame(maxWidth:.infinity,alignment:.leading)
                }.padding(.top)
                if let f = film { FilmInformation(film:f,open:open).padding(.top,18) }
            }
        }.padding(24)
        .task {
            do {
                let f=try await model.site.film(url)
                try Task.checkCancellation()
                film=f
                let saved=UserDefaults.standard.string(forKey:"voice-"+url.absoluteString)
                voice=f.voices.first{$0.id==saved}?.id ?? f.selected
            } catch {errorText=error.localizedDescription;busy=false}
        }
        .task(id:film == nil ? nil : voice){
            guard let f=film,let v=voiceItem else{return}
            list=[];ep=nil;sources=[];errorText="";busy=true
            do {
                let all=try await model.site.lineup(f,v)
                try Task.checkCancellation()
                list=all
                if f.serial {
                    guard !all.isEmpty else {throw Failure("Серии недоступны.")}
                    ep=all.first{$0==f.current} ?? all.first
                } else {await loadSources(f,v)}
            } catch {if !Task.isCancelled {errorText=error.localizedDescription;busy=false}}
        }
        .task(id:ep){if let f=film,let v=voiceItem, ep != nil {await loadSources(f,v)}}
        .sheet(isPresented:$pick){
            VStack(spacing:18) {
                Text("Сезон \(ep?.season ?? 1)").font(.title2.bold())
                Button(selection.isEmpty ? "Выбрать все":"Снять все"){selection=selection.isEmpty ? Set(season) : []}
                ScrollView {
                    LazyVGrid(columns:[GridItem(.adaptive(minimum:85))]){
                        ForEach(season,id:\.self){e in Toggle("Серия \(e.number)",isOn:Binding(get:{selection.contains(e)},set:{if $0{selection.insert(e)}else{selection.remove(e)}}))}
                    }
                }
                HStack{
                    Button("Отмена"){pick=false}
                    Primary("В очередь · \(selection.count)","arrow.down"){
                        guard let ep else { return }
                        let batch = SeriesKt.selectedEpisodes(available:list.map(\.core),season:String(ep.season),
                                                               selected:Set(selection.map { String($0.number) }))
                        model.transfers.add(batch.compactMap(Episode.init).compactMap { item($0) })
                        pick=false
                        model.film=nil
                        model.page = .library
                    }.disabled(selection.isEmpty)
                }
            }.padding(24).frame(width:490,height:330)
        }
    }
    func loadSources(_ f:Film,_ v:Voice) async {
        sources=[];chosen=nil;busy=true;errorText=""
        do {
            let found=try await model.site.sources(f,v,ep)
            try Task.checkCancellation()
            guard voice==v.id else{return}
            sources=found
            let key=UserDefaults.standard.string(forKey:"quality-"+url.absoluteString)
            chosen=found.first{$0.quality==key}?.url ?? found.first?.url
            if found.isEmpty {errorText="Сайт не передал видео. Попробуйте другую озвучку."}
        } catch {if !Task.isCancelled {errorText=error.localizedDescription}}
        if !Task.isCancelled{busy=false}
    }
    func item(_ e:Episode?) -> Movie? {
        guard let f=film,let v=voiceItem,let s=source else{return nil}
        return Movie(title:f.title,url:e==ep ? s.url : nil,page:url,cover:f.cover,post:f.post,voice:v.id,dub:v.name,quality:s.quality,episode:e,next:e?.following(list))
    }
    func choose(_ download:Bool) {
        guard let m=item(ep) else{return}
        UserDefaults.standard.set(m.voice,forKey:"voice-"+url.absoluteString)
        UserDefaults.standard.set(m.quality,forKey:"quality-"+url.absoluteString)
        model.film=nil
        if download { model.transfers.add([m]);model.page = .library }
        else {model.play(m,sources:sources)}
    }
}

private struct FilmInformation: View {
    let film: Film
    let open: (URL) -> Void
    var body: some View {
        VStack(alignment:.leading,spacing:14) {
            if !film.parts.isEmpty {
                Text("Все части").font(.title2.bold())
                VStack(spacing:1) {
                    ForEach(film.parts,id:\.url) { part in
                        Button {
                            if !part.current, let url = secure(part.url) { open(url) }
                        } label: {
                            HStack(spacing:12) {
                                Group {
                                    if part.current { Image(systemName:"play.fill").accessibilityLabel("Текущая часть") }
                                    else { Text(part.number) }
                                }.frame(width:28).foregroundStyle(part.current ? lime : muted)
                                Text(part.title).fontWeight(part.current ? .bold : .medium)
                                    .multilineTextAlignment(.leading).foregroundStyle(part.current ? lime : .white)
                                Spacer()
                                Text(part.year).foregroundStyle(muted)
                                Text(part.score).monospacedDigit().fontWeight(.bold).frame(width:46)
                                Image(systemName:"chevron.right").foregroundStyle(muted).opacity(part.current ? 0 : 1)
                            }.padding(.horizontal,14).padding(.vertical,11).contentShape(Rectangle())
                        }.buttonStyle(.plain).disabled(part.current)
                            .background(part.current ? lime.opacity(0.1) : panel)
                    }
                }.clipShape(RoundedRectangle(cornerRadius:14))
            }
            if !film.summary.isEmpty {
                Text("Описание").font(.title2.bold())
                Text(film.summary).font(.body).foregroundStyle(.white.opacity(0.86))
                    .lineSpacing(4).fixedSize(horizontal:false,vertical:true).textSelection(.enabled)
            }
            if !film.facts.isEmpty {
                Text(film.serial ? "О сериале" : "О фильме").font(.title2.bold())
                ForEach(film.facts,id:\.label) { fact in
                    HStack(alignment:.top,spacing:18) {
                        Text(fact.label).frame(width:122,alignment:.leading).foregroundStyle(muted)
                        Text(fact.value).fixedSize(horizontal:false,vertical:true).textSelection(.enabled)
                    }
                }
            }
        }.frame(maxWidth:.infinity,alignment:.leading).padding(.bottom)
    }
}

struct Browser:View {
    @EnvironmentObject var model:Model
    let url:URL
    @State private var view=WKWebView()
    @State private var sawLogin=false
    var body:some View {
        VStack {
            HStack {
                Button("Закрыть"){model.web=nil}.keyboardShortcut(.cancelAction)
                Button("Назад"){view.goBack()}
                Text(url.origin)
                Spacer()
                Button("Открыть в Кадре"){
                    guard let page=view.url,page.origin==url.origin else{return}
                    model.web=nil
                    model.film=page
                }
            }.padding(12)
            Web(view:view,url:url)
        }.task{
            while !Task.isCancelled {
                if view.url?.origin == url.origin, !view.isLoading,
                   let state=try? await view.evaluateJavaScript("[(!!document.querySelector('input[name=login_password]')?.getClientRects().length),!!document.querySelector('a[href*=logout],.b-tophead__userprofile,.b-content__inline_item')]") as? [Bool], state.count==2 {
                    if state[0] {sawLogin=true}
                    else if sawLogin && state[1] {model.web=nil;return}
                }
                try? await Task.sleep(for:.milliseconds(800))
            }
        }
    }
}

struct Web:NSViewRepresentable {
    let view:WKWebView,url:URL
    final class Guard:NSObject,WKNavigationDelegate {
        var origin=""
        func webView(_ webView:WKWebView,decidePolicyFor action:WKNavigationAction,decisionHandler:@escaping(WKNavigationActionPolicy)->Void) {
            decisionHandler(action.targetFrame?.isMainFrame == false || action.request.url?.origin==origin ? .allow : .cancel)
        }
    }
    func makeCoordinator()->Guard {Guard()}
    func makeNSView(context:Context)->WKWebView {
        context.coordinator.origin=url.origin
        view.navigationDelegate=context.coordinator
        view.load(URLRequest(url:url))
        return view
    }
    func updateNSView(_ v:WKWebView,context:Context){}
}
