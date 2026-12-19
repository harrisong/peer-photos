import Foundation

let faceEmbeddingModel = "faceapi-128-v1"
struct Person: Codable, Identifiable { var id: String; var name = ""; var createdAt = nowMillis() }
struct IndexedFace: Codable, Identifiable { var id: String; var box: FaceBox; var personId: String; var embedding: String? = nil; var manual = false }
struct FaceIndex: Codable { var generation = newID(); var model = faceEmbeddingModel; var faces: [IndexedFace]; var status = "pending"; var error: String? = nil }

enum People {
    static func embedding(_ encoded: String?) -> [Double]? {
        guard let encoded, encoded.count == 684, let data = Data(base64Encoded: encoded), data.count == 512 else { return nil }
        let bytes = [UInt8](data)
        let vector = stride(from: 0, to: 512, by: 4).map { offset -> Double in
            let bits = UInt32(bytes[offset]) | UInt32(bytes[offset + 1]) << 8 | UInt32(bytes[offset + 2]) << 16 | UInt32(bytes[offset + 3]) << 24
            return Double(Float(bitPattern: bits))
        }
        let norm = vector.reduce(0) { $0 + $1 * $1 }
        return vector.allSatisfy { $0.isFinite && abs($0) <= 2 } && (0.01...64).contains(norm) ? vector : nil
    }
    static func bestMatch(_ vector: [Double], samples: [String: [[Double]]], excluding: Set<String> = []) -> String? {
        let ranked: [(String, Double)] = samples.compactMap { id, examples in
            guard !excluding.contains(id) else { return nil }
            let distances = examples.prefix(8).map { example in sqrt(zip(vector, example).reduce(0) { $0 + ($1.0 - $1.1) * ($1.0 - $1.1) }) }.sorted().prefix(3)
            guard let nearest = distances.first else { return nil }
            return (id, (nearest + distances.reduce(0, +) / Double(distances.count)) / 2)
        }.sorted { $0.1 == $1.1 ? $0.0 < $1.0 : $0.1 < $1.1 }
        guard let best = ranked.first, best.1 <= 0.50, ranked.count == 1 || ranked[1].1 - best.1 >= 0.06 else { return nil }
        return best.0
    }
    static func prepare(_ catalog: inout Catalog, photoID: String) {
        guard var photo = catalog.photos[photoID], photo.faceIndex == nil, photo.trashedAt == nil else { return }
        let faces = (photo.insights?.faces ?? []).filter(\.valid).prefix(32).map { IndexedFace(id: newID(), box: $0, personId: newID()) }
        guard !faces.isEmpty else { return }
        if catalog.people == nil { catalog.people = [:] }
        for face in faces { catalog.people?[face.personId] = Person(id: face.personId) }
        photo.faceIndex = FaceIndex(faces: faces); catalog.photos[photoID] = photo
    }
    static func apply(_ catalog: inout Catalog, photoID: String, generation: String, descriptors: [String: String], error: String? = nil) {
        guard var photo = catalog.photos[photoID], var index = photo.faceIndex, index.generation == generation, index.model == faceEmbeddingModel, index.status == "pending", photo.trashedAt == nil else { return }
        var samples: [String: [[Double]]] = [:]
        var existing: [IndexedFace] = []
        for other in catalog.photos.values {
            guard other.id != photoID, other.trashedAt == nil, let otherIndex = other.faceIndex, otherIndex.model == faceEmbeddingModel else { continue }
            existing.append(contentsOf: otherIndex.faces)
        }
        existing.sort { first, second in first.manual == second.manual ? first.id < second.id : first.manual }
        for face in existing {
            if catalog.people?[face.personId] != nil, let vector = embedding(face.embedding), (samples[face.personId]?.count ?? 0) < 8 { samples[face.personId, default: []].append(vector) }
        }
        var used = Set(index.faces.filter { $0.manual || $0.embedding != nil }.map(\.personId))
        for i in index.faces.indices {
            let encoded = descriptors[index.faces[i].id] ?? index.faces[i].embedding
            let vector = embedding(encoded)
            if !index.faces[i].manual && index.faces[i].embedding == nil, let vector { index.faces[i].personId = bestMatch(vector, samples: samples, excluding: used) ?? index.faces[i].personId }
            index.faces[i].embedding = vector == nil ? nil : encoded; used.insert(index.faces[i].personId)
        }
        index.status = error == nil ? "ready" : "error"; index.error = error?.limited(300)
        photo.faceIndex = index; catalog.photos[photoID] = photo; prune(&catalog)
    }
    static func consolidateDuplicates(_ catalog: inout Catalog) {
        var groups: [String: [(String, IndexedFace)]] = [:]
        for photo in catalog.photos.values {
            for face in photo.faceIndex?.faces ?? [] { groups[face.personId, default: []].append((photo.id, face)) }
        }
        var samples: [String: [[Double]]] = [:]
        for (id, rows) in groups.sorted(by: { $0.value.count == $1.value.count ? $0.key < $1.key : $0.value.count > $1.value.count }) {
            guard catalog.people?[id]?.name.isEmpty != false, !rows.contains(where: { $0.1.manual }) else { continue }
            let vectors = rows.sorted { $0.1.id < $1.1.id }.compactMap { photoID, face -> [Double]? in
                guard let photo = catalog.photos[photoID], photo.trashedAt == nil, photo.faceIndex?.model == faceEmbeddingModel, photo.faceIndex?.status == "ready" else { return nil }
                return embedding(face.embedding)
            }
            guard let vector = vectors.first else { continue }
            if vectors.count == rows.count {
                let excluded = Set(rows.flatMap { catalog.photos[$0.0]?.faceIndex?.faces.map(\.personId) ?? [] })
                if let match = bestMatch(vector, samples: samples, excluding: excluded),
                   vectors.dropFirst().allSatisfy({ bestMatch($0, samples: samples, excluding: excluded) == match }) {
                    for (photoID, face) in rows {
                        if let i = catalog.photos[photoID]?.faceIndex?.faces.firstIndex(where: { $0.id == face.id }) {
                            catalog.photos[photoID]?.faceIndex?.faces[i].personId = match
                        }
                    }
                    continue
                }
            }
            samples[id] = Array(vectors.prefix(8))
        }
        prune(&catalog)
    }
    static func rename(_ catalog: inout Catalog, personID: String, name: String) throws {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        try check(catalog.people?[personID] != nil, "Person no longer exists"); try check(!name.isEmpty, "Enter a name")
        catalog.people?[personID]?.name = name.limited(80)
        for id in catalog.photos.keys { guard var index = catalog.photos[id]?.faceIndex else { continue }
            for i in index.faces.indices where index.faces[i].personId == personID { index.faces[i].manual = true }
            catalog.photos[id]?.faceIndex = index
        }
    }
    static func assign(_ catalog: inout Catalog, photoID: String, faceID: String, personID: String?, name: String = "") throws {
        guard var photo = catalog.photos[photoID], var index = photo.faceIndex, let offset = index.faces.firstIndex(where: { $0.id == faceID }) else { throw PeerPhotosError("Face no longer exists") }
        if let personID { try check(catalog.people?[personID] != nil, "Person no longer exists") }
        let target = personID ?? newID()
        if catalog.people == nil { catalog.people = [:] }
        if personID == nil { catalog.people?[target] = Person(id: target, name: name.trimmingCharacters(in: .whitespacesAndNewlines).limited(80)) }
        index.faces[offset].personId = target; index.faces[offset].manual = true; photo.faceIndex = index; catalog.photos[photoID] = photo; prune(&catalog)
    }
    static func merge(_ catalog: inout Catalog, source: String, target: String) throws {
        try check(source != target && catalog.people?[source] != nil && catalog.people?[target] != nil, "Choose two different people")
        for id in catalog.photos.keys { guard var index = catalog.photos[id]?.faceIndex else { continue }
            for i in index.faces.indices where index.faces[i].personId == source || index.faces[i].personId == target { index.faces[i].personId = target; index.faces[i].manual = true }
            catalog.photos[id]?.faceIndex = index
        }
        catalog.people?.removeValue(forKey: source)
    }
    static func retry(_ catalog: inout Catalog, photoID: String) {
        guard var index = catalog.photos[photoID]?.faceIndex else { prepare(&catalog, photoID: photoID); return }
        index.generation = newID(); index.status = "pending"; index.error = nil; catalog.photos[photoID]?.faceIndex = index
    }
    static func prune(_ catalog: inout Catalog) {
        let used = Set(catalog.photos.values.flatMap { $0.faceIndex?.faces.map(\.personId) ?? [] })
        catalog.people = catalog.people?.filter { !$0.value.name.isEmpty || used.contains($0.key) }
    }
}
