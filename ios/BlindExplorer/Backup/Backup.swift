import Foundation
import Compression

/// Backs up and restores BlindExplorer: favorites, settings, map reports and fixes, and if you choose, the
/// offline maps. Without maps it's one plain JSON file; with maps, it's a .zip holding the same JSON and the
/// map files. The file is the same as the Android app's, so a backup moves between an Android phone and an
/// iPhone. Restoring adds the backup's favorites to the ones you have, and replaces settings, and maps if the
/// backup has them.
enum Backup {
    /// The Android app's preference files, and where each lives here.
    private static let files = ["settings", "favorites", "corrections", "reports"]
    private static let listKeys = ["favorites": "favorites.list", "corrections": "corrections.list", "reports": "reports.list"]
    /// Settings that aren't kept in a backup.
    private static let skip: Set<String> = ["language"]

    static func mapFiles() -> [URL] {
        let fm = FileManager.default
        return ((try? fm.contentsOfDirectory(at: Offline.shared.mapsDir, includingPropertiesForKeys: [.fileSizeKey])) ?? [])
            .filter { $0.pathExtension == "db" || $0.pathExtension == "tar" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }
    static func size(_ u: URL) -> Int64 { Int64((try? u.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    static func mapsSize() -> Int64 { mapFiles().reduce(0) { $0 + size($1) } }

    /// The keys of BlindExplorer's own settings in UserDefaults.
    private static func settingKeys() -> [String] {
        let d = UserDefaults.standard.persistentDomain(forName: Bundle.main.bundleIdentifier ?? "") ?? [:]
        return d.keys.filter { !$0.contains(".") && !skip.contains($0) && !$0.hasPrefix("NS") && !$0.hasPrefix("Apple") && !$0.hasPrefix("AK") }.sorted()
    }

    private static func settingsJson(_ withMaps: Bool) -> [String: Any] {
        var prefs: [String: Any] = [:]
        var settings: [String: Any] = [:]
        let d = UserDefaults.standard
        for k in settingKeys() {
            let o = d.object(forKey: k)
            if let n = o as? NSNumber {
                if CFGetTypeID(n) == CFBooleanGetTypeID() { settings[k] = ["t": "b", "v": n.boolValue] }
                else if ["d", "f"].contains(String(cString: n.objCType)) { settings[k] = ["t": "f", "v": n.doubleValue] }
                else { settings[k] = ["t": "i", "v": n.intValue] }
            } else if let v = o as? String { settings[k] = ["t": "s", "v": v] }
        }
        prefs["settings"] = settings
        for (name, key) in listKeys { prefs[name] = ["list": ["t": "s", "v": d.string(forKey: key) ?? "[]"]] }
        return ["app": "BlindExplorer", "version": AppInfo.version, "created": Int64(Date().timeIntervalSince1970 * 1000), "maps": withMaps, "prefs": prefs]
    }

    private static func favoritesCount() -> Int { JsonStore.load("favorites.list").count }

    /// The file name to suggest: .json without maps, .zip with them.
    static func fileName(_ date: String, withMaps: Bool) -> String { tr("BlindExplorer backup %1$s", date) + (withMaps ? ".zip" : ".json") }

    /// Writes the backup to a new file in the temporary folder, ready to save where you choose. Returns it and a summary.
    static func export(withMaps: Bool, progress: @escaping (String) -> Void) throws -> (URL, String) {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd"; f.locale = Locale(identifier: "en_US_POSIX")
        let out = FileManager.default.temporaryDirectory.appendingPathComponent(fileName(f.string(from: Date()), withMaps: withMaps))
        try? FileManager.default.removeItem(at: out)
        let json = try JSONSerialization.data(withJSONObject: settingsJson(withMaps), options: [.prettyPrinted, .sortedKeys])
        if !withMaps {
            try json.write(to: out)
            return (out, tr("Backed up %1$s favorites and your settings.", favoritesCount()))
        }
        let zip = try ZipWriter(out)
        try zip.add("backup.json", data: json)
        let files = mapFiles()
        let total = max(1, files.reduce(0) { $0 + size($1) })
        var done: Int64 = 0, shown = -1
        for m in files {
            try zip.add("maps/\(m.lastPathComponent)", file: m) { n in
                done += n
                let pct = Int(done * 100 / total)
                if pct != shown { shown = pct; progress(tr("Backing up maps: %1$s percent.", pct)) }
            }
        }
        try zip.finish()
        return (out, tr("Backed up %1$s favorites and your settings", favoritesCount()) + tr(", with %1$s maps.", files.count / 2))
    }

    /// Puts saved settings back; favorites are added to yours. Returns how many favorites were added.
    private static func restorePrefs(_ all: [String: Any]) -> Int {
        var added = 0
        let d = UserDefaults.standard
        for name in files {
            guard let o = all[name] as? [String: Any] else { continue }
            if name == "favorites" {
                var mine = JsonStore.load("favorites.list")
                let theirsText = (o["list"] as? [String: Any])?["v"] as? String ?? "[]"
                let theirs = (try? JSONSerialization.jsonObject(with: Data(theirsText.utf8)) as? [[String: Any]]) ?? []
                for f in theirs {
                    func num(_ x: Any?) -> Double { (x as? NSNumber)?.doubleValue ?? 0 }
                    let dup = mine.contains { h in (h["name"] as? String) == (f["name"] as? String) && abs(num(h["lat"]) - num(f["lat"])) < 0.00005 && abs(num(h["lon"]) - num(f["lon"])) < 0.00005 }
                    if !dup { mine.append(f); added += 1 }
                }
                JsonStore.save("favorites.list", mine)
                continue
            }
            if let key = listKeys[name] {
                d.set((o["list"] as? [String: Any])?["v"] as? String ?? "[]", forKey: key)
                continue
            }
            for k in settingKeys() { d.removeObject(forKey: k) }
            for (k, raw) in o {
                guard let v = raw as? [String: Any] else { continue }
                switch v["t"] as? String {
                case "b": d.set((v["v"] as? NSNumber)?.boolValue ?? false, forKey: k)
                case "i", "l": d.set((v["v"] as? NSNumber)?.intValue ?? 0, forKey: k)
                case "f": d.set((v["v"] as? NSNumber)?.doubleValue ?? 0, forKey: k)
                case "s": d.set(v["v"] as? String ?? "", forKey: k)
                default: break
                }
            }
        }
        return added
    }

    /// Reads a backup. Returns a summary; BlindExplorer then needs to start again.
    static func `import`(_ from: URL, progress: @escaping (String) -> Void) throws -> String {
        let h = try FileHandle(forReadingFrom: from)
        let first = h.readData(ofLength: 1).first
        try? h.close()
        if first == UInt8(ascii: "{") {
            let o = (try JSONSerialization.jsonObject(with: Data(contentsOf: from)) as? [String: Any]) ?? [:]
            guard o["app"] as? String == "BlindExplorer" else { throw RouteError(tr("that isn't a BlindExplorer backup")) }
            let added = restorePrefs(o["prefs"] as? [String: Any] ?? [:])
            return tr("Restored your settings and added %1$s favorites.", added)
        }
        let zip = try ZipReader(from)
        guard let about = zip.entries.first(where: { $0.name == "backup.json" }),
              let o = try JSONSerialization.jsonObject(with: try zip.data(about)) as? [String: Any], o["app"] as? String == "BlindExplorer" else {
            throw RouteError(tr("that isn't a BlindExplorer backup"))
        }
        let added = restorePrefs(o["prefs"] as? [String: Any] ?? [:])
        var staged: [(URL, URL)] = []
        var maps = 0
        for e in zip.entries where e.name.hasPrefix("maps/") && !e.name.hasSuffix("/") {
            let name = (e.name as NSString).lastPathComponent
            guard name.hasSuffix(".db") || name.hasSuffix(".tar") else { continue }
            let part = Offline.shared.mapsDir.appendingPathComponent("\(name).restore")
            progress(tr("Restoring map %1$s.", name))
            try zip.extract(e, to: part)
            staged.append((part, Offline.shared.mapsDir.appendingPathComponent(name)))
            if name.hasSuffix(".db") { maps += 1 }
        }
        // Only once the whole backup has been read do restored maps replace the ones here.
        if !staged.isEmpty {
            Offline.shared.installed.map(\.id).forEach { Offline.shared.close($0) }
            for (part, dest) in staged { try? FileManager.default.removeItem(at: dest); try FileManager.default.moveItem(at: part, to: dest) }
        }
        return tr("Restored your settings, added %1$s favorites", added) + (maps > 0 ? tr(", and restored %1$s maps.", maps) : ".")
    }
}

// ---- A small zip writer and reader, enough for backups: stored entries when writing (maps don't compress
// much and are large); stored and deflated entries when reading, as the Android app writes them; ZIP64 for
// large maps. ----

private extension Data {
    mutating func le16(_ v: UInt16) { var x = v.littleEndian; Swift.withUnsafeBytes(of: &x) { append(contentsOf: $0) } }
    mutating func le32(_ v: UInt32) { var x = v.littleEndian; Swift.withUnsafeBytes(of: &x) { append(contentsOf: $0) } }
    mutating func le64(_ v: UInt64) { var x = v.littleEndian; Swift.withUnsafeBytes(of: &x) { append(contentsOf: $0) } }
    func u16(_ at: Int) -> UInt16 { UInt16(self[startIndex + at]) | UInt16(self[startIndex + at + 1]) << 8 }
    func u32(_ at: Int) -> UInt32 { UInt32(u16(at)) | UInt32(u16(at + 2)) << 16 }
    func u64(_ at: Int) -> UInt64 { UInt64(u32(at)) | UInt64(u32(at + 4)) << 32 }
}

private enum CRC32 {
    static let table: [UInt32] = (0..<256).map { i -> UInt32 in
        var c = UInt32(i)
        for _ in 0..<8 { c = c & 1 != 0 ? 0xEDB88320 ^ (c >> 1) : c >> 1 }
        return c
    }
    static func update(_ crc: UInt32, _ d: UnsafeRawBufferPointer) -> UInt32 {
        var c = ~crc
        for b in d { c = table[Int((c ^ UInt32(b)) & 0xff)] ^ (c >> 8) }
        return ~c
    }
}

final class ZipWriter {
    private let h: FileHandle
    private var central = Data()
    private var count: UInt64 = 0

    init(_ url: URL) throws {
        FileManager.default.createFile(atPath: url.path, contents: nil)
        h = try FileHandle(forWritingTo: url)
    }

    private func entry(_ name: String, size: UInt64, crc: UInt32, offset: UInt64) {
        let n = Data(name.utf8)
        var extra = Data()
        extra.le16(1); extra.le16(24); extra.le64(size); extra.le64(size); extra.le64(offset)
        central.le32(0x02014b50); central.le16(45); central.le16(45); central.le16(0x0800); central.le16(0)
        central.le16(0); central.le16(0); central.le32(crc)
        central.le32(0xFFFFFFFF); central.le32(0xFFFFFFFF)
        central.le16(UInt16(n.count)); central.le16(UInt16(extra.count)); central.le16(0); central.le16(0); central.le16(0)
        central.le32(0); central.le32(0xFFFFFFFF)
        central.append(n); central.append(extra)
        count += 1
    }

    private func local(_ name: String) throws -> UInt64 {
        let offset = try h.offset()
        let n = Data(name.utf8)
        var l = Data()
        // Sizes and checksum follow the data in a ZIP64 descriptor (bit 3), since a map's checksum is worked out as it's written.
        var extra = Data(); extra.le16(1); extra.le16(16); extra.le64(0); extra.le64(0)
        l.le32(0x04034b50); l.le16(45); l.le16(0x0808); l.le16(0); l.le16(0); l.le16(0)
        l.le32(0); l.le32(0xFFFFFFFF); l.le32(0xFFFFFFFF); l.le16(UInt16(n.count)); l.le16(UInt16(extra.count))
        l.append(n); l.append(extra)
        h.write(l)
        return offset
    }

    private func descriptor(_ crc: UInt32, _ size: UInt64) {
        var d = Data(); d.le32(0x08074b50); d.le32(crc); d.le64(size); d.le64(size); h.write(d)
    }

    func add(_ name: String, data: Data) throws {
        let offset = try local(name)
        let crc = data.withUnsafeBytes { CRC32.update(0, $0) }
        h.write(data)
        descriptor(crc, UInt64(data.count))
        entry(name, size: UInt64(data.count), crc: crc, offset: offset)
    }

    func add(_ name: String, file: URL, progress: (Int64) -> Void) throws {
        let offset = try local(name)
        let input = try FileHandle(forReadingFrom: file)
        defer { try? input.close() }
        var crc: UInt32 = 0, size: UInt64 = 0
        while true {
            let chunk = input.readData(ofLength: 1 << 20)
            if chunk.isEmpty { break }
            crc = chunk.withUnsafeBytes { CRC32.update(crc, $0) }
            h.write(chunk); size += UInt64(chunk.count)
            progress(Int64(chunk.count))
        }
        descriptor(crc, size)
        entry(name, size: size, crc: crc, offset: offset)
    }

    func finish() throws {
        let cdStart = try h.offset()
        h.write(central)
        let cdEnd = try h.offset()
        var e = Data()
        // ZIP64 end of central directory, its locator, then the classic end record.
        e.le32(0x06064b50); e.le64(44); e.le16(45); e.le16(45); e.le32(0); e.le32(0)
        e.le64(count); e.le64(count); e.le64(UInt64(central.count)); e.le64(cdStart)
        e.le32(0x07064b50); e.le32(0); e.le64(cdEnd); e.le32(1)
        e.le32(0x06054b50); e.le16(0); e.le16(0); e.le16(0xFFFF); e.le16(0xFFFF)
        e.le32(0xFFFFFFFF); e.le32(0xFFFFFFFF); e.le16(0)
        h.write(e)
        try h.close()
    }
}

final class ZipReader {
    struct Entry { let name: String; let method: UInt16; let compressed: UInt64; let size: UInt64; let offset: UInt64 }
    private let h: FileHandle
    private(set) var entries: [Entry] = []

    init(_ url: URL) throws {
        h = try FileHandle(forReadingFrom: url)
        let len = try h.seekToEnd()
        let tailLen = min(len, 65_557)
        try h.seek(toOffset: len - tailLen)
        let tail = h.readData(ofLength: Int(tailLen))
        guard let eocd = stride(from: tail.count - 22, through: 0, by: -1).first(where: { tail.u32($0) == 0x06054b50 }) else { throw RouteError(tr("that isn't a BlindExplorer backup")) }
        var cdOffset = UInt64(tail.u32(eocd + 16)), cdCount = UInt64(tail.u16(eocd + 10))
        if eocd >= 20, tail.u32(eocd - 20) == 0x07064b50 {
            try h.seek(toOffset: tail.u64(eocd - 12))
            let z = h.readData(ofLength: 56)
            if z.count == 56, z.u32(0) == 0x06064b50 { cdCount = z.u64(32); cdOffset = z.u64(48) }
        }
        try h.seek(toOffset: cdOffset)
        for _ in 0..<cdCount {
            let head = h.readData(ofLength: 46)
            guard head.count == 46, head.u32(0) == 0x02014b50 else { break }
            let nameLen = Int(head.u16(28)), extraLen = Int(head.u16(30)), commentLen = Int(head.u16(32))
            let name = String(data: h.readData(ofLength: nameLen), encoding: .utf8) ?? ""
            let extra = h.readData(ofLength: extraLen)
            _ = h.readData(ofLength: commentLen)
            var size = UInt64(head.u32(24)), comp = UInt64(head.u32(20)), off = UInt64(head.u32(42))
            var i = 0
            while i + 4 <= extra.count {
                let id = extra.u16(i), n = Int(extra.u16(i + 2))
                if id == 1 {
                    var j = i + 4
                    if size == 0xFFFFFFFF { size = extra.u64(j); j += 8 }
                    if comp == 0xFFFFFFFF { comp = extra.u64(j); j += 8 }
                    if off == 0xFFFFFFFF { off = extra.u64(j) }
                }
                i += 4 + n
            }
            entries.append(Entry(name: name, method: head.u16(10), compressed: comp, size: size, offset: off))
        }
    }

    private func dataStart(_ e: Entry) throws -> UInt64 {
        try h.seek(toOffset: e.offset)
        let l = h.readData(ofLength: 30)
        return e.offset + 30 + UInt64(l.u16(26)) + UInt64(l.u16(28))
    }

    func data(_ e: Entry) throws -> Data {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: tmp) }
        try extract(e, to: tmp)
        return try Data(contentsOf: tmp)
    }

    func extract(_ e: Entry, to dest: URL) throws {
        try h.seek(toOffset: try dataStart(e))
        FileManager.default.createFile(atPath: dest.path, contents: nil)
        let out = try FileHandle(forWritingTo: dest)
        defer { try? out.close() }
        var left = e.compressed
        if e.method == 0 {
            while left > 0 { let c = h.readData(ofLength: Int(min(left, 1 << 20))); if c.isEmpty { break }; out.write(c); left -= UInt64(c.count) }
            return
        }
        guard e.method == 8 else { throw RouteError(tr("that isn't a BlindExplorer backup")) }
        let chunk = 1 << 16
        let dst = UnsafeMutablePointer<UInt8>.allocate(capacity: chunk)
        defer { dst.deallocate() }
        var stream = compression_stream(dst_ptr: dst, dst_size: chunk, src_ptr: UnsafePointer(dst), src_size: 0, state: nil)
        guard compression_stream_init(&stream, COMPRESSION_STREAM_DECODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else { throw RouteError("inflate") }
        defer { compression_stream_destroy(&stream) }
        var finished = false
        while !finished {
            let data = left > 0 ? h.readData(ofLength: Int(min(left, UInt64(chunk)))) : Data()
            left -= UInt64(data.count)
            let last = left == 0
            try data.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
                stream.src_ptr = raw.bindMemory(to: UInt8.self).baseAddress ?? UnsafePointer(dst)
                stream.src_size = raw.count
                repeat {
                    stream.dst_ptr = dst; stream.dst_size = chunk
                    let status = compression_stream_process(&stream, last ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
                    let produced = chunk - stream.dst_size
                    if produced > 0 { out.write(Data(bytes: dst, count: produced)) }
                    if status == COMPRESSION_STATUS_END { finished = true; return }
                    if status != COMPRESSION_STATUS_OK { throw RouteError("inflate") }
                } while stream.src_size > 0 || stream.dst_size == 0
            }
            if last && !finished && data.isEmpty { break }
        }
    }
}
