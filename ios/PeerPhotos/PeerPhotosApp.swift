import SwiftUI

@MainActor final class AppModel: ObservableObject {
    let library: Library?
    let nearby: NearbySync?
    let insights: InsightIndexer?
    let error: String?
    init() {
        do { let library = try Library(); self.library = library; self.nearby = NearbySync(library: library); self.insights = InsightIndexer(library: library); error = nil }
        catch { library = nil; nearby = nil; insights = nil; self.error = error.localizedDescription }
    }
}

@main struct PeerPhotosApp: App {
    @StateObject private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase
    var body: some Scene {
        WindowGroup {
            Group {
                if let library = model.library, let nearby = model.nearby {
                    RootView().environmentObject(library).environmentObject(nearby)
                        .onAppear { nearby.start(); model.insights?.start() }
                } else { ContentUnavailableView("Couldn't open your library", systemImage: "externaldrive.badge.exclamationmark", description: Text(model.error ?? "Please restart PeerPhotos.")) }
            }
            .tint(Color(red: 0.30, green: 0.37, blue: 0.86))
            .onChange(of: scenePhase) { _, phase in
                if phase == .active { model.nearby?.start(); model.insights?.start() } else if phase == .background { model.nearby?.stop(); model.insights?.stop() }
                UIApplication.shared.isIdleTimerDisabled = phase == .active && (model.nearby?.busy ?? false)
            }
        }
    }
}
