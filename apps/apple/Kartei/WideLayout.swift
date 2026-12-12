// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import SwiftUI

/// How a review uses a wide iPad screen (Settings, Touch controls).
enum ReviewLayout: String, CaseIterable, Identifiable {
    /// The card, with a panel beside it: this session, this card, the keys.
    case panel
    /// The card alone, centred, with the controls floating over it.
    case focus
    /// The question beside a page to write the answer on with the Pencil before looking.
    case pencil

    var id: String { rawValue }
    var title: String {
        switch self {
        case .panel: "Card and panel"
        case .focus: "Focus"
        case .pencil: "Pencil desk"
        }
    }
    var detail: String {
        switch self {
        case .panel: "The session, the card’s history and the keys beside the card"
        case .focus: "Only the card, with the controls floating over it"
        case .pencil: "Write the answer with the Pencil, then compare"
        }
    }
}

/// Which layout a window gets. The phone layout stays the one for compact widths; the rest needs room.
enum WideLayout {
    /// What a review shows, from the chosen layout and the room there is.
    enum Review: Equatable { case phone, panel, focus, pencil }

    /// The sidebar replaces the tab bar on a regular-width window of tablet size.
    static func sidebar(width: CGFloat, regular: Bool) -> Bool { regular && width >= 768 }

    /// Browse shows the selected card beside the list on an iPad where both fit at a readable width.
    static func browseColumns(width: CGFloat, regular: Bool) -> Int { regular && width >= 740 ? 2 : 1 }

    static func review(_ chosen: ReviewLayout, width: CGFloat, regular: Bool) -> Review {
        guard regular else { return .phone }
        switch chosen {
        case .panel: return width >= 800 ? .panel : .focus
        case .pencil: return width >= 768 ? .pencil : .focus
        case .focus: return .focus
        }
    }

    /// Whether this window is the iPad's regular width (a Mac window has its own shell).
    static func regular(_ sizeClass: UserInterfaceSizeClass?) -> Bool {
        #if os(iOS)
        sizeClass == .regular
        #else
        false
        #endif
    }
}
