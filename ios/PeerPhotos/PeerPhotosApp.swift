import SwiftUI
import BackgroundTasks

@MainActor final class AppModel: ObservableObject {
    let library: Library?
    let nearby: NearbySync?
    let insights: InsightIndexer?
    let error: String?
    private var foreground = false
    private var scheduledWindow = false
    private static let taskID = "app.peerphotos.album-sync"
    init() {
        do { let library = try Library(); self.library = library; self.nearby = NearbySync(library: library); self.insights = InsightIndexer(library: library); error = nil }
        catch { library = nil; nearby = nil; insights = nil; self.error = error.localizedDescription }
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.taskID, using: .main) { task in
            Task { @MainActor in self.runScheduledSync(task) }
        }
    }
    func setForeground(_ active: Bool) {
        guard foreground != active else { return }
        foreground = active
        if active { if !scheduledWindow { nearby?.start() }; insights?.start() }
        else { if !scheduledWindow { nearby?.stop() }; insights?.stop(); schedule() }
    }
    private func schedule() {
        guard library?.snapshot.albums.isEmpty == false else { return }
        let request = BGProcessingTaskRequest(identifier: Self.taskID)
        request.requiresNetworkConnectivity = true
        request.earliestBeginDate = Date(timeIntervalSinceNow: 3600)
        try? BGTaskScheduler.shared.submit(request)
    }
    private func runScheduledSync(_ task: BGTask) {
        guard library?.snapshot.albums.isEmpty == false else { task.setTaskCompleted(success: true); return }
        schedule()
        scheduledWindow = true
        if !foreground { nearby?.start() }
        let window = Task { @MainActor in
            do { try await Task.sleep(for: .seconds(120)) } catch { }
            scheduledWindow = false
            if !foreground { nearby?.stop() }
            task.setTaskCompleted(success: !Task.isCancelled)
        }
        task.expirationHandler = { window.cancel() }
    }
}

@main @MainActor struct PeerPhotosApp: App {
    @StateObject private var model: AppModel
    init() {
        let bar = UINavigationBar.appearance()
        if let title = UIFont(name: "Manrope-SemiBold", size: 17), let large = UIFont(name: "Manrope-Bold", size: 34) {
            bar.titleTextAttributes = [.font: UIFontMetrics(forTextStyle: .headline).scaledFont(for: title)]
            bar.largeTitleTextAttributes = [.font: UIFontMetrics(forTextStyle: .largeTitle).scaledFont(for: large)]
        }
        let model = AppModel(); _model = StateObject(wrappedValue: model) }
    @Environment(\.scenePhase) private var scenePhase
    var body: some Scene {
        WindowGroup {
            Group {
                if let library = model.library, let nearby = model.nearby {
                    RootView().environmentObject(library).environmentObject(nearby)
                        .onAppear { if scenePhase == .active { model.setForeground(true) } }
                } else { ContentUnavailableView("Couldn't open your library", systemImage: "externaldrive.badge.exclamationmark", description: Text(model.error ?? "Please restart PeerPhotos.")) }
            }
            .font(.custom("Manrope-Regular", size: 17, relativeTo: .body))
            .tint(Color("BrandIndigo"))
            .onChange(of: scenePhase) { _, phase in
                if phase == .active || phase == .background { model.setForeground(phase == .active) }
                UIApplication.shared.isIdleTimerDisabled = phase == .active && (model.nearby?.busy ?? false)
            }
        }
    }
}
