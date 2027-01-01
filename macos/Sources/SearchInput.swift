import Foundation

enum SearchInput: Equatable {
    case title(String)
    case room(String)
    case film(URL)
    case video(URL)
    case hint(String)

    init(_ raw: String, site: String) {
        let text = raw.clean
        if Invite(text) != nil {
            self = .room(text)
        } else if let url = secure(text), !text.contains(where: \.isWhitespace) {
            if url.origin == site && url.pathExtension.lowercased() == "html" {
                self = .film(url)
            } else if url.videoFile || url.isPlaylist {
                self = .video(url)
            } else {
                self = .hint("Это ссылка. Для поиска введите название фильма или сериала.")
            }
        } else if text.range(of: #"(?i)(?:https?://)?(?:\d{1,3}\.){3}\d{1,3}:\d+|/#?[0-9a-f]{8}-[0-9a-f]{4}-"#, options:.regularExpression) != nil {
            self = .hint("Похоже на приглашение. Скопируйте полную ссылку комнаты вместе с http:// и кодом после #.")
        } else if text.contains("://") || text.lowercased().hasPrefix("www.") ||
                    text.range(of: #"(?i)^(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?$"#,options:.regularExpression) != nil {
            self = .hint("Это ссылка. Для поиска введите название фильма или сериала.")
        } else {
            self = .title(text)
        }
    }

    var isTitle: Bool {
        if case .title = self { return true }
        return false
    }
}
