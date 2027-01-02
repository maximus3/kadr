import AVFoundation
import Foundation

// Separate executable with its own preferences, local fixtures and no site login.
@main struct QualityTest {
    @MainActor static func main() async throws {
        let page = URL(string:"https://example.org/films/1-test.html")!
        let high = Movie(title:"Test",url:URL(fileURLWithPath:".build/sample.mp4"),page:page,voice:"7",quality:"270p")
        let low = Movie(title:"Test",url:URL(fileURLWithPath:".build/small.mp4"),page:page,voice:"7",quality:"180p")
        UserDefaults.standard.set(false,forKey:"sync")
        save([high,low],"files")
        save([Record(movie:low,position:11.5,length:45),Record(movie:high,position:27,length:45)],"history")
        let model = Model()
        let host = model.host
        host.player.isMuted = true
        func wait(_ condition: () -> Bool) async throws {
            for _ in 0..<200 {
                if condition() { return }
                try await Task.sleep(for:.milliseconds(25))
            }
            throw Failure("Quality switch timed out: \(model.error) \(host.problem)")
        }
        precondition(model.continuing.count == 1 && load([Record].self,"history")?.count == 1)
        model.play(high)
        try await wait { host.player.rate > 0 && host.time >= 11.5 }
        precondition(host.time < 13 && model.qualities.count == 2)
        host.toggle()
        host.seek(18.25)
        model.changeQuality("180p")
        try await wait { !host.preparing && host.duration > 0 }
        precondition(!host.playing && abs(host.player.position - 18.25) < 0.03)
        model.close()
        precondition(model.history.count == 1 && model.history.first?.movie.quality == "180p")
        model.play(high)
        try await wait { host.player.rate > 0 && host.time >= 18.25 }
        precondition(host.time < 20)
        model.close()
        precondition(model.history.count == 1 && model.continuing.count == 1)
        print("Single history entry, migration, paused switch and cross-quality resume passed")
    }
}
