import XCTest
@testable import PeerPhotosCore

final class PeopleTests: XCTestCase {
    private func vector(_ value: Float) -> String {
        var data = Data(); for _ in 0..<128 { var bits = value.bitPattern.littleEndian; withUnsafeBytes(of: &bits) { data.append(contentsOf: $0) } }; return data.base64EncodedString()
    }
    private func photo(_ id: String) -> Photo { Photo(info: PhotoInfo(id: id, fileName: "person.jpg", mimeType: "image/jpeg", width: 100, height: 100, size: 3, takenAt: 1700000000000, caption: ""), importedAt: 1, insights: MediaInsights(faces: [FaceBox(x: 0.1, y: 0.1, width: 0.2, height: 0.2)])) }
    func testAmbiguityAndInvalidVectors() throws {
        let a = try XCTUnwrap(People.embedding(vector(0.1))); let b = try XCTUnwrap(People.embedding(vector(0.11)))
        XCTAssertEqual(People.bestMatch(a, samples: ["a": [a]]), "a")
        XCTAssertNil(People.bestMatch(People.embedding(vector(0.105))!, samples: ["a": [a], "b": [b]]))
        XCTAssertNil(People.embedding(vector(.nan))); XCTAssertNil(People.embedding(vector(0)))
    }
    func testConsolidateExistingAutomaticDuplicates() {
        var catalog = Catalog(photos: ["a": photo("a"), "b": photo("b")])
        for id in ["a", "b"] {
            People.prepare(&catalog, photoID: id)
            catalog.photos[id]?.faceIndex?.status = "ready"
            catalog.photos[id]?.faceIndex?.faces[0].embedding = vector(0.1)
        }
        XCTAssertEqual(catalog.people?.count, 2)
        People.consolidateDuplicates(&catalog)
        XCTAssertEqual(catalog.people?.count, 1)
    }
    func testNamesCorrectionsAndDeletedPhotoCannotBeOverwrittenByMatching() throws {
        var catalog = Catalog(photos: ["a": photo("a"), "b": photo("b")])
        People.prepare(&catalog, photoID: "a"); let first = try XCTUnwrap(catalog.photos["a"]?.faceIndex)
        People.apply(&catalog, photoID: "a", generation: first.generation, descriptors: [first.faces[0].id: vector(0.1)])
        let person = catalog.photos["a"]!.faceIndex!.faces[0].personId
        try People.rename(&catalog, personID: person, name: "Casey")
        People.prepare(&catalog, photoID: "b"); let second = catalog.photos["b"]!.faceIndex!
        People.apply(&catalog, photoID: "b", generation: second.generation, descriptors: [second.faces[0].id: vector(0.11)])
        XCTAssertEqual(catalog.photos["b"]!.faceIndex!.faces[0].personId, person)
        try People.assign(&catalog, photoID: "b", faceID: second.faces[0].id, personID: nil, name: "Robin")
        let corrected = catalog.photos["b"]!.faceIndex!.faces[0].personId; People.retry(&catalog, photoID: "b")
        People.apply(&catalog, photoID: "b", generation: second.generation, descriptors: [second.faces[0].id: vector(0.1)])
        XCTAssertEqual(catalog.photos["b"]!.faceIndex!.status, "pending")
        People.apply(&catalog, photoID: "b", generation: catalog.photos["b"]!.faceIndex!.generation, descriptors: [second.faces[0].id: vector(0.1)])
        XCTAssertEqual(catalog.photos["b"]!.faceIndex!.faces[0].personId, corrected)
        try People.merge(&catalog, source: corrected, target: person)
        catalog.photos.removeValue(forKey: "b"); People.apply(&catalog, photoID: "b", generation: second.generation, descriptors: [:])
        XCTAssertNil(catalog.photos["b"]); XCTAssertEqual(catalog.people?[person]?.name, "Casey")
    }
    func testMergingPendingGroupsProtectsBothSides() throws {
        var catalog = Catalog(photos: ["a": photo("a"), "b": photo("b"), "c": photo("c")])
        People.prepare(&catalog, photoID: "c"); let reference = catalog.photos["c"]!.faceIndex!
        People.apply(&catalog, photoID: "c", generation: reference.generation, descriptors: [reference.faces[0].id: vector(0.1)])
        People.prepare(&catalog, photoID: "a"); People.prepare(&catalog, photoID: "b")
        let a = catalog.photos["a"]!.faceIndex!; let b = catalog.photos["b"]!.faceIndex!; let target = b.faces[0].personId
        try People.merge(&catalog, source: a.faces[0].personId, target: target)
        for (id, index) in [("a", a), ("b", b)] { People.apply(&catalog, photoID: id, generation: index.generation, descriptors: [index.faces[0].id: vector(0.1)]) }
        XCTAssertEqual(catalog.photos["a"]!.faceIndex!.faces[0].personId, target)
        XCTAssertEqual(catalog.photos["b"]!.faceIndex!.faces[0].personId, target)
    }
}
