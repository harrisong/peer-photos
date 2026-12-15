import XCTest
@testable import PeerPhotos

final class PeopleIndexTests: XCTestCase {
    @MainActor func testBundledFaceRecognitionGroupsAndNamesOriginals() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(newID())
        let library = try Library(storageDirectory: directory); let recognizer = FaceRecognizer(); recognizer.start()
        defer { recognizer.stop(); try? FileManager.default.removeItem(at: directory) }
        var ids: [String] = []
        for name in ["face-gps", "face-gps-rotated", "other-face"] {
            let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: name, withExtension: "jpg")); let bytes = try Data(contentsOf: url); let id = PeerPhotosCrypto.hash(bytes); ids.append(id)
            try library.importPhoto(bytes: bytes, fileName: name + ".jpg", albumID: nil)
            let insights = analyzeImage(library.original(id)); XCTAssertFalse(insights.faces.isEmpty)
            try library.changePhoto(id) { $0.insights = insights }; try library.prepareFaces(id)
            let index = try XCTUnwrap(library.snapshot.photos[id]?.faceIndex); var descriptors: [String: String] = [:]
            for face in index.faces { let crop = try XCTUnwrap(faceCrop(library.original(id), box: face.box)); descriptors[face.id] = try await recognizer.describe(crop) }
            try library.applyFaceEmbeddings(id, generation: index.generation, descriptors: descriptors, error: nil)
        }
        let first = library.snapshot.photos[ids[0]]!.faceIndex!.faces[0]; let second = library.snapshot.photos[ids[1]]!.faceIndex!.faces[0]
        XCTAssertEqual(first.personId, second.personId)
        XCTAssertNotEqual(first.personId, library.snapshot.photos[ids[2]]!.faceIndex!.faces[0].personId)
        try library.renamePerson(first.personId, name: "Casey")
        let reopened = try Library(storageDirectory: directory); XCTAssertEqual(reopened.snapshot.people?[first.personId]?.name, "Casey")
        try library.assignFace(ids[1], faceID: second.id, personID: nil, name: "Robin")
        XCTAssertNotEqual(first.personId, library.snapshot.photos[ids[1]]!.faceIndex!.faces[0].personId)
    }
}
