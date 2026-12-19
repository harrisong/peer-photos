// swift-tools-version: 5.9
import PackageDescription

// Exercises the exact Swift models/cryptography used by the iOS app on macOS
// and Linux. The full SwiftUI/Network.framework application requires Xcode.
let package = Package(
    name: "PeerPhotosProtocol",
    platforms: [.macOS(.v13)],
    products: [.library(name: "PeerPhotosCore", targets: ["PeerPhotosCore"])],
    dependencies: [.package(url: "https://github.com/apple/swift-crypto.git", from: "3.12.3")],
    targets: [
        .target(name: "PeerPhotosCore", dependencies: [.product(name: "Crypto", package: "swift-crypto")], path: "ios/PeerPhotos", exclude: ["PeerPhotosApp.swift", "Views.swift", "Library.swift", "MediaInsights.swift", "SemanticTags.swift", "PeopleView.swift", "FaceRecognizer.swift", "PlacesView.swift", "PhoneTimeline.swift", "TrysteroTransport.swift", "NearbySync.swift", "LocalSignalingServer.swift", "AutomaticSync.swift", "AddPeopleView.swift", "NetworkTransport.swift", "ManagedWebRtc.swift", "InternetSettingsView.swift", "Info.plist", "Assets.xcassets"], sources: ["Models.swift", "People.swift", "Crypto.swift", "SyncInterfaces.swift", "PeerSession.swift", "Relay.swift", "RelayTransport.swift", "ManagedConfig.swift", "PeerByteStream.swift"]),
        .testTarget(name: "PeerPhotosCoreTests", dependencies: ["PeerPhotosCore"], path: "protocol/swift-tests")
    ]
)
