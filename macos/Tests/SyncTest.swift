import AVFoundation
import Foundation

@main struct Test {
    @MainActor static func main() async throws {
        setbuf(stdout, nil)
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
        func measure(_ label:String) async throws {
            try await wait { !host.preparing && guest.drift != nil && host.player.rate>0 && guest.player.rate>0 }
            var diffs = [Double]()
            for _ in 0..<50 {
                diffs.append(abs(host.player.position - guest.player.position)*1000)
                try await Task.sleep(for:.milliseconds(40))
            }
            print(label, "median ms",diffs.sorted()[25],"max ms",diffs.max()!)
            if diffs.sorted()[25] > 30 || diffs.max()! > 100 { throw Failure("Drift") }
        }
        try await measure("Start")
        host.toggle()
        try await Task.sleep(for:.milliseconds(700))
        print("Pause",host.time,guest.player.position)
        precondition(guest.player.rate == 0 && abs(host.time - guest.player.position) < 0.03)
        host.seek(12.345)
        try await Task.sleep(for:.milliseconds(450))
        precondition(abs(guest.player.position - 12.345) < 0.03)
        host.toggle()
        try await measure("Resume")
        host.seek(2.4)
        try await measure("Seek")
        host.changeSpeed(1.5)
        try await measure("Speed")
        host.closeRoom()
        try await wait { guest.player.currentItem == nil }
        guest.stop()
        host.unload()
        print("Two-player test passed")
    }
}
