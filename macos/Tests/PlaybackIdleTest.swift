import Foundation

@main struct PlaybackIdleTest {
    @MainActor static func main() async throws {
        var inside = true
        var calls: [Bool] = []
        let idle = PlaybackIdle(delay:.milliseconds(30), overVideo:{ inside }, setCursorHidden:{ calls.append($0) })
        idle.reveal(autoHide:true)
        try await Task.sleep(for:.milliseconds(100))
        precondition(idle.hidden && calls == [true])
        idle.reveal(autoHide:true)
        precondition(!idle.hidden && calls == [true,false])
        // Pause or leave the player before the next deadline.
        idle.reveal(autoHide:false)
        try await Task.sleep(for:.milliseconds(100))
        precondition(!idle.hidden && calls == [true,false])
        inside = false
        idle.reveal(autoHide:true)
        try await Task.sleep(for:.milliseconds(100))
        precondition(idle.hidden && calls == [true,false])
        inside = true
        idle.reveal(autoHide:true)
        try await Task.sleep(for:.milliseconds(100))
        idle.reveal(autoHide:false)
        precondition(!idle.hidden && calls == [true,false,true,false])
        print("Playback cursor timer, movement, pause and exit passed")
    }
}
