import Foundation

// Per-player storage. Accessed only from its private RoomServer queue. The open
// file has no directory entry, so even a crash leaves no movie on disk.
final class RewindCache {
    struct Info: Equatable {
        let size: Int64
        let mime: String
        let validator: String?
    }

    static func extent(_ response: HTTPURLResponse) -> (bytes: Range<Int64>, total: Int64)? {
        let length = response.expectedContentLength
        if response.statusCode == 200 { return length > 0 ? (0..<length,length) : nil }
        guard let field = response.value(forHTTPHeaderField:"Content-Range"),
              field.hasPrefix("bytes ") else { return nil }
        let pair = field.dropFirst(6).split(separator:"/",omittingEmptySubsequences:false)
        guard pair.count == 2, let size = Int64(pair[1]), size > 0 else { return nil }
        let range = pair[0].split(separator:"-",omittingEmptySubsequences:false)
        guard range.count == 2, let start = Int64(range[0]), let last = Int64(range[1]),
              start >= 0, last >= start, last < size, length < 0 || last-start+1 == length else { return nil }
        return (start..<(last+1),size)
    }
    private struct Key: Hashable {
        let path: String
        let block: Int64
    }
    private struct Block {
        let slot: Int
        var valid = IndexSet()
        var touched = 0
    }

    private let file: FileHandle
    private let blockSize: Int
    private var blocks = [Key:Block]()
    private var clock = 0
    private var free: [Int]
    private(set) var info = [String:Info]()

    init?(capacity: Int = 512, blockSize: Int = 1024 * 1024) {
        self.free = Array((0..<capacity).reversed())
        self.blockSize = blockSize
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("Kadr-rewind-\(UUID())")
        let fd = open(url.path, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0o600)
        guard fd >= 0 else { return nil }
        file = FileHandle(fileDescriptor:fd,closeOnDealloc:true)
        guard unlink(url.path) == 0 else { return nil }
    }

    func register(_ resource: Info, for path: String) {
        if let old = info[path], old != resource {
            for key in blocks.keys.filter({ $0.path == path }) {
                if let block = blocks.removeValue(forKey:key) { free.append(block.slot) }
            }
        }
        info[path] = resource
    }

    func write(_ data: Data, path: String, offset: Int64) {
        guard let size = info[path]?.size, offset >= 0, offset <= size - Int64(data.count) else { return }
        var index = 0
        while index < data.count {
            let at = offset + Int64(index)
            let key = Key(path:path,block:at / Int64(blockSize))
            let start = Int(at % Int64(blockSize))
            let n = min(blockSize - start, data.count - index)
            var block: Block
            if let existing = blocks[key] { block = existing }
            else if let slot = free.popLast() {
                block = Block(slot:slot)
            } else if let oldest = blocks.min(by:{ $0.value.touched < $1.value.touched }) {
                blocks.removeValue(forKey:oldest.key)
                block = Block(slot:oldest.value.slot)
            } else { return }
            do {
                try file.seek(toOffset:UInt64(block.slot * blockSize + start))
                let i = data.startIndex + index
                try file.write(contentsOf:data[i..<i+n])
                block.valid.insert(integersIn:start..<start+n)
                clock += 1
                block.touched = clock
                blocks[key] = block
            } catch {
                blocks.removeValue(forKey:key)
                free.append(block.slot)
                return // lack of space must not stop forwarding video
            }
            index += n
        }
    }

    // Only contiguous bytes can be replayed. A tail probe or an interrupted
    // request never makes an unwritten hole in a sparse file look downloaded.
    func read(path: String, offset: Int64, limit: Int) -> Data? {
        let key = Key(path:path,block:offset / Int64(blockSize))
        let start = Int(offset % Int64(blockSize))
        guard var block = blocks[key], let span = block.valid.rangeView.first(where:{ $0.contains(start) }) else { return nil }
        do {
            try file.seek(toOffset:UInt64(block.slot * blockSize + start))
            let n = min(limit,span.upperBound - start)
            guard let data = try file.read(upToCount:n), data.count == n else { return nil }
            clock += 1
            block.touched = clock
            blocks[key] = block
            return data
        } catch { return nil }
    }

    func nextCached(path: String, after offset: Int64, end: Int64) -> Int64 {
        var next = end
        for (key,block) in blocks where key.path == path {
            let base = key.block * Int64(blockSize)
            if base >= next || offset - base >= Int64(blockSize) { continue }
            if let start = block.valid.integerGreaterThanOrEqualTo(Int(max(0,offset - base))) {
                next = min(next,base + Int64(start))
            }
        }
        return next
    }
}
