// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import SwiftUI

/// What the menu bar and the window share: the screen in front, and requests the menus make of the window.
@Observable
final class Router {
    var tab: Tab = Router.startTab
    /// File > Import Deck… asks the window to show the file picker.
    var importing = false
    /// A review or the first-run screens are in front; the navigation commands wait.
    var busy = false
    /// The deck picked in the iPad sidebar while Browse is open: Browse shows its cards.
    var browseDeck: Int64?
    /// The deck picked in the iPad sidebar anywhere else: Today offers it to study.
    var homeDeck: Int64?
    /// The iPad sidebar is hidden, to give the screen its whole width.
    var sidebarHidden = false

    /// A deck tapped in the sidebar. A sidebar selects rather than acts: Browse shows the deck's cards, every other
    /// screen goes to Today, which offers the deck to study. The picked deck tapped again lets it go.
    func pick(deck id: Int64) {
        if tab == .browse {
            browseDeck = browseDeck == id ? nil : id
        } else {
            homeDeck = tab == .decks && homeDeck == id ? nil : id
            tab = .decks
        }
    }
    /// Packages opened from the Finder before the collection was ready.
    var pendingPackages: [URL] = []

    /// Debug builds can open on a tab for screenshots: KARTEI_TEST_TAB=Settings.
    private static var startTab: Tab {
        #if DEBUG
        if let name = ProcessInfo.processInfo.environment["KARTEI_TEST_TAB"], let t = Tab(rawValue: name) { return t }
        #endif
        return .decks
    }
}
