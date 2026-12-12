// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import XCTest
@testable import Kartei

/// The iPad layouts: which one a window gets, the review layout the person picked, and the deck filter in Browse.
final class WideLayoutTests: XCTestCase {
    func testTheSidebarNeedsARegularWindowOfTabletWidth() {
        XCTAssertTrue(WideLayout.sidebar(width: 1194, regular: true))   // iPad Pro 11", landscape
        XCTAssertTrue(WideLayout.sidebar(width: 834, regular: true))    // the same, portrait
        XCTAssertFalse(WideLayout.sidebar(width: 694, regular: true))   // half of a split screen
        XCTAssertFalse(WideLayout.sidebar(width: 1194, regular: false))
    }

    func testBrowseShowsTheCardBesideTheListWhenThereIsRoom() {
        XCTAssertEqual(WideLayout.browseColumns(width: 914, regular: true), 2)   // 11" landscape, next to the sidebar
        XCTAssertEqual(WideLayout.browseColumns(width: 751, regular: true), 2)   // 13" portrait, next to the sidebar
        XCTAssertEqual(WideLayout.browseColumns(width: 553, regular: true), 1)   // 11" portrait, next to the sidebar
        XCTAssertEqual(WideLayout.browseColumns(width: 1280, regular: false), 1) // a Mac window keeps its own browser
    }

    func testEachReviewLayoutGetsTheRoomItNeeds() {
        XCTAssertEqual(WideLayout.review(.panel, width: 1194, regular: true), .panel)
        XCTAssertEqual(WideLayout.review(.panel, width: 834, regular: true), .panel)
        XCTAssertEqual(WideLayout.review(.focus, width: 1194, regular: true), .focus)
        XCTAssertEqual(WideLayout.review(.pencil, width: 1194, regular: true), .pencil)
        // too narrow for a second column: the card alone, centred
        XCTAssertEqual(WideLayout.review(.panel, width: 744, regular: true), .focus)
        XCTAssertEqual(WideLayout.review(.pencil, width: 700, regular: true), .focus)
        // a phone, or an iPad app in a narrow slide-over: the phone layout
        XCTAssertEqual(WideLayout.review(.pencil, width: 1194, regular: false), .phone)
    }

    func testTheReviewLayoutChoiceIsKept() throws {
        let suite = "kartei-wide-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertEqual(TouchPrefs(defaults: defaults).reviewLayout, .panel)
        TouchPrefs(defaults: defaults).reviewLayout = .pencil
        XCTAssertEqual(TouchPrefs(defaults: defaults).reviewLayout, .pencil)
    }

    /// A deck in the sidebar is picked, not started: Today then offers it to study; Browse shows its cards. From Stats
    /// or Settings the pick goes to Today. Tapping the picked deck again lets it go.
    func testADeckInTheSidebarIsPickedNotStarted() {
        let router = Router()
        router.tab = .stats
        router.pick(deck: 2)
        XCTAssertEqual(router.tab, .decks)
        XCTAssertEqual(router.homeDeck, 2)
        router.pick(deck: 2)
        XCTAssertNil(router.homeDeck)

        router.tab = .browse
        router.pick(deck: 3)
        XCTAssertEqual(router.tab, .browse)
        XCTAssertEqual(router.browseDeck, 3)
        XCTAssertNil(router.homeDeck)
        router.pick(deck: 3)
        XCTAssertNil(router.browseDeck)
    }

    /// The sidebar list is the deck rows, picked or not, and the picked one shows what it has to study.
    func testThePickedDeckIsOfferedWithItsOwnCounts() {
        let rows = [
            DeckRow(id: 1, name: "Serious Games", depth: 0, hasChildren: true, filtered: false, new: 8, learning: 3, due: 41),
            DeckRow(id: 2, name: "01 Introduction", depth: 1, hasChildren: false, filtered: false, new: 0, learning: 0, due: 14),
        ]
        XCTAssertEqual(rows.picked(2)?.name, "01 Introduction")
        XCTAssertNil(rows.picked(nil))
        XCTAssertNil(rows.picked(7))
    }

    /// The sidebar lists decks by their own names; Anki's search needs the whole path.
    func testADeckInTheSidebarBecomesASearchForItsWholePath() {
        let rows = [
            DeckRow(id: 1, name: "Serious Games", depth: 0, hasChildren: true, filtered: false, new: 8, learning: 3, due: 41),
            DeckRow(id: 2, name: "01 Introduction", depth: 1, hasChildren: false, filtered: false, new: 0, learning: 0, due: 14),
            DeckRow(id: 3, name: "my_deck*", depth: 0, hasChildren: false, filtered: false, new: 0, learning: 0, due: 0),
        ]
        XCTAssertEqual(BrowseModel.deckQuery(2, in: rows), #"deck:"Serious Games::01 Introduction""#)
        XCTAssertEqual(BrowseModel.deckQuery(1, in: rows), #"deck:"Serious Games""#)
        // _ and * are wildcards in Anki's search
        XCTAssertEqual(BrowseModel.deckQuery(3, in: rows), #"deck:"my\_deck\*""#)
        XCTAssertNil(BrowseModel.deckQuery(9, in: rows))
    }
}
