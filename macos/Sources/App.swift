import SwiftUI

let lime = Color(red:0.795,green:0.976,blue:0.384)
let ink = Color(red:0.051,green:0.063,blue:0.078)
let panel = Color(red:0.098,green:0.118,blue:0.145)
let muted = Color(red:0.65,green:0.69,blue:0.75)

struct Primary:View {
    let title:String,icon:String,action:()->Void
    init(_ title:String,_ icon:String,_ action:@escaping ()->Void){ self.title=title;self.icon=icon;self.action=action }
    var body:some View {
        Button(action:action){Label(title,systemImage:icon).fontWeight(.semibold).padding(.horizontal,18).frame(height:40).foregroundStyle(ink).background(lime,in:Capsule())}.buttonStyle(.plain)
    }
}
struct Secondary:View {
    let title:String,icon:String,action:()->Void
    init(_ title:String,_ icon:String,_ action:@escaping ()->Void){ self.title=title;self.icon=icon;self.action=action }
    var body:some View {
        Button(action:action){Label(title,systemImage:icon).fontWeight(.medium).padding(.horizontal,15).frame(height:40).background(.white.opacity(0.09),in:Capsule())}.buttonStyle(.plain)
    }
}

@main struct Kadr:App {
    @StateObject private var model = Model()
    var body:some Scene {
        Window("Кадр",id:"main") {
            Root(host:model.host).environmentObject(model)
                .preferredColorScheme(.dark).tint(lime)
                .frame(minWidth:920,minHeight:610)
                .onReceive(NotificationCenter.default.publisher(for:NSApplication.willTerminateNotification)){ _ in model.close(); model.host.closeRoom() }
                .onDisappear{model.close();model.host.closeRoom()}
        }.defaultSize(width:1120,height:740).commands {
            CommandGroup(replacing:.newItem) {
                Button("Открыть видео…"){ model.choose() }.keyboardShortcut("o")
                Button("Открыть ссылку…"){model.direct=true}.keyboardShortcut("l")
            }
        }
    }
}

struct Root:View {
    @EnvironmentObject var model:Model
    @ObservedObject var host:Host
    @StateObject private var updates = Updates()
    @State private var address = ""
    private var updateAllowed: Bool {
        model.playing == nil && model.guest == nil && !host.active && !model.roomSheet &&
        !model.direct && model.film == nil && model.web == nil && model.loading.isEmpty && model.error.isEmpty
    }
    var body:some View {
        ZStack {
            ink.ignoresSafeArea()
            if model.playing != nil || model.guest != nil {
                Cinema(host:host,guest:model.guest)
            } else {
                HStack(spacing:0){
                    sidebar
                    ScrollView {
                        VStack(alignment:.leading,spacing:22){
                            if model.page != .home {
                                Text(model.page.rawValue).font(.system(size:31,weight:.bold))
                            }
                            switch model.page {
                            case .home: Home(host:host)
                            case .room: RoomPanel(host:host)
                            case .history: History()
                            case .library: LibraryView(queue:model.transfers)
                            case .settings: Preferences(site:model.site,queue:model.transfers,updates:updates)
                            default: CatalogView().id(model.page.rawValue+String(model.revision))
                            }
                        }.frame(maxWidth:.infinity,alignment:.leading).padding(28)
                    }.id(model.page)
                }
                if !model.loading.isEmpty {
                    Color.black.opacity(0.8)
                    VStack(spacing:18){ProgressView();Text(model.loading);Button("Отмена"){model.close()}}
                }
            }
        }.foregroundStyle(.white)
        .task { updates.check(manual:false) }
        .sheet(isPresented:Binding(get:{updates.presented && updateAllowed},set:{updates.presented = $0})) {
            UpdatePanel(updates:updates)
        }
        .sheet(isPresented:$model.roomSheet) { RoomPanel(host:host).frame(width:610).padding() }
        .sheet(isPresented:$model.direct) {
            VStack(alignment:.leading,spacing:16) {
                Text("Ссылка на видео").font(.title2.bold())
                TextField("HTTPS · MP4, M3U8 или страница из каталога",text:$address).textFieldStyle(.roundedBorder)
                let invitation = Invite(address) != nil
                if invitation {
                    Text(host.active ? "Сначала закройте свою комнату в разделе «Смотреть вместе»." : "Это приглашение в «Смотреть вместе».").foregroundStyle(lime)
                }
                HStack {
                    Button("Отмена"){model.direct=false}.keyboardShortcut(.cancelAction)
                    Spacer()
                    if invitation {
                        Button("Подключиться") {
                            model.direct=false
                            model.join(address)
                            address=""
                        }.disabled(host.active)
                    } else {
                        Button("Скачать"){openLink(download:true)}.disabled(secure(address)==nil)
                        Button("Открыть"){openLink(download:false)}.disabled(secure(address)==nil).keyboardShortcut(.defaultAction)
                    }
                }
            }.padding(28).frame(width:540)
        }
        .sheet(item:$model.film){url in DetailsView(url:url).frame(width:810,height:555)}
        .sheet(item:$model.web,onDismiss:{model.revision+=1}){url in Browser(url:url).frame(width:840,height:570)}
        .alert("Кадр",isPresented:Binding(get:{!model.error.isEmpty},set:{if !$0{model.error=""}})){
            Button("Закрыть"){model.error=""}
        } message:{Text(model.error)}
    }
    func openLink(download:Bool) {
        guard let url = secure(address) else {return}
        model.direct=false
        if url.origin==model.site.base && url.pathExtension=="html" { model.film=url;return }
        let movie = Movie(title:url.deletingPathExtension().lastPathComponent.filled ?? "Видео",url:url)
        if download {model.transfers.add([movie]);model.page = .library}
        else {model.play(movie)}
    }
    var sidebar:some View {
        VStack(alignment:.leading,spacing:7) {
            HStack(spacing:10){
                Image(nsImage:NSApp.applicationIconImage).resizable().frame(width:45,height:45)
                Text("Кадр").font(.system(size:27,weight:.heavy)).tracking(-1)
            }.padding(.bottom,24)
            ForEach(Page.allCases,id:\.self){ p in
                if p == .settings { Spacer() }
                if p == .library || p == .room { Divider().padding(.vertical,9) }
                Button{model.page=p} label:{
                    HStack(spacing:11){
                        Image(systemName:p.icon).frame(width:21)
                        Text(p.rawValue).fontWeight(.medium)
                        Spacer()
                        if p == .room && host.active {Circle().fill(lime).frame(width:7,height:7)}
                    }.foregroundStyle(model.page==p || p == .room ? lime : .white.opacity(0.8))
                    .padding(.horizontal,12).frame(height:39).background(model.page==p ? lime.opacity(0.11) : .clear,in:RoundedRectangle(cornerRadius:11))
                    .contentShape(Rectangle())
                }.buttonStyle(.plain)
            }
        }.font(.system(size:14)).padding(16).frame(width:216).background(Color.white.opacity(0.025))
    }
}
extension URL: @retroactive Identifiable { public var id:String {absoluteString} }

struct Landscape:View {
    var body:some View {
        GeometryReader { geo in
            let w = geo.size.width,h = geo.size.height
            ZStack {
                LinearGradient(colors:[Color(red:0.07,green:0.25,blue:0.32),Color(red:0.32,green:0.66,blue:0.59),Color(red:0.75,green:0.92,blue:0.51)],startPoint:.top,endPoint:.bottom)
                Circle().fill(Color(red:0.91,green:1,blue:0.63)).frame(width:h*0.37).position(x:w*0.76,y:h*0.38)
                ForEach(0..<4,id:\.self) { i in
                    Path { p in
                        p.move(to:CGPoint(x:0,y:h))
                        for j in 0...160 {
                            let x = Double(j)/160, phase = Double(i)*1.8
                            let y = 0.53 + Double(i)*0.11 + 0.10*sin(x*11+phase) + 0.038*cos(x*33+phase) + 0.012*sin(x*115+phase)
                            p.addLine(to:CGPoint(x:x*w,y:y*h))
                        }
                        p.addLine(to:CGPoint(x:w,y:h));p.closeSubpath()
                    }.fill([Color(red:0.2,green:0.49,blue:0.45),Color(red:0.1,green:0.36,blue:0.35),Color(red:0.07,green:0.25,blue:0.27),Color(red:0.035,green:0.14,blue:0.18)][i])
                }
                LinearGradient(colors:[Color(red:0.025,green:0.08,blue:0.12),.clear],startPoint:.leading,endPoint:UnitPoint(x:0.8,y:0.5))
            }
        }
    }
}
struct Home:View {
    @EnvironmentObject var model:Model
    @ObservedObject var host:Host
    var body:some View {
        VStack(alignment:.leading,spacing:22) {
            VStack(alignment:.leading,spacing:18){
                Text("К А Д Р   /   К И Н О З А Л").font(.caption.bold()).foregroundStyle(lime)
                Text(host.active ? "Комната открыта" : "Смотрите вместе").font(.system(size:36,weight:.bold)).tracking(-1)
                Text(host.active ? "Подключено гостей · \(host.viewers)" : "Один фильм на двух экранах в вашей сети.").font(.title3)
                Primary(host.active ? "Открыть комнату":"Создать или войти","person.2.fill"){model.page = .room}
            }.padding(32).frame(maxWidth:.infinity,alignment:.leading).background(Landscape()).clipShape(RoundedRectangle(cornerRadius:22))
            HStack {
                Secondary("Открыть файл","folder.fill"){model.choose()}
                Secondary("По ссылке","link"){model.direct=true}
                Secondary("Каталог","rectangle.stack.fill"){model.page = .catalog}
                Spacer()
            }
            if !model.continuing.isEmpty {
                Text("Продолжить просмотр").font(.title2.bold())
                ForEach(model.continuing.prefix(8)) { movie in MovieRow(movie:movie) }
            }
            Text("Фильмы и сериалы").font(.title2.bold())
            CatalogView().id(model.revision)
        }
    }
}
