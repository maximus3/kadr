import SwiftUI
import CryptoKit
import Security
import KadrCore

enum UpdateFiles {
    enum Invalid: Error { case signature, download, bundle }

    static func verify(_ data: Data) throws -> KadrRelease {
        let feed = UpdateFeed.shared
        guard data.count <= 2048, let text = String(data:data,encoding:.utf8),
              let release = feed.parse(text:text),
              let der = Data(base64Encoded:feed.certificate),
              let certificate = SecCertificateCreateWithData(nil, der as CFData),
              let key = SecCertificateCopyKey(certificate),
              let signature = Data(base64Encoded:release.signature),
              SecKeyVerifySignature(key, .rsaSignatureMessagePKCS1v15SHA256,
                                    Data(release.message.utf8) as CFData, signature as CFData, nil)
        else { throw Invalid.signature }
        return release
    }

    typealias Progress = @MainActor @Sendable (Int64, Int64) -> Void

    static func fetch(_ address: String, hash: String? = nil, progress: Progress? = nil) async throws -> Data {
        guard let url = URL(string:address), url.scheme == "https", url.host == "github.com" else {
            throw Invalid.download
        }
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = hash == nil ? 15 : 90
        let session = URLSession(configuration:config)
        defer { session.finishTasksAndInvalidate() }
        let (file,response) = try await download(url, session:session, progress:progress)
        defer { try? FileManager.default.removeItem(at:file) }
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              http.url?.scheme == "https",
              let size = try file.resourceValues(forKeys:[.fileSizeKey]).fileSize,
              size > 0, size <= (hash == nil ? 2048 : 128*1024*1024) else { throw Invalid.download }
        await progress?(Int64(size),Int64(size))
        let data = try Data(contentsOf:file)
        if let hash, SHA256.hash(data:data).map({String(format:"%02x",$0)}).joined() != hash {
            throw Invalid.signature
        }
        return data
    }

    static func download(_ url: URL, session: URLSession, progress: Progress?) async throws -> (URL, URLResponse) {
        // Each update has its own ephemeral session with a single task. Sample
        // even during stalls so the speed and remaining time don't go stale.
        let monitor = progress.map { report in
            Task { @MainActor in
                while !Task.isCancelled {
                    if let task = await session.allTasks.first, !Task.isCancelled, task.state == .running {
                        report(task.countOfBytesReceived,task.countOfBytesExpectedToReceive)
                    }
                    try await Task.sleep(for:.milliseconds(200))
                }
            }
        }
        defer { monitor?.cancel() }
        return try await session.download(from:url)
    }

    static func unpack(_ data: Data, in folder: URL, version: String, build: Int32) throws -> URL {
        let archive = folder.appending(path:"Kadr.zip")
        try data.write(to:archive,options:.atomic)
        func run(_ tool:String, _ args:[String]) throws {
            let process = Process()
            process.executableURL = URL(fileURLWithPath:tool)
            process.arguments = args
            try process.run()
            process.waitUntilExit()
            guard process.terminationStatus == 0 else { throw Invalid.bundle }
        }
        try run("/usr/bin/ditto",["-x","-k",archive.path,folder.path])
        let app = folder.appending(path:"Кадр.app")
        try run("/usr/bin/codesign",["--verify","--strict",app.path])
        let plist = try Data(contentsOf:app.appending(path:"Contents/Info.plist"))
        let info = try PropertyListSerialization.propertyList(from:plist,format:nil) as? [String:Any]
        guard info?["CFBundleIdentifier"] as? String == "dev.frame.kadr.mac",
              info?["CFBundleShortVersionString"] as? String == version,
              info?["CFBundleVersion"] as? String == String(build) else { throw Invalid.bundle }
        return app
    }

    // Same-volume atomic exchange. The old bundle stays available until launch succeeds.
    static func swap(_ a: URL, _ b: URL) throws {
        guard renamex_np(a.path,b.path,UInt32(RENAME_SWAP)) == 0 else { throw Invalid.bundle }
    }
}

@MainActor final class Updates: ObservableObject {
    @Published var presented = false
    @Published private(set) var busy = false
    @Published private(set) var message = ""
    @Published private(set) var progress: TransferStats?
    @Published private(set) var available: KadrRelease?
    private var checked = false
    private var checking = false
    private var useInstaller = false
    let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
    private let build = Int32(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "") ?? 0

    func check(manual: Bool) {
        guard !busy, manual || !checked else { return }
        if manual { presented = true }
        guard !checking else { return }
        checked = true
        checking = true
        message = "Проверяем GitHub Releases…"
        available = nil
        Task {
            defer { checking = false }
            do {
                let data = try await UpdateFiles.fetch(UpdateFeed.shared.latest)
                let release = try UpdateFiles.verify(data)
                if release.newerThan(installed:current,code:build) {
                    available = release
                    message = "Доступен Кадр " + release.version + ". Установлена версия " + current + "."
                    presented = true
                } else { message = "Установлена последняя версия · " + current }
            } catch {
                message = "Не удалось проверить обновления на GitHub. Повторите позже."
            }
        }
    }

    private let app = Bundle.main.bundleURL
    private var canReplace: Bool {
        let parent = app.deletingLastPathComponent()
        return !useInstaller && parent.lastPathComponent == "Applications" && app.pathExtension == "app" &&
            FileManager.default.isWritableFile(atPath:parent.path) &&
            FileManager.default.isWritableFile(atPath:app.path)
    }
    var action: String { canReplace ? "Скачать и перезапустить" : "Скачать и открыть установщик" }

    func install() {
        guard let release = available, !busy else { return }
        busy = true
        message = "Скачиваем Кадр " + release.version + "…"
        progress = TransferStats()
        let replace = canReplace
        Task {
            defer { progress = nil; busy = false }
            let fm = FileManager.default
            do {
                let data = try await UpdateFiles.fetch(replace ? release.zipUrl : release.pkgUrl,
                                                       hash:replace ? release.zipHash : release.pkgHash) { [weak self] bytes,total in
                    self?.progress?.record(bytes,expected:total,now:ProcessInfo.processInfo.systemUptime)
                    if bytes == total && total > 0 { self?.message = "Проверяем обновление…" }
                }
                progress = nil
                if replace {
                    message = "Распаковываем и проверяем приложение…"
                    let folder = app.deletingLastPathComponent().appending(path:".kadr-" + UUID().uuidString)
                    try fm.createDirectory(at:folder,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
                    var cleanup = true
                    defer { if cleanup { try? fm.removeItem(at:folder) } }
                    let version = release.version, build = release.build
                    let next = try await Task.detached {
                        try UpdateFiles.unpack(data,in:folder,version:version,build:build)
                    }.value
                    message = "Перезапускаем Кадр…"
                    try UpdateFiles.swap(app,next)
                    cleanup = false
                    do {
                        let configuration = NSWorkspace.OpenConfiguration()
                        configuration.createsNewApplicationInstance = true
                        _ = try await NSWorkspace.shared.openApplication(at:app,configuration:configuration)
                    } catch {
                        try UpdateFiles.swap(app,next)
                        cleanup = true
                        throw error
                    }
                    try? fm.removeItem(at:folder)
                    NSApp.terminate(nil)
                } else {
                    message = "Открываем установщик…"
                    let folder = fm.temporaryDirectory.appending(path:UUID().uuidString)
                    try fm.createDirectory(at:folder,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
                    let pkg = folder.appending(path:"Kadr-" + release.version + ".pkg")
                    try data.write(to:pkg, options:.atomic)
                    guard NSWorkspace.shared.open(pkg) else { throw UpdateFiles.Invalid.bundle }
                    NSApp.terminate(nil)
                }
            } catch {
                useInstaller = true
                message = "Обновление не установлено. Проверьте соединение и попробуйте открыть установщик."
            }
        }
    }
}

struct UpdateProgress: View {
    let stats: TransferStats
    var body: some View {
        VStack(alignment:.leading,spacing:9) {
            HStack {
                if let total = stats.total, let fraction = stats.fraction {
                    Text("\(TransferStats.size(stats.received)) из \(TransferStats.size(total))")
                    Spacer()
                    Text("\(Int(fraction * 100)) %").fontWeight(.semibold)
                } else {
                    Text("Скачано " + TransferStats.size(stats.received))
                }
            }
            ProgressView(value:stats.fraction).progressViewStyle(.linear)
                .accessibilityLabel("Загрузка обновления")
            HStack {
                if let remaining = stats.remaining, remaining > 0 {
                    Text("Осталось " + TransferStats.size(remaining))
                    if let eta = stats.eta { Text("≈ " + eta) }
                }
                Spacer()
                if let speed = stats.speed, stats.remaining != 0 {
                    Text(TransferStats.size(Int64(speed.rounded())) + "/с")
                }
            }.font(.callout).foregroundStyle(.secondary)
        }.monospacedDigit()
    }
}

struct UpdatePanel: View {
    @ObservedObject var updates: Updates
    var body: some View {
        VStack(alignment:.leading,spacing:18) {
            Text("Обновление Кадра").font(.title2.bold())
            Text(updates.message).fixedSize(horizontal:false,vertical:true)
            if let progress = updates.progress {
                UpdateProgress(stats:progress)
            } else if updates.busy {
                ProgressView().progressViewStyle(.linear)
            }
            HStack {
                Button(updates.available == nil ? "Закрыть" : "Позже") { updates.presented = false }
                    .keyboardShortcut(.cancelAction)
                Spacer()
                if updates.available != nil {
                    Button(updates.action,action:updates.install).buttonStyle(.borderedProminent)
                }
            }.disabled(updates.busy)
        }.padding(24).frame(width:490).interactiveDismissDisabled(updates.busy)
    }
}
