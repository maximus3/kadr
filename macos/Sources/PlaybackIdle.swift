import AppKit
import Combine

@MainActor final class PlaybackIdle: ObservableObject {
    @Published private(set) var hidden = false
    private var timer: Task<Void, Never>?
    private var hidCursor = false
    private let delay: Duration
    private let overVideo: @MainActor () -> Bool
    private let setCursorHidden: @MainActor (Bool) -> Void

    init(delay: Duration = .seconds(3), overVideo: @escaping @MainActor () -> Bool = {
        guard NSApp.isActive, let window = NSApp.keyWindow, window.isMainWindow,
              let content = window.contentView, NSEvent.pressedMouseButtons == 0,
              NSWindow.windowNumber(at:NSEvent.mouseLocation, belowWindowWithWindowNumber:0) == window.windowNumber
        else { return false }
        let point = content.convert(window.mouseLocationOutsideOfEventStream, from:nil)
        return content.visibleRect.contains(point)
    }, setCursorHidden: @escaping @MainActor (Bool) -> Void = { NSCursor.setHiddenUntilMouseMoves($0) }) {
        self.delay = delay
        self.overVideo = overVideo
        self.setCursorHidden = setCursorHidden
    }

    func reveal(autoHide: Bool) {
        timer?.cancel()
        if hidCursor {
            setCursorHidden(false)
            hidCursor = false
        }
        if hidden { hidden = false }
        guard autoHide else { return }
        timer = Task { [weak self, delay] in
            do { try await Task.sleep(for:delay) } catch { return }
            guard let self, !Task.isCancelled else { return }
            hidden = true
            if overVideo() {
                setCursorHidden(true)
                hidCursor = true
            }
        }
    }
}
