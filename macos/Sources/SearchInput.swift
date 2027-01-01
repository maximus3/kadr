import KadrCore
import Foundation

enum SearchInput: Equatable {
    case title(String)
    case room(String)
    case film(URL)
    case video(URL)
    case hint(String)

    init(_ raw: String, site: String) {
        let text = raw.clean
        let kind = SearchKt.classifyInput(raw:text,site:site)
        if kind == .room { self = .room(text) }
        else if kind == .title { self = .title(text) }
        else if kind == .media, let url = secure(text) { self = .video(url) }
        else if kind == .page, let url = secure(text), url.origin == site { self = .film(url) }
        else if kind == .incompleteRoom {
            self = .hint("Похоже на приглашение. Скопируйте полную ссылку комнаты вместе с http:// и кодом после #.")
        } else {
            self = .hint("Это ссылка. Для поиска введите название фильма или сериала.")
        }
    }

    var isTitle: Bool {
        if case .title = self { return true }
        return false
    }
}
