import SwiftUI
import KadrCore

struct MovieRow:View {
    @EnvironmentObject var model:Model
    let movie:Movie
    var body:some View {
        let record = model.history.first{$0.movie.samePlayback(as:movie)}
        HStack(spacing:14) {
            Button {model.play(movie)} label:{
                HStack(spacing:14) {
                    Image(systemName:"play.fill").foregroundStyle(lime).frame(width:42,height:42).background(lime.opacity(0.09),in:Circle())
                    VStack(alignment:.leading,spacing:6){
                        Text(movie.title).font(.headline).lineLimit(1)
                        if !movie.subtitle.isEmpty { Text(movie.subtitle).foregroundStyle(muted).lineLimit(1) }
                        if let record {
                            Text(record.done ? "Просмотрено" : "\(stamp(record.position)) из \(stamp(record.length))").font(.caption).foregroundStyle(lime)
                            ProgressView(value:min(1,record.position/max(1,record.length))).frame(maxWidth:270)
                        }
                    }
                    Spacer()
                }.contentShape(Rectangle())
            }.buttonStyle(.plain)
            if let url=movie.url,url.isFileURL {
                Button{NSWorkspace.shared.activateFileViewerSelecting([url])}label:{Image(systemName:"folder")}.help("Показать в Finder")
                Button{NSWorkspace.shared.open(url)}label:{Image(systemName:"arrow.up.forward.app")}.help("Открыть во внешнем приложении")
            }
        }.padding(14).background(panel,in:RoundedRectangle(cornerRadius:14))
    }
}
struct History:View {
    @EnvironmentObject var model:Model
    @State private var confirm = false
    var body:some View {
        if model.history.isEmpty { Text("Здесь появятся просмотренные видео.").foregroundStyle(muted) }
        else {
            Button("Очистить историю"){confirm=true}.confirmationDialog("Удалить историю и неотправленные позиции?",isPresented:$confirm){
                Button("Удалить",role:.destructive){model.history=[];model.site.discard()}
            }
            ForEach(model.history){ r in MovieRow(movie:r.movie) }
        }
    }
}

struct LibraryView:View {
    @EnvironmentObject var model:Model
    @ObservedObject var queue:Transfers
    @State private var search=""
    @State private var filter=0
    var body:some View {
        HStack {
            Primary("Добавить файлы","plus"){model.choose(importOnly:true)}
            Secondary("Найти в Загрузках","magnifyingglass"){
                let root = queue.folder.deletingLastPathComponent()
                if let list = FileManager.default.enumerator(at:root,includingPropertiesForKeys:[.isRegularFileKey],options:[.skipsHiddenFiles,.skipsPackageDescendants]) {
                    queue.addFiles(list.compactMap{$0 as? URL}.filter{$0.videoFile})
                }
            }
        }
        HStack {
            TextField("Поиск по названию",text:$search).textFieldStyle(.roundedBorder)
            Picker("",selection:$filter) { Text("Все").tag(0);Text("В очереди").tag(1);Text("На Mac").tag(2) }.pickerStyle(.segmented).frame(width:240)
        }
        if filter != 2 {
            ForEach(queue.jobs.filter{search.isEmpty || $0.movie.name.localizedCaseInsensitiveContains(search)}) { job in
                HStack {
                    VStack(alignment:.leading) {
                        Text(job.movie.name).fontWeight(.semibold)
                        let active = queue.active.contains(job.id) && !job.paused && job.error == nil
                        let progress = queue.stats[job.id]
                        Text(job.error ?? (job.paused ? "Пауза" : !active ? "В очереди" :
                            progress == nil ? "Получаем ссылку…" :
                            progress?.converting == true ? "HLS · Сохраняем MP4" : "Скачивается"))
                            .foregroundStyle(job.error == nil ? muted : .orange)
                        if let progress {
                            if let fraction = progress.fraction {
                                ProgressView(value:fraction).tint(lime).padding(.vertical,4)
                            } else if active {
                                ProgressView().progressViewStyle(.linear).tint(lime).padding(.vertical,4)
                            }
                            Text(progress.summary(active:active)).monospacedDigit()
                                .font(.callout).foregroundStyle(active ? lime : muted)
                                .textSelection(.enabled).fixedSize(horizontal:false,vertical:true)
                        }
                    }
                    Spacer()
                    Button(job.error != nil ? "Повторить" : job.paused ? "Продолжить" : "Пауза"){queue.toggle(job.id)}
                    Button("Убрать"){queue.remove(job.id)}
                }.padding().background(panel,in:RoundedRectangle(cornerRadius:12))
            }
        }
        if filter != 1 {
            let files = queue.files.filter{search.isEmpty || $0.name.localizedCaseInsensitiveContains(search)}
            let groups = Dictionary(grouping:files,by:\.group)
            ForEach(groups.keys.sorted(),id:\.self){ key in
                if let items = groups[key] {
                    if items.count>1 {Text(items[0].title).font(.title3.bold())}
                    ForEach(items.sorted{$0.name.localizedStandardCompare($1.name) == .orderedAscending}) { movie in
                        HStack{
                            MovieRow(movie:movie)
                            Button{queue.files.removeAll{$0.id==movie.id}}label:{Image(systemName:"minus.circle")}.help("Убрать из списка, оставив файл на диске")
                        }
                    }
                }
            }
        }
        if queue.jobs.isEmpty && queue.files.isEmpty {Text("Скачанные видео и добавленные файлы появятся здесь.").foregroundStyle(muted)}
    }
}

struct Preferences:View {
    @EnvironmentObject var model:Model
    @ObservedObject var site:Site
    @ObservedObject var queue:Transfers
    @ObservedObject var updates: Updates
    @State private var address = ""
    @AppStorage(RewindSettings.key) private var rewind = RewindSettings.initial
    var body:some View {
        VStack(alignment:.leading,spacing:18){
            HStack {
                Text("Кадр " + updates.current).font(.title2.bold())
                Spacer()
                Secondary("Проверить обновления","arrow.triangle.2.circlepath") {
                    if model.host.active { model.error = "Для обновления сначала закройте комнату." }
                    else { updates.check(manual:true) }
                }
            }
            Divider()
            Text("Сайт и аккаунт").font(.title2.bold())
            HStack {
                TextField("https://rezka.fi",text:$address).textFieldStyle(.roundedBorder)
                Button("Сохранить"){do{try site.configure(address);address=site.base;model.revision+=1}catch{model.error=error.localizedDescription}}
            }
            HStack {
                Secondary("Открыть сайт и войти","person.circle"){model.web=URL(string:site.base)}
                Button("Очистить вход"){Task{await site.logout();model.revision+=1}}
            }
            Divider()
            Toggle("Сохранять прогресс на HDRezka",isOn:$site.sync)
            Text("В очереди на отправку · \(site.pending.count)").foregroundStyle(muted)
            Toggle("Автопереход к следующей серии",isOn:$model.auto)
            VStack(alignment:.leading,spacing:7) {
                Picker("Кеш перемотки",selection:$rewind) {
                    ForEach(RewindLimits.shared.choices,id:\.mib) { choice in
                        Text(choice.label).tag(Int(choice.mib))
                    }
                }.fixedSize()
                Text(RewindLimits.shared.hint(mib:Int32(clamping:rewind))).foregroundStyle(muted)
                    .fixedSize(horizontal:false,vertical:true)
            }
            Toggle("Загружать только в безлимитных сетях",isOn:$queue.unmetered)
            Text("Файлы сохраняются в Загрузки/Kadr. Для MKV и загрузок HLS используется установленный FFmpeg.").foregroundStyle(muted)
        }.toggleStyle(.switch).padding(24).background(panel,in:RoundedRectangle(cornerRadius:20)).onAppear{address=site.base}
    }
}
