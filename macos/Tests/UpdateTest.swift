import Foundation
import KadrCore

@main struct UpdateTest {
    static func main() async throws {
        let args = CommandLine.arguments
        let data: Data
        if args.count == 3 {
            data = try Data(contentsOf:URL(fileURLWithPath:args[1]))
        } else {
            data = try await UpdateFiles.fetch(UpdateFeed.shared.latest)
        }
        let release = try UpdateFiles.verify(data)
        var corrupted = data
        corrupted[corrupted.count-3] = corrupted[corrupted.count-3] == 65 ? 66 : 65
        precondition((try? UpdateFiles.verify(corrupted)) == nil)
        precondition(!release.newerThan(installed:release.version,code:release.build))
        let zip: Data
        if args.count == 3 {
            zip = try Data(contentsOf:URL(fileURLWithPath:args[2]))
        } else {
            zip = try await UpdateFiles.fetch(release.zipUrl,hash:release.zipHash)
        }
        let fm = FileManager.default
        let temp = fm.temporaryDirectory.appending(path:UUID().uuidString)
        try fm.createDirectory(at:temp,withIntermediateDirectories:false)
        defer { try? fm.removeItem(at:temp) }
        let current = temp.appending(path:"current.app")
        try fm.createDirectory(at:current,withIntermediateDirectories:false)
        let updated = try UpdateFiles.unpack(zip,in:temp,version:release.version,build:release.build)
        try UpdateFiles.swap(current,updated)
        precondition(fm.fileExists(atPath:current.appending(path:"Contents/MacOS/Kadr").path))
        try UpdateFiles.swap(current,updated)
        precondition(fm.fileExists(atPath:updated.appending(path:"Contents/MacOS/Kadr").path))
        print("Verified",release.version,release.build,"and tested replacement and rollback in an isolated folder")
    }
}
