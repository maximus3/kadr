import Foundation

struct TransferStats {
    private(set) var received: Int64 = 0
    private(set) var total: Int64?
    private(set) var speed: Double?
    private var samples: [(time: Double, bytes: Int64)] = []
    let converting: Bool

    init(converting: Bool = false) { self.converting = converting }

    mutating func record(_ bytes: Int64, expected: Int64, now: Double) {
        if bytes < received { samples.removeAll() }
        received = max(0,bytes)
        total = expected > 0 && expected >= received ? expected : nil
        samples.append((now,received))
        samples.removeAll { now - $0.time > 4 }
        if let first = samples.first, now > first.time {
            speed = Double(received - first.bytes) / (now - first.time)
        } else {
            speed = nil
        }
    }

    var fraction: Double? { total.map { Double(received) / Double($0) } }
    var remaining: Int64? { total.map { $0 - received } }
    var eta: String? {
        guard let remaining, remaining > 0, let speed, speed > 0 else { return nil }
        let seconds = ceil(Double(remaining) / speed)
        return seconds < 86400 ? stamp(seconds) : nil
    }

    static func size(_ bytes: Int64) -> String {
        let units = ["Б","КБ","МБ","ГБ","ТБ"]
        var value = Double(bytes)
        var i = 0
        while value >= 1000 && i < units.count - 1 { value /= 1000; i += 1 }
        let number = String(format: i == 0 ? "%.0f" : "%.1f", value)
        return number.replacingOccurrences(of:".",with:",") + " " + units[i]
    }

    func summary(active: Bool) -> String {
        var labels = [String]()
        if let fraction, let total {
            labels.append("\(Int(fraction * 100)) %")
            labels.append("\(Self.size(received)) из \(Self.size(total))")
        } else {
            labels.append((converting ? "Записано " : "Скачано ") + Self.size(received))
        }
        if active, let speed {
            labels.append("\(Self.size(Int64(speed.rounded())))/с")
            if let eta { labels.append("Осталось ≈ " + eta) }
        }
        return labels.joined(separator:"   ·   ")
    }
}
