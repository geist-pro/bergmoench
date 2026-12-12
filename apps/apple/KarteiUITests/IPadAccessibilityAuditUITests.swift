// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import XCTest

/// Xcode's accessibility audit over the iPad layouts: the sidebar home, Browse with a card beside the list, and a review in
/// each layout (panel, focus, Pencil desk). Every finding is printed as one "AUDIT" line and the run goes on, so one pass
/// lists them all. Run on an iPad simulator with a collection that has decks:
/// TEST_RUNNER_KARTEI_UI_DATA=/path/to/collection-folder (it is opened, and nothing is answered).
final class IPadAccessibilityAuditUITests: XCTestCase {
    private func launch(layout: String = "panel", extra: [String: String] = [:]) throws -> XCUIApplication {
        guard let data = ProcessInfo.processInfo.environment["KARTEI_UI_DATA"] else { throw XCTSkip("set TEST_RUNNER_KARTEI_UI_DATA") }
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("the iPad layouts need an iPad") }
        let app = XCUIApplication()
        app.launchEnvironment["KARTEI_DATA_DIR"] = data
        extra.forEach { app.launchEnvironment[$0.key] = $0.value }
        app.launchArguments += ["-kartei.review.layout", layout]
        app.launch()
        return app
    }

    private func audit(_ screen: String, _ app: XCUIApplication) throws {
        var count = 0
        try app.performAccessibilityAudit { issue in
            count += 1
            let label = issue.element?.label ?? "-"
            print("AUDIT | \(screen) | \(issue.auditType) | \(label.prefix(60)) | \(issue.compactDescription) | \(issue.detailedDescription.prefix(160))")
            return true
        }
        print("AUDIT-COUNT | \(screen) | \(count)")
        // TEST_RUNNER_KARTEI_SHOTS=/some/folder also keeps a picture of each audited screen
        if let dir = ProcessInfo.processInfo.environment["KARTEI_SHOTS"] {
            try? app.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: dir).appendingPathComponent("audit-\(screen).png"))
        }
    }

    func testHome() throws {
        let app = try launch()
        XCTAssertTrue(app.buttons["Study now"].firstMatch.waitForExistence(timeout: 20) || app.staticTexts["Study now"].waitForExistence(timeout: 5))
        try audit("home", app)
    }

    /// A deck picked in the sidebar: Today offers it to study, nothing starts on its own; then the sidebar hidden.
    func testHomeWithAPickedDeckAndTheSidebarHidden() throws {
        let app = try launch()
        let deck = app.buttons.matching(NSPredicate(format: "label BEGINSWITH '02 Squares'")).firstMatch
        XCTAssertTrue(deck.waitForExistence(timeout: 20))
        deck.tap()
        XCTAssertTrue(app.buttons["Back to everything due"].waitForExistence(timeout: 5), "picking a deck offers it")
        XCTAssertFalse(app.buttons["Show answer"].exists, "picking a deck does not start a review")
        try audit("home-picked", app)
        app.buttons["Hide sidebar"].firstMatch.tap()
        XCTAssertTrue(app.buttons["Show sidebar"].waitForExistence(timeout: 5))
        try audit("home-sidebar-hidden", app)
    }

    func testBrowseWithACard() throws {
        let app = try launch(extra: ["KARTEI_TEST_TAB": "Browse"])
        let first = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'What is'")).firstMatch
        XCTAssertTrue(first.waitForExistence(timeout: 20))
        first.tap()
        sleep(2)
        try audit("browse", app)
    }

    func testSettingsTouch() throws {
        let app = try launch(extra: ["KARTEI_TEST_TAB": "Settings", "KARTEI_TEST_SETTINGS": "Touch controls"])
        XCTAssertTrue(app.staticTexts["Review on iPad"].waitForExistence(timeout: 20))
        try audit("settings-touch", app)
    }

    func testReviewInEachLayout() throws {
        for layout in ["panel", "focus", "pencil"] {
            let app = try launch(layout: layout, extra: ["KARTEI_TEST_STUDY": "01 Times tables"])
            XCTAssertTrue(app.buttons["Show answer"].waitForExistence(timeout: 20), layout)
            sleep(2)
            try audit("review-\(layout)-question", app)
            app.buttons["Show answer"].tap()
            sleep(2)
            try audit("review-\(layout)-answer", app)
            if layout == "panel" {
                app.buttons["Card actions"].firstMatch.tap()
                XCTAssertTrue(app.buttons["Bury until tomorrow"].waitForExistence(timeout: 5))
                try audit("review-actions-popover", app)
            }
            app.terminate()
        }
    }
}
