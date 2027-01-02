import AVFoundation
import Foundation

@main struct Test {
    @MainActor static func main() async throws {
        setbuf(stdout, nil)
        var stall = StallRecovery()
        precondition(stall.update(now:0,position:30,running:false,playable:false) == .waiting)
        precondition(stall.update(now:0.3,position:30,running:false,playable:false) == .refill)
        precondition(stall.update(now:1.2,position:30,running:false,playable:true) == .resume)
        precondition(stall.update(now:1.3,position:30,running:true,playable:true) == .waiting)
        precondition(stall.update(now:2.2,position:30,running:true,playable:true) == .resume)
        precondition(stall.update(now:2.3,position:30.1,running:true,playable:true) == .playing)
        precondition(stall.update(now:3,position:30.1,running:true,playable:false) == .waiting)
        precondition(stall.update(now:13,position:30.1,running:true,playable:false) == .failed)
        var clock = ClockFilter()
        for i in 0..<18 {
            clock.record(2, 12.002, 12.003, i % 2 == 0 ? 2.005 : 2.1)
        }
        precondition(abs(clock.offset-10)<0.00001)
        let host = Host(), guest = Follower()
        host.player.isMuted = true
        guest.player.isMuted = true
        host.create(ip:"127.0.0.1", html:Data())
        func wait(_ condition: ()->Bool) async throws {
            for _ in 0..<300 {
                if condition() { return }
                try await Task.sleep(for:.milliseconds(50))
            }
            throw Failure("Timeout. Host \(host.problem) \(host.time) guest \(guest.message) \(guest.player.position)")
        }
        try await wait { !host.link.isEmpty }
        guest.connect(Invite(host.link,loopback:true)!)
        try await wait { host.viewers > 0 }
        host.open(URL(fileURLWithPath:".build/sample.mp4"),title:"Тест")
        func measure(_ label:String, for guest:Follower, peak:Double = 100) async throws {
            try await wait { !host.preparing && guest.drift != nil && host.player.rate>0 && guest.player.rate>0 }
            var diffs = [Double]()
            for _ in 0..<50 {
                diffs.append(abs(host.player.position - guest.player.position)*1000)
                try await Task.sleep(for:.milliseconds(40))
            }
            print(label, "median ms",diffs.sorted()[25],"max ms",diffs.max()!)
            if diffs.sorted()[25] > 30 || diffs.max()! > peak { throw Failure("Drift") }
        }
        try await measure("Start", for:guest)
        host.toggle()
        try await Task.sleep(for:.milliseconds(700))
        print("Pause",host.time,guest.player.position)
        precondition(guest.player.rate == 0 && abs(host.time - guest.player.position) < 0.03)
        host.seek(12.345)
        try await Task.sleep(for:.milliseconds(450))
        precondition(abs(guest.player.position - 12.345) < 0.03)
        let room = host.link
        let small = URL(fileURLWithPath:".build/small.mp4")
        host.changeSource(small,title:"180p")
        try await wait { !host.preparing && guest.title == "180p" && !guest.preparing }
        precondition(host.link == room && !host.playing && host.player.rate == 0 && guest.player.rate == 0)
        precondition(abs(host.player.position - 12.345) < 0.03 && abs(guest.player.position - 12.345) < 0.03)
        host.toggle()
        try await measure("Resume", for:guest)
        let position = host.player.position
        host.changeSource(URL(fileURLWithPath:".build/sample.mp4"),title:"270p")
        try await wait { guest.title == "270p" && !host.preparing && host.player.rate > 0 }
        precondition(host.link == room && host.player.position >= position - 0.03 && host.player.position < position + 1)
        try await measure("Quality switch", for:guest)
        host.seek(2.4)
        try await measure("Seek", for:guest)
        // Simulate a stall and then a guest leaving and rejoining mid-film.
        var restarts = 0
        let observation = host.$preparing.sink { if $0 { restarts += 1 } }
        host.player.pause()
        try await wait { host.buffering && guest.player.rate == 0 }
        try await wait { host.player.rate > 0 && !host.buffering }
        try await measure("Stall recovery", for:guest)
        guest.stop()
        try await wait { host.viewers == 0 }
        let rejoined = Follower()
        rejoined.player.isMuted = true
        rejoined.connect(Invite(host.link,loopback:true)!)
        try await wait { rejoined.drift != nil && abs(host.player.position - rejoined.player.position) < 0.03 }
        precondition(restarts == 0)
        observation.cancel()
        print("Guest rejoined without restarting host")
        host.changeSpeed(1.5)
        try await measure("Speed", for:rejoined, peak:30)
        host.changeSpeed(0.75)
        try await measure("Slow", for:rejoined, peak:30)
        host.changeSpeed(1.5)
        try await wait { !host.preparing }
        host.toggle()
        try await Task.sleep(for:.milliseconds(800))
        precondition(host.player.rate == 0 && rejoined.player.rate == 0)
        host.toggle()
        try await measure("Speed after pause", for:rejoined, peak:30)
        host.closeRoom()
        try await wait { rejoined.player.currentItem == nil }
        rejoined.stop()
        host.unload()
        print("Two-player test passed")
        let movie = URL(fileURLWithPath:".build/sample.mp4")
        var attempts = 0
        host.onFailure = { position in
            precondition(position == 23.5 && attempts == 0)
            attempts += 1
            host.open(movie,title:"720p",at:position)
            return true
        }
        host.open(URL(fileURLWithPath:".build/missing-1080.mp4"),title:"1080p",at:23.5)
        try await wait { host.time > 23.6 && host.player.rate > 0 }
        precondition(attempts == 1 && host.title == "720p" && host.time < 25)
        host.seek(13.5)
        try await wait { !host.preparing && host.player.position > 13.6 && host.player.position < 15 }
        let item = host.player.currentItem
        host.player.pause()
        try await wait { host.buffering }
        try await wait { !host.buffering && host.player.rate > 0 }
        precondition(host.player.currentItem === item)
        host.toggle()
        let paused = host.time
        host.changeSource(small,title:"180p")
        try await wait { !host.preparing }
        precondition(abs(host.player.position - paused) < 0.03 && host.speed == 1.5)
        try await Task.sleep(for:.seconds(1))
        precondition(host.player.rate == 0 && !host.playing)
        host.unload()
        print("Solo fallback, saved position, seek recovery and manual pause passed")
    }
}
