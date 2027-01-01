import AppKit
import WebKit

@main struct WebTest {
    @MainActor static func main() async throws {
        _ = NSApplication.shared
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.mediaTypesRequiringUserActionForPlayback = []
        let web = WKWebView(frame:NSRect(x:0,y:0,width:900,height:600),configuration:config)
        let window = NSWindow(contentRect:NSRect(x:-5000,y:-5000,width:900,height:600), styleMask:.borderless, backing:.buffered,defer:false)
        window.contentView = web
        window.orderBack(nil)
        defer { window.orderOut(nil) }
        let server = RoomServer(html:try Data(contentsOf:URL(fileURLWithPath:"../shared/web/Guest.html")))
        defer { server.stop() }
        let link:String = try await withCheckedThrowingContinuation { continuation in
            server.start(ip:"127.0.0.1",status:{continuation.resume(with:$0)},count:{_ in})
        }
        let file = URL(fileURLWithPath:".build/sample.mp4")
        server.update(Playback(url:file,title:"Кадр",seconds:3,rate:1))
        web.load(URLRequest(url:URL(string:link)!))
        var state = ""
        for _ in 0..<40 {
            try await Task.sleep(for:.milliseconds(250))
            state = (try? await web.evaluateJavaScript("document.body.innerText") as? String) ?? ""
            _ = try? await web.evaluateJavaScript("if(!document.querySelector('#join').hidden) document.querySelector('#join').click()")
            let ok = try? await web.evaluateJavaScript("document.querySelector('video').currentTime > 3.2 && !document.querySelector('video').paused") as? Bool
            if ok == true {
                try await Task.sleep(for:.milliseconds(3300))
                let hidden = try await web.evaluateJavaScript("getComputedStyle(screenArea).cursor === 'none'")
                precondition(hidden as? Bool == true)
                let shown = try await web.evaluateJavaScript("screenArea.dispatchEvent(new Event('pointermove')); getComputedStyle(screenArea).cursor !== 'none'")
                precondition(shown as? Bool == true)
                server.update(Playback(url:file,title:"Кадр",seconds:9,rate:0))
                try await Task.sleep(for:.seconds(1))
                let paused = try await web.evaluateJavaScript("document.querySelector('video').paused && Math.abs(document.querySelector('video').currentTime-9)<0.2")
                precondition(paused as? Bool == true)
                print("WebKit playback, cursor, seek and pause passed")
                return
            }
        }
        print(try await web.evaluateJavaScript("JSON.stringify([v.networkState,v.readyState,v.error?.message,v.currentTime,v.paused,document.visibilityState,v.canPlayType('video/mp4'),v.currentSrc.length,v.src.length])") ?? "")
        print(state)
        exit(1)
    }
}
