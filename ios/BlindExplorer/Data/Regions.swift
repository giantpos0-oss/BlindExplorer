import Foundation
import Compression

/// A region offered for download: a street database plus routing tiles.
struct RegionInfo: Identifiable, Hashable {
    let id: String, name: String, group: String
    let dbUrl: URL, dbSize: Int64, tilesUrl: URL, tilesSize: Int64, built: String
    let minLat: Double, minLon: Double, maxLat: Double, maxLon: Double
    var totalSize: Int64 { dbSize + tilesSize }
    func covers(_ p: LatLon) -> Bool { (minLat...maxLat).contains(p.lat) && (minLon...maxLon).contains(p.lon) }
}

/// The offline map catalog and downloads: the same maps, built monthly from OpenStreetMap by the
/// BlindExplorer repo's maps workflow, that the Android app uses.
@MainActor
final class Regions: ObservableObject {
    static let shared = Regions()
    static let catalogURL = URL(string: "https://github.com/giantpos0-oss/BlindExplorer/releases/download/maps/regions.json")!

    @Published var catalog: [RegionInfo] = []
    @Published var status = ""
    /// Download progress by region id, 0 to 1.
    @Published var progress: [String: Double] = [:]
    @Published var installedIds: Set<String> = []

    private init() { refreshInstalled() }

    func dbFile(_ id: String) -> URL { Offline.shared.mapsDir.appendingPathComponent("\(id).db") }
    func tilesFile(_ id: String) -> URL { Offline.shared.mapsDir.appendingPathComponent("\(id).tar") }
    func isInstalled(_ id: String) -> Bool { installedIds.contains(id) }
    /// When the installed copy of a map was built, from its own database.
    func installedBuilt(_ id: String) -> String? { Offline.shared.installed.first { $0.id == id }?.meta["built"] }
    func hasUpdate(_ r: RegionInfo) -> Bool { isInstalled(r.id) && (installedBuilt(r.id) ?? "") < r.built }

    func refreshInstalled() {
        installedIds = Set(Offline.shared.installed.map(\.id).filter {
            FileManager.default.fileExists(atPath: tilesFile($0).path) })
    }

    func loadCatalog() async {
        status = tr("Loading the list of maps.")
        do {
            var req = URLRequest(url: Regions.catalogURL)
            req.setValue("BlindExplorer (iOS; https://github.com/giantpos0-oss/BlindExplorer)", forHTTPHeaderField: "User-Agent")
            req.cachePolicy = .reloadIgnoringLocalCacheData
            let (data, _) = try await URLSession.shared.data(for: req)
            let root = try JSONSerialization.jsonObject(with: data) as? [String: Any]
            let arr = root?["regions"] as? [[String: Any]] ?? []
            catalog = arr.compactMap { o in
                guard let id = o["id"] as? String, let name = o["name"] as? String,
                      let db = o["db"] as? [String: Any], let tiles = o["tiles"] as? [String: Any],
                      let dbUrl = (db["url"] as? String).flatMap(URL.init(string:)),
                      let tilesUrl = (tiles["url"] as? String).flatMap(URL.init(string:)),
                      let box = o["bbox"] as? [Double], box.count == 4 else { return nil }
                return RegionInfo(id: id, name: name, group: o["group"] as? String ?? "",
                                  dbUrl: dbUrl, dbSize: (db["size"] as? NSNumber)?.int64Value ?? 0,
                                  tilesUrl: tilesUrl, tilesSize: (tiles["size"] as? NSNumber)?.int64Value ?? 0,
                                  built: o["built"] as? String ?? "",
                                  minLat: box[0], minLon: box[1], maxLat: box[2], maxLon: box[3])
            }.sorted { ($0.group, $0.name) < ($1.group, $1.name) }
            status = catalog.isEmpty ? tr("No maps are published yet.") : ""
        } catch {
            status = tr("Couldn't load the list of maps. Check your internet connection.")
        }
    }

    /// Updates every map with a newer build: on Wi-Fi straight away, otherwise just says so.
    func updateInstalled(unmetered: Bool, say: (String) -> Void) async {
        await loadCatalog()
        for r in catalog.filter({ hasUpdate($0) }) {
            if !unmetered { say(tr("A newer %1$s map is ready. Update it on Wi-Fi, or in Settings and help, Map manager.", r.name)); continue }
            say(tr("Updating the %1$s map. You can keep using BlindExplorer.", r.name))
            do { try await download(r); say(tr("The %1$s map is updated.", r.name)) }
            catch { say(tr("The %1$s map didn't update. BlindExplorer will try again next time it starts.", r.name)) }
        }
    }

    /// Downloads and unpacks a region. Throws on failure; partial files are removed.
    func download(_ r: RegionInfo) async throws {
        progress[r.id] = 0
        defer { progress[r.id] = nil }
        let total = Double(max(1, r.totalSize))
        let dbPart = Offline.shared.mapsDir.appendingPathComponent("\(r.id).db.part")
        let tilesPart = Offline.shared.mapsDir.appendingPathComponent("\(r.id).tar.part")
        defer { try? FileManager.default.removeItem(at: dbPart); try? FileManager.default.removeItem(at: tilesPart) }
        try await fetchGz(r.dbUrl, to: dbPart) { done in self.progress[r.id] = min(0.99, Double(done) / total) }
        let dbDone = Double(r.dbSize)
        try await fetchGz(r.tilesUrl, to: tilesPart) { done in self.progress[r.id] = min(0.99, (dbDone + Double(done)) / total) }
        let fm = FileManager.default
        try? fm.removeItem(at: dbFile(r.id)); try? fm.removeItem(at: tilesFile(r.id))
        try fm.moveItem(at: dbPart, to: dbFile(r.id))
        try fm.moveItem(at: tilesPart, to: tilesFile(r.id))
        Offline.shared.reload()
        await StreetMap.shared.clear()
        refreshInstalled()
    }

    func delete(_ id: String) async {
        try? FileManager.default.removeItem(at: dbFile(id))
        try? FileManager.default.removeItem(at: tilesFile(id))
        Offline.shared.reload()
        await StreetMap.shared.clear()
        refreshInstalled()
    }

    /// Downloads a .gz file, reporting compressed bytes received, then unpacks it to [dest].
    private func fetchGz(_ url: URL, to dest: URL, onBytes: @escaping @MainActor (Int64) -> Void) async throws {
        let watcher = DownloadProgress { n in Task { @MainActor in onBytes(n) } }
        var req = URLRequest(url: url)
        req.setValue("BlindExplorer (iOS; https://github.com/giantpos0-oss/BlindExplorer)", forHTTPHeaderField: "User-Agent")
        let (tmp, resp) = try await URLSession.shared.download(for: req, delegate: watcher)
        defer { try? FileManager.default.removeItem(at: tmp) }
        if let h = resp as? HTTPURLResponse, !(200...299).contains(h.statusCode) {
            throw NSError(domain: "Regions", code: h.statusCode, userInfo: [NSLocalizedDescriptionKey: tr("Download failed, error %1$s", h.statusCode)])
        }
        try await Task.detached(priority: .utility) { try Gunzip.file(tmp, to: dest) }.value
    }

    static func sizeWords(_ bytes: Int64) -> String {
        bytes >= 1_000_000_000 ? tr("%1$s gigabytes", String(format: "%.1f", Double(bytes) / 1e9)) : tr("%1$s megabytes", bytes / 1_000_000)
    }
}

/// Reports how many bytes of a download have arrived.
final class DownloadProgress: NSObject, URLSessionTaskDelegate, URLSessionDownloadDelegate {
    private let onBytes: (Int64) -> Void
    init(_ onBytes: @escaping (Int64) -> Void) { self.onBytes = onBytes }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) { onBytes(totalBytesWritten) }
    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
}

/// Unpacks a gzip file with Apple's Compression framework: the gzip header is skipped, then the raw
/// deflate stream inside is inflated in chunks, so even a large map never has to fit in memory.
enum Gunzip {
    static func file(_ src: URL, to dest: URL) throws {
        let input = try FileHandle(forReadingFrom: src)
        defer { try? input.close() }
        FileManager.default.createFile(atPath: dest.path, contents: nil)
        let output = try FileHandle(forWritingTo: dest)
        defer { try? output.close() }

        // The gzip header: 10 bytes, then optional extra field, file name, comment and header checksum.
        var head = input.readData(ofLength: 10)
        guard head.count == 10, head[0] == 0x1f, head[1] == 0x8b else { throw NSError(domain: "Gunzip", code: 1) }
        let flags = head[3]
        var skip = 10
        func byte() -> UInt8? { let d = input.readData(ofLength: 1); skip += d.count; return d.first }
        if flags & 4 != 0 { let x = input.readData(ofLength: 2); skip += 2; let n = Int(x[0]) | Int(x[1]) << 8; _ = input.readData(ofLength: n); skip += n }
        if flags & 8 != 0 { while let b = byte(), b != 0 {} }
        if flags & 16 != 0 { while let b = byte(), b != 0 {} }
        if flags & 2 != 0 { _ = input.readData(ofLength: 2); skip += 2 }
        head.removeAll()

        let chunk = 1 << 16
        let dst = UnsafeMutablePointer<UInt8>.allocate(capacity: chunk)
        defer { dst.deallocate() }
        var stream = compression_stream(dst_ptr: dst, dst_size: chunk, src_ptr: UnsafePointer(dst), src_size: 0, state: nil)
        guard compression_stream_init(&stream, COMPRESSION_STREAM_DECODE, COMPRESSION_ZLIB) == COMPRESSION_STATUS_OK else {
            throw NSError(domain: "Gunzip", code: 2)
        }
        defer { compression_stream_destroy(&stream) }
        var finished = false
        while !finished {
            let data = input.readData(ofLength: chunk)
            let last = data.isEmpty
            try data.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
                stream.src_ptr = raw.bindMemory(to: UInt8.self).baseAddress ?? UnsafePointer(dst)
                stream.src_size = raw.count
                repeat {
                    stream.dst_ptr = dst; stream.dst_size = chunk
                    let status = compression_stream_process(&stream, last ? Int32(COMPRESSION_STREAM_FINALIZE.rawValue) : 0)
                    let produced = chunk - stream.dst_size
                    if produced > 0 { output.write(Data(bytes: dst, count: produced)) }
                    switch status {
                    case COMPRESSION_STATUS_END: finished = true; return
                    case COMPRESSION_STATUS_OK: break
                    default: throw NSError(domain: "Gunzip", code: 3)
                    }
                } while stream.src_size > 0 || stream.dst_size == 0
            }
            if last && !finished { throw NSError(domain: "Gunzip", code: 4) }
        }
    }
}
