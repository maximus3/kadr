import SwiftUI
import AVFoundation
import SystemConfiguration

struct Surface:NSViewRepresentable {
    let player:AVPlayer
    // AVPlayerView can draw a second spinner even with its controls hidden.
    // Render only the movie here. Cinema owns the loading UI and controls.
    func makeNSView(context:Context) -> NSView {
        let view = NSView()
        view.layer = AVPlayerLayer(player:player)
        view.wantsLayer = true
        return view
    }
    func updateNSView(_ view:NSView,context:Context) {
        if let layer = view.layer as? AVPlayerLayer, layer.player !== player { layer.player = player }
    }
}

private struct PlaybackLoading: View {
    let message: String
    var body: some View {
        VStack(spacing:14) {
            ProgressView()
            Text(message)
        }.padding(20).background(.black.opacity(0.65),in:RoundedRectangle(cornerRadius:16))
            .allowsHitTesting(false)
    }
}

struct Tracks: View {
    let player:AVPlayer
    @State private var audio:AVMediaSelectionGroup?
    @State private var subtitles:AVMediaSelectionGroup?
    var body:some View {
        Menu {
            if let audio { options(audio) }
            if let subtitles {
                Divider()
                Button("Без субтитров") { player.currentItem?.select(nil,in:subtitles) }
                options(subtitles)
            }
        } label: { Image(systemName:"captions.bubble") }
        .menuStyle(.borderlessButton).frame(width:38)
        .disabled(audio==nil && subtitles==nil)
        .task(id:player.currentItem) {
            let asset = player.currentItem?.asset
            audio = try? await asset?.loadMediaSelectionGroup(for:.audible)
            subtitles = try? await asset?.loadMediaSelectionGroup(for:.legible)
        }
    }
    func options(_ group:AVMediaSelectionGroup) -> some View {
        ForEach(group.options,id:\.self) { opt in Button(opt.displayName) { player.currentItem?.select(opt,in:group) } }
    }
}

// Keep loaded ranges on a separate line so seeking backwards never hides
// a gap underneath the played portion. A disk cache alone doesn't guarantee
// that a time range is playable, so only show ranges reported by AVPlayer.
struct PlaybackBar: View {
    let position: Double
    let duration: Double
    let ranges: [Range<Double>]
    let local: Bool
    @Binding var drag: Double?
    let seek: ((Double) -> Void)?
    @State private var hover: Double?
    private let loaded = Color(red:0.38,green:0.83,blue:1)

    var body: some View {
        GeometryReader { geometry in
            let width = max(1,geometry.size.width - 14)
            let total = max(0.001,duration)
            let fraction = min(1,max(0,(drag ?? position)/total))
            let spans = local ? [0.0..<total] : ranges
            ZStack(alignment:.leading) {
                Capsule().fill(.white.opacity(0.28)).frame(height:4)
                Capsule().fill(lime).frame(width:width*fraction,height:4)
                ForEach(spans.indices,id:\.self) { i in
                    let start = min(total,max(0,spans[i].lowerBound))
                    let end = min(total,spans[i].upperBound)
                    if end > start {
                        Rectangle().fill(loaded)
                            .frame(width:max(1,width*(end-start)/total),height:3)
                            .offset(x:width*start/total,y:6)
                    }
                }
                Circle().fill(lime).frame(width:14,height:14).offset(x:width*fraction-7)
                if let point = drag ?? hover {
                    let buffered = spans.contains { $0.contains(point) }
                    let x = width*point/total
                    Rectangle().fill(.white).frame(width:1,height:18).offset(x:x)
                    HStack(spacing:7) {
                        Text(stamp(point)).monospacedDigit()
                        Circle().fill(buffered || local ? loaded : Color.gray).frame(width:7,height:7)
                        Text(local ? "На Mac" : buffered ? "В буфере" : "Вне буфера")
                    }.font(.system(size:13,weight:.medium)).foregroundStyle(.white)
                        .padding(.horizontal,12).padding(.vertical,7)
                        .background(.black.opacity(0.9),in:Capsule())
                        .frame(width:184).offset(x:min(max(x-92,0),max(0,width-184)),y:-32)
                }
            }
            .frame(width:width,height:geometry.size.height,alignment:.leading).padding(.horizontal,7)
            .contentShape(Rectangle())
            .onContinuousHover { phase in
                if case .active(let p) = phase { hover = min(1,max(0,(p.x-7)/width))*total }
                else { hover = nil }
            }
            .gesture(DragGesture(minimumDistance:0)
                .onChanged { value in
                    guard seek != nil else { return }
                    drag = min(1,max(0,(value.location.x-7)/width))*total
                }
                .onEnded { _ in
                    if let target = drag { drag = nil; seek?(target) }
                })
        }
        .frame(height:24)
        .accessibilityElement(children:.ignore)
        .accessibilityLabel("Позиция просмотра")
        .accessibilityValue("\(stamp(position)) из \(stamp(duration))")
        .accessibilityAdjustableAction { direction in
            seek?(min(duration,max(0,position + (direction == .increment ? 10 : -10))))
        }
    }
}

struct Cinema: View {
    @EnvironmentObject var model:Model
    @ObservedObject var host:Host
    var guest:Follower?
    @State private var drag:Double?
    @State private var volume = 1.0
    @StateObject private var idle = PlaybackIdle()
    @State private var running = false
    @State private var trim = false
    @State private var menuOpen = false
    var player:AVPlayer { guest?.player ?? host.player }
    var autoHide: Bool {
        running && drag == nil && !trim && !menuOpen && !model.roomSheet && !model.direct &&
        model.countdown == 0 && host.problem.isEmpty
    }
    func show() { idle.reveal(autoHide:autoHide) }
    private var progress: some View {
        let seek: ((Double) -> Void)? = guest == nil ? { host.seek($0) } : nil
        return TimelineView(.periodic(from:.now,by:0.25)) { _ in
            if let item = player.currentItem, player.length > 0 {
                let position = guest == nil ? host.time : player.position
                PlaybackBar(position:position,duration:player.length,ranges:item.bufferedRanges,
                            local:item.localFile,drag:$drag,seek:seek)
            }
        }
    }
    var body:some View {
        ZStack {
            Color.black
            Surface(player:player).allowsHitTesting(false)
            Color.clear.contentShape(Rectangle()).onTapGesture(count:2) { NSApp.keyWindow?.toggleFullScreen(nil) }
                .onTapGesture { if guest==nil { host.toggle() }; show() }
            if let guest {
                GuestStatus(guest:guest,hidden:idle.hidden)
            } else if !host.problem.isEmpty {
                VStack(spacing:12) {
                    Text(host.problem)
                    Primary("Повторить","arrow.clockwise") { host.toggle() }
                }.padding().background(.black.opacity(0.7))
            } else if host.preparing {
                PlaybackLoading(message:host.active ? "Готовим совместный старт…" : "Загрузка…")
            } else if host.buffering {
                PlaybackLoading(message:"Буферизация…")
            }
            if let next = model.next,model.countdown>0 {
                VStack(spacing:18) {
                    Text("Далее через \(model.countdown) с").foregroundStyle(lime)
                    Text(next.name).font(.title2.bold())
                    HStack {
                        Button("Отмена"){model.countdown = 0}
                        Primary("Смотреть сейчас","play.fill"){model.play(next)}
                    }
                }.padding(32).background(panel,in:RoundedRectangle(cornerRadius:20))
            }
            VStack(spacing:0) {
                HStack(spacing:18) {
                    Button { model.close() } label:{ Label(guest == nil ? "Назад" : "Выйти",systemImage:"chevron.left") }
                    Text(guest?.title ?? host.title).font(.headline).lineLimit(1)
                    Spacer()
                    if guest==nil {
                        if model.qualities.count > 1, let quality = model.playing?.quality {
                            Menu {
                                Picker("Качество",selection:Binding(get:{ quality },set:model.changeQuality)) {
                                    ForEach(model.qualities,id:\.quality) { option in
                                        Text(option.quality + (option.url?.isFileURL == true ? " · На Mac" : ""))
                                            .tag(option.quality)
                                    }
                                }.pickerStyle(.inline)
                            } label: {
                                Label(quality,systemImage:"rectangle.on.rectangle")
                            }.menuStyle(.borderlessButton).fixedSize().help("Качество видео")
                                .disabled(model.countdown > 0)
                        }
                        Button { model.roomSheet = true } label:{
                            Label(host.active ? "В комнате · \(host.viewers)" : "Смотреть вместе",systemImage:"person.2.fill").foregroundStyle(lime)
                        }
                    }
                }.padding(24).background(LinearGradient(colors:[.black.opacity(0.9),.clear],startPoint:.top,endPoint:.bottom))
                Spacer()
                VStack(spacing:14) {
                    if !idle.hidden { progress }
                    HStack(spacing:18) {
                        if let guest {
                            Button { trim.toggle() } label:{ Label("Задержка",systemImage:"slider.horizontal.3") }
                                .popover(isPresented:$trim){ Calibration(guest:guest) }
                        } else {
                            Button {host.seek(host.time-10)} label:{Image(systemName:"gobackward.10")}.keyboardShortcut(.leftArrow,modifiers:[])
                            Button {host.toggle();show()} label:{Image(systemName:host.playing ? "pause.fill":"play.fill").font(.title2)}.keyboardShortcut(.space,modifiers:[])
                            Button {host.seek(host.time+10)} label:{Image(systemName:"goforward.10")}.keyboardShortcut(.rightArrow,modifiers:[])
                            Text("\(stamp(drag ?? host.time))   /   \(stamp(host.duration))").monospacedDigit()
                        }
                        Spacer()
                        if guest==nil {
                            Menu(String(format:"%g×",host.speed)) {
                                ForEach([0.5,0.75,1,1.25,1.5,1.75,2],id:\.self) { n in
                                    Button(String(format:"%g×",n)){host.changeSpeed(n)}
                                }
                            }.menuStyle(.borderlessButton).frame(width:64)
                        }
                        Tracks(player:player)
                        Button { volume = volume>0 ? 0 : 1 } label:{Image(systemName:volume>0 ? "speaker.wave.2.fill":"speaker.slash.fill")}
                        Slider(value:$volume,in:0...1).frame(width:96).onChange(of:volume){ _,v in player.volume=Float(v) }
                        Button { NSApp.keyWindow?.toggleFullScreen(nil) } label:{Image(systemName:"arrow.up.left.and.arrow.down.right")}
                            .keyboardShortcut("f",modifiers:[])
                    }
                }.padding(24).background(LinearGradient(colors:[.clear,.black.opacity(0.94)],startPoint:.top,endPoint:.bottom))
            }.opacity(idle.hidden ? 0 : 1).allowsHitTesting(!idle.hidden)
        }.buttonStyle(.plain).font(.system(size:16,weight:.medium))
        .onContinuousHover { _ in show() }
        .onAppear { volume = Double(player.volume); show() }
        .onReceive(player.publisher(for:\.timeControlStatus).receive(on:RunLoop.main)) { status in
            running = status == .playing
        }
        .onChange(of:autoHide) { _,_ in show() }
        .onReceive(NotificationCenter.default.publisher(for:NSMenu.didBeginTrackingNotification)) { _ in menuOpen = true }
        .onReceive(NotificationCenter.default.publisher(for:NSMenu.didEndTrackingNotification)) { _ in menuOpen = false }
        .onReceive(NotificationCenter.default.publisher(for:NSWindow.didResignKeyNotification)) { _ in
            idle.reveal(autoHide:false)
        }
        .onReceive(NotificationCenter.default.publisher(for:NSWindow.didBecomeKeyNotification)) { _ in show() }
        .onDisappear { idle.reveal(autoHide:false) }
        .onExitCommand { if model.countdown>0 {model.countdown=0} else {model.close()} }
    }
}

struct GuestStatus:View {
    @ObservedObject var guest:Follower
    let hidden:Bool
    var body:some View {
        if guest.preparing {
            PlaybackLoading(message:guest.message)
        } else if guest.drift == nil {
            Text(guest.message).font(.title3).padding().background(.black.opacity(0.7),in:Capsule())
        } else if !hidden {
            VStack {
                Text("Разница позиций \(guest.drift ?? 0) мс   ·   Сеть \(guest.ping) мс").monospacedDigit()
                    .padding(10).background(.black.opacity(0.7),in:Capsule())
                Spacer()
            }.padding(.top,68)
        }
    }
}
struct Calibration:View {
    @ObservedObject var guest:Follower
    var body:some View {
        VStack(alignment:.leading,spacing:14) {
            Text("Поправка на этом Mac").font(.headline)
            Text("Если здесь звук слышен раньше, увеличьте задержку. Поправка сдвигает и картинку, и звук.").foregroundStyle(muted).fixedSize(horizontal:false,vertical:true)
            HStack {
                Button("−"){guest.trim=max(-300,guest.trim-1)}
                Slider(value:$guest.trim,in:-300...300,step:1)
                Button("+"){guest.trim=min(300,guest.trim+1)}
                Text("\(Int(guest.trim)) мс").monospacedDigit()
            }
            Button("Сбросить"){guest.trim=0}
        }.frame(width:340).padding(20)
    }
}

struct RoomPanel:View {
    @EnvironmentObject var model:Model
    @ObservedObject var host:Host
    @State private var interfaces = LAN.available
    @State private var online = false
    @State private var ip = ""
    @State private var input = ""
    @State private var check = ""
    @State private var copied = false
    private var browserLink: String? {
        guard !host.online, var url = URLComponents(string:host.link), url.port != nil,
              let name = SCDynamicStoreCopyLocalHostName(nil) as String? else { return nil }
        url.host = name + ".local"
        return url.string
    }
    private func checkPage() async {
        guard var target = URLComponents(string:host.link), target.port != nil else { check = ""; return }
        target.fragment = nil
        guard let url = target.url else { return }
        check = "Проверяем страницу комнаты…"
        let config = URLSessionConfiguration.ephemeral
        config.connectionProxyDictionary = [:]
        config.timeoutIntervalForRequest = 3
        let session = URLSession(configuration:config)
        defer { session.invalidateAndCancel() }
        let result = try? await session.data(from:url)
        guard !Task.isCancelled else { return }
        if let (bytes,response) = result, (response as? HTTPURLResponse)?.statusCode == 200,
           String(decoding:bytes,as:UTF8.self).contains("Кадр") {
            check = "Страница комнаты открывается на этом Mac."
        } else {
            check = "Страница недоступна на этом Mac. Проверьте выбранную сеть и пересоздайте комнату."
        }
    }
    @State private var issue = ""
    var body:some View {
        VStack(alignment:.leading,spacing:18) {
            HStack {
                Image(systemName:"person.2.fill").foregroundStyle(lime)
                Text("Совместный просмотр").font(.title.bold())
                Spacer()
                if model.roomSheet { Button("Готово"){model.roomSheet=false} }
            }
            if host.active {
                Text("\(host.online ? "Онлайн" : "Локально")  ·  Вы ведущий  ·  Гостей в комнате  \(host.viewers)").foregroundStyle(lime)
                Text("Вставьте ссылку в «Смотреть вместе» на Mac, Android или ТВ либо откройте в браузере.")
                Text(host.link.isEmpty ? "Открываем комнату…" : host.link).font(.system(.body,design:.monospaced)).textSelection(.enabled).padding().background(ink,in:RoundedRectangle(cornerRadius:10))
                HStack {
                    Primary(copied ? "Скопировано" : "Скопировать ссылку",copied ? "checkmark":"doc.on.doc"){
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(host.link,forType:.string)
                        copied = true
                    }.disabled(host.link.isEmpty)
                    Button("Закрыть комнату"){host.closeRoom();copied=false}
                }
                Text(check).font(.callout).foregroundStyle(muted).task(id:host.link) { await checkPage() }
                DisclosureGroup("Если ссылка не открывается в браузере") {
                    VStack(alignment:.leading,spacing:8) {
                        Text(host.online ? "Подключите оба устройства к Tailscale и разрешите гостю доступ к устройству ведущего. Вставьте полную ссылку, включая код после #." : "На втором устройстве вставьте полный адрес с http:// в адресную строку. Проверьте доступ браузера к локальной сети, VPN и изоляцию гостей Wi-Fi.")
                        if let browserLink {
                            Button("Скопировать запасную ссылку .local для браузера") {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(browserLink,forType:.string)
                            }
                        }
                    }.font(.callout).fixedSize(horizontal:false, vertical:true)
                }
                if model.playing==nil {
                    Divider()
                    Text("Теперь выберите видео. При смене фильма комната останется открытой.").foregroundStyle(muted)
                    HStack {
                        Secondary("Открыть файл","folder"){model.choose()}
                        Secondary("Каталог","film"){model.page = .catalog}
                        Secondary("По ссылке","link"){model.direct=true}
                    }
                }
            } else {
                Picker("Создать комнату",selection:$online) {
                    Text("В одной сети").tag(false)
                    Text("Через интернет").tag(true)
                }.pickerStyle(.segmented).onChange(of:online) { _,_ in refresh() }
                if online {
                    Text("Видео раздаёт этот Mac. Включите Tailscale на обоих устройствах и разрешите гостю подключаться к этому Mac.")
                    Link("Установить Tailscale",destination:URL(string:"https://tailscale.com/download")!)
                } else {
                    Text("Подключите устройства к одной сети Wi-Fi или Ethernet.")
                }
                HStack {
                    if !interfaces.isEmpty {
                        Picker("Сеть",selection:$ip) {
                            ForEach(interfaces) { i in Text("\(i.ip) · \(i.name)").tag(i.ip) }
                        }.frame(maxWidth:270)
                    } else { Text(online ? "Включите Tailscale и обновите список" : "Подключитесь к локальной сети").foregroundStyle(muted) }
                    Button { refresh() } label: { Image(systemName:"arrow.clockwise") }
                    Spacer()
                    Primary("Создать комнату","plus") {
                        if let url = Bundle.main.url(forResource:"Guest",withExtension:"html"),let html = try? Data(contentsOf:url) {
                            host.create(ip:ip,html:html,online:online)
                        } else { issue = "Нет страницы гостя. Запустите собранный Кадр.app." }
                    }.disabled(ip.isEmpty)
                }
                if model.playing == nil {
                    Divider()
                    Text("На устройстве гостя").font(.headline).foregroundStyle(lime)
                    HStack {
                        TextField("Вставьте ссылку от ведущего",text:$input).textFieldStyle(.roundedBorder).onSubmit{model.join(input)}
                        Secondary("Подключиться","arrow.right"){model.join(input)}.disabled(input.clean.isEmpty)
                    }
                }
            }
            if !issue.isEmpty || !host.problem.isEmpty {Text(issue.filled ?? host.problem).foregroundStyle(.orange)}
            Text((host.active ? host.online : online) ? "Поделитесь ссылкой только с теми, кому доверяете. Гость может сохранить видео. Передавайте только разрешённые материалы." : "Делитесь ссылкой только в доверенной сети. Любой, у кого она есть в этой сети, сможет получить текущее видео или его прямой адрес по HTTP. Для точной синхронизации используйте приложение на обоих устройствах.").font(.callout).foregroundStyle(muted).fixedSize(horizontal:false,vertical:true)
        }.padding(28).background(panel,in:RoundedRectangle(cornerRadius:22)).onAppear{refresh()}
    }
    func refresh(){interfaces=LAN.addresses(online:online);ip=interfaces.first?.ip ?? ""}
}
