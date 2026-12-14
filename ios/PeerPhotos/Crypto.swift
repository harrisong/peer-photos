import Foundation
#if canImport(CryptoKit)
import CryptoKit
import Security
#else
import Crypto
#endif

enum PeerPhotosCrypto {
    static func randomHex(bytes: Int = 32) throws -> String {
#if canImport(Security)
        var data = Data(count: bytes)
        let result = data.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, bytes, $0.baseAddress!) }
        try check(result == errSecSuccess, "Secure randomness unavailable")
        return data.hex
#else
        var generator = SystemRandomNumberGenerator()
        return Data((0..<bytes).map { _ in UInt8.random(in: 0...255, using: &generator) }).hex
#endif
    }
    static func hash(_ data: Data) -> String { Data(SHA256.hash(data: data)).hex }
    static func hmac(key: Data, data: Data) -> Data { Data(HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key))) }
    static func sessionKey(secret: String, clientNonce: String, serverNonce: String, direction: String) throws -> Data {
        let prk = hmac(key: try Data(hex: clientNonce + serverNonce), data: try Data(hex: secret))
        return hmac(key: prk, data: Data("peerphotos-v1/\(direction)".utf8) + Data([1]))
    }
    static func proof(secret: String, role: String, albumID: String, clientNonce: String, serverNonce: String) throws -> String {
        hmac(key: try Data(hex: secret), data: Data("peerphotos-v1|\(role)|\(albumID)|\(clientNonce)|\(serverNonce)".utf8)).hex
    }
    static func equalHex(_ a: String, _ b: String) -> Bool {
        guard let left = try? Data(hex: a), let right = try? Data(hex: b), left.count == right.count else { return false }
        var difference: UInt8 = 0
        for (x, y) in zip(left, right) { difference |= x ^ y }
        return difference == 0
    }
    static func nonce(_ sequence: UInt64) throws -> AES.GCM.Nonce {
        var big = sequence.bigEndian
        let data = Data(repeating: 0, count: 4) + withUnsafeBytes(of: &big) { Data($0) }
        return try AES.GCM.Nonce(data: data)
    }
    static func seal(key: Data, sequence: UInt64, plain: Data) throws -> Data {
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: nonce(sequence), authenticating: Data("peerphotos-v1".utf8))
        // CryptoKit may return a Data slice whose startIndex is 12 (the nonce
        // offset in its combined buffer). Normalize the outgoing record.
        var record = Data()
        record.append(box.ciphertext)
        record.append(box.tag)
        return record
    }
    static func open(key: Data, sequence: UInt64, sealed: Data) throws -> Data {
        try check(sealed.count >= 16)
        let box = try AES.GCM.SealedBox(nonce: nonce(sequence), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: Data("peerphotos-v1".utf8))
    }
}
extension Data {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
    init(hex: String) throws {
        try check(hex.count % 2 == 0 && hex.range(of: "^[a-f0-9]*$", options: .regularExpression) != nil)
        var bytes: [UInt8] = []; var index = hex.startIndex
        while index < hex.endIndex { let end = hex.index(index, offsetBy: 2); bytes.append(UInt8(hex[index..<end], radix: 16)!); index = end }
        self.init(bytes)
    }
}
