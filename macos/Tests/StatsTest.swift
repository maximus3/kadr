import Foundation

@main struct StatsTest {
    static func main() {
        var meter = TransferStats()
        meter.record(0,expected:1_000_000_000,now:1)
        meter.record(50_000_000,expected:1_000_000_000,now:3)
        precondition(meter.fraction == 0.05 && meter.speed == 25_000_000)
        precondition(meter.remaining == 950_000_000 && meter.eta == "00:38")
        let text = meter.summary(active:true)
        print(text)
        precondition(text.contains("5 %") && text.contains("00:38") && text.contains("МБ/с"))
        precondition(!meter.summary(active:false).contains("/с"))
        meter.record(60_000_000,expected:-1,now:4)
        precondition(meter.fraction == nil && !meter.summary(active:true).contains("Осталось"))
        meter.record(1_000_000,expected:100_000_000,now:5)
        precondition(meter.speed == nil)
        meter.record(1_000_000,expected:100_000_000,now:6)
        precondition(meter.speed == 0 && !meter.summary(active:true).contains("Осталось"))
        meter.record(100_000_000,expected:100_000_000,now:7)
        precondition(meter.fraction == 1 && meter.remaining == 0 && meter.eta == nil)
        print("Stats tests passed")
    }
}
