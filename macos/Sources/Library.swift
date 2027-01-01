import AppKit
import Combine
import Network
import UniformTypeIdentifiers

struct Job: Identifiable,Codable {
    var movie:Movie
    var paused = false
    var error:String?
    var id:String { movie.id }
}

@MainActor final class Transfers: ObservableObject {
    @Published var jobs = load([Job].self,"jobs") ?? [] { didSet { save(jobs,"jobs") } }
    @Published var files = load([Movie].self,"files") ?? [] { didSet { save(files,"files") } }
    @Published var stats = [String:TransferStats]()
    @Published var active = Set<String>()
    private var converting = [String:URL]()
    @Published var unmetered = UserDefaults.standard.bool(forKey:"unmetered") {
        didSet { UserDefaults.standard.set(unmetered,forKey:"unmetered"); schedule() }
    }
    private var running = [String:Task<Void,Never>]()
    private var downloads = [String:URLSessionDownloadTask]()
    private var resumeData = [String:Data]()
    private var allowed = false
    private var expensive = false
    private let monitor = NWPathMonitor()
    private let session = URLSession(configuration:.ephemeral)
    private var tick:AnyCancellable?
    var folder: URL { FileManager.default.urls(for:.downloadsDirectory,in:.userDomainMask)[0].appending(path:"Kadr",directoryHint:.isDirectory) }

    init() {
        monitor.pathUpdateHandler = { path in
            Task { @MainActor [weak self] in
                self?.allowed = path.status == .satisfied
                self?.expensive = path.isExpensive || path.isConstrained
                self?.schedule()
            }
        }
        monitor.start(queue:DispatchQueue(label:"dev.frame.paths"))
        tick = Timer.publish(every:0.6,on:.main,in:.common).autoconnect().sink { [weak self] _ in
            guard let self else { return }
            let now = ProcessInfo.processInfo.systemUptime
            for (id,task) in self.downloads where task.state == .running {
                self.stats[id,default:TransferStats()].record(task.countOfBytesReceived,
                    expected:task.countOfBytesExpectedToReceive, now:now)
            }
            for (id,url) in self.converting {
                let bytes = (try? url.resourceValues(forKeys:[.fileSizeKey]).fileSize) ?? 0
                self.stats[id,default:TransferStats(converting:true)].record(Int64(bytes),expected:-1,now:now)
            }
        }
    }

    func add(_ items:[Movie]) {
        for movie in items where !jobs.contains(where:{$0.id==movie.id}) && !files.contains(where:{$0.id==movie.id}) {
            jobs.append(Job(movie:movie.stored))
        }
        schedule()
    }
    func toggle(_ id:String) {
        guard let i = jobs.firstIndex(where:{$0.id==id}) else { return }
        if jobs[i].error != nil { jobs[i].error = nil }
        else { jobs[i].paused.toggle() }
        schedule()
    }
    func remove(_ id:String) {
        jobs.removeAll{$0.id==id}
        stats[id] = nil
        resumeData[id] = nil
        schedule()
    }
    private func schedule() {
        let eligible = jobs.filter{!$0.paused && $0.error==nil && allowed && !(unmetered && expensive)}
        for (id,task) in running where !eligible.contains(where:{$0.id==id}) {
            task.cancel()
            if let transfer = downloads[id], transfer.state == .running {
                transfer.cancel { data in
                    Task { @MainActor [weak self] in self?.resumeData[id] = data }
                }
            }
        }
        for job in eligible where running.count<2 && running[job.id]==nil {
            let id = job.id
            active.insert(id)
            running[id] = Task {
                defer {
                    running[id] = nil
                    downloads[id] = nil
                    converting[id] = nil
                    active.remove(id)
                    if !jobs.contains(where:{$0.id==id}) || stats[id]?.converting == true { stats[id] = nil }
                    schedule()
                }
                do {
                    var movie = try await Site.shared.resolve(job.movie)
                    try Task.checkCancellation()
                    guard let url = movie.url, url.scheme=="https" else { throw Failure("Нет ссылки") }
                    try FileManager.default.createDirectory(at:folder,withIntermediateDirectories:true)
                    let clean = movie.name.components(separatedBy:CharacterSet(charactersIn:"/:\n")).joined(separator:" ").prefix(65)
                    let ext = url.videoFile ? url.pathExtension : "mp4"
                    let output = folder.appendingPathComponent("\(clean) · \(UUID().uuidString.prefix(6)).\(ext)")
                    if url.isPlaylist {
                        converting[id] = output
                        stats[id] = TransferStats(converting:true)
                        try await transcode(url,to:output)
                    }
                    else { try await download(id,url,output) }
                    movie.url = output
                    files.insert(movie,at:0)
                    jobs.removeAll{$0.id==id}
                } catch {
                    if !Task.isCancelled, let i = jobs.firstIndex(where:{$0.id==id}) { jobs[i].error = error.localizedDescription }
                }
            }
        }
    }
    private func download(_ id:String,_ url:URL,_ output:URL) async throws {
        try await withCheckedThrowingContinuation { (result:CheckedContinuation<Void,Error>) in
            let finish: @Sendable (URL?,URLResponse?,Error?)->Void = { file,response,error in
                do {
                    if let error { throw error }
                    guard let file, let http = response as? HTTPURLResponse,(200...299).contains(http.statusCode),
                          http.url?.scheme == "https", !["text/html","application/json"].contains(http.mimeType) else { throw Failure("Вместо видео сайт вернул ошибку.") }
                    try FileManager.default.moveItem(at:file,to:output)
                    result.resume()
                } catch { result.resume(throwing:error) }
            }
            let task = resumeData.removeValue(forKey:id).map {session.downloadTask(withResumeData:$0,completionHandler:finish)}
                ?? session.downloadTask(with:url,completionHandler:finish)
            stats[id] = TransferStats()
            downloads[id] = task
            task.resume()
        }
    }
    func addFiles(_ urls:[URL]) {
        for url in urls where url.videoFile && !files.contains(where:{$0.url==url}) {
            files.append(Movie.file(url))
        }
    }
}

// Optional local conversion for containers that AVFoundation doesn't support.
func transcode(_ url:URL, to output:URL) async throws {
    let process = Process()
    guard let path = ["/opt/homebrew/bin/ffmpeg","/usr/local/bin/ffmpeg"].first(where:{FileManager.default.isExecutableFile(atPath:$0)}) else {
        throw Failure("Для этого формата нужен FFmpeg. Попробуйте MP4.")
    }
    process.executableURL = URL(fileURLWithPath:path)
    process.arguments = ["-n","-nostdin","-loglevel","error","-protocol_whitelist",url.isFileURL ? "file" : "https,tls,tcp,crypto",
                         "-i",url.isFileURL ? url.path : url.absoluteString,"-map","0:v:0","-map","0:a:0?","-c:v","libx264","-preset","veryfast",
                         "-crf","19","-c:a","aac","-movflags","+faststart",output.path]
    process.standardError = FileHandle.nullDevice
    try process.run()
    do {
        while process.isRunning { try await Task.sleep(for:.milliseconds(200)) }
        guard process.terminationStatus==0 else { throw Failure("Не удалось преобразовать видео в MP4.") }
    } catch {
        if process.isRunning { process.terminate() }
        try? FileManager.default.removeItem(at:output)
        throw error
    }
}
