// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import XCTest
@testable import Kartei

// Regression tests for the December 2026 audit of the Apple app. Each class names the finding it covers.

/// Runs the main run loop until `condition` holds (backend work hops back to the main thread) or the time is up.
@discardableResult
private func spin(_ timeout: TimeInterval = 20, until condition: () -> Bool) -> Bool {
    let end = Date().addingTimeInterval(timeout)
    while !condition() && Date() < end { RunLoop.main.run(until: Date().addingTimeInterval(0.02)) }
    return condition()
}

/// Lets queued backend work finish when there is no state change to wait for.
private func settle(_ seconds: TimeInterval = 1.2) { spin(seconds) { false } }

private func close(_ backend: Backend) {
    var req = Anki_Collection_CloseCollectionRequest()
    req.downgradeToSchema11 = false
    try? backend.run(CollectionMethods.closeCollection, req)
}

private func removeConfig(_ backend: Backend, _ key: String) throws {
    var k = Anki_Generic_String()
    k.val = key
    let _: Anki_Collection_OpChanges = try backend.call(ConfigMethods.removeConfig, k)
}

private func tempFolder() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("kartei-audit-\(UUID().uuidString)", isDirectory: true)
}

// MARK: - 1. Onboarding and start defaults

final class OnboardingGuardTests: XCTestCase {
    func testACollectionWithCardsCountsAsOnboarded() throws {
        let col = try TempCollection()
        let prefs = StudyPrefs()
        prefs.load(col.backend)
        XCTAssertTrue(spin { prefs.loaded })
        XCTAssertTrue(prefs.onboarded, "a collection made elsewhere (cards, no kartei.onboarded) must not start onboarding")
        XCTAssertEqual(col.backend.config(StudyPrefs.onboardedKey, as: Bool.self), true)
    }

    func testAnEmptyCollectionStillGetsOnboarding() throws {
        let col = try TestCollection()
        defer { col.close(); try? FileManager.default.removeItem(at: col.dir) }
        let prefs = StudyPrefs()
        prefs.load(col.backend)
        XCTAssertTrue(spin { prefs.loaded })
        XCTAssertFalse(prefs.onboarded)
    }

    func testReloadAfterAFullDownloadKeepsOnboarded() throws {
        let col = try TestCollection()
        defer { col.close(); try? FileManager.default.removeItem(at: col.dir) }
        let prefs = StudyPrefs()
        prefs.load(col.backend)
        XCTAssertTrue(spin { prefs.loaded })
        prefs.finishOnboarding()
        settle()
        // A full download replaces the collection config: the key is gone, as in a collection made in Anki desktop.
        try removeConfig(col.backend, StudyPrefs.onboardedKey)
        prefs.load(col.backend)
        settle()
        XCTAssertTrue(prefs.onboarded, "a reload must not send someone who finished onboarding back into it")
    }

    func testADownloadedCollectionIsMarkedOnboarded() throws {
        let col = try TestCollection()
        defer { col.close(); try? FileManager.default.removeItem(at: col.dir) }
        try StudyPrefs.markOnboarded(col.backend)
        XCTAssertEqual(col.backend.config(StudyPrefs.onboardedKey, as: Bool.self), true)
    }

    func testStartDefaultsLeaveAnOnboardedCollectionAlone() throws {
        let col = try TempCollection()
        let u = try PaceStore.forUpdate(col.backend, deck: 1)
        var config = u.allConfig.first { $0.config.id == u.currentDeck.configID }!.config
        config.config.newPerDay = 33
        try PaceStore.write(col.backend, config: config, fsrs: false, deck: 1, update: u)
        try col.backend.setConfig(StudyPrefs.onboardedKey, true)

        try PaceStore.applyStartDefaults(col.backend, newPerDay: 10)

        let after = try PaceStore.forUpdate(col.backend, deck: 1)
        XCTAssertFalse(after.fsrs, "FSRS must stay as the person set it")
        XCTAssertEqual(after.allConfig.first { $0.config.id == after.currentDeck.configID }?.config.config.newPerDay, 33)
    }
}

// MARK: - 2. Stable sync / reminder scope

final class SyncScopeTests: XCTestCase {
    func testLegacyPathScopeMovesToTheStableScope() throws {
        let kc = Keychain(service: "app.kartei.tests.\(UUID().uuidString)")
        let d = UserDefaults(suiteName: "kartei.tests.\(UUID().uuidString)")!
        let legacy = "/var/mobile/Containers/Data/Application/\(UUID().uuidString)/Library/Application Support/Kartei"
        defer { try? kc.remove(legacy); try? kc.remove(DeckStore.mainScope) }
        let account = SyncAccount(hkey: "h", endpoint: "http://127.0.0.1:27702/", username: "kai")
        let last = Date(timeIntervalSince1970: 1_800_000_000)
        try kc.set(account, for: legacy)
        d.set(last, forKey: "kartei.sync.last.\(legacy)")
        ReminderSettings(enabled: true, hour: 7, minute: 15).save(d, scope: legacy)

        SyncScope.migrate(from: legacy, to: DeckStore.mainScope, keychain: kc, defaults: d)

        XCTAssertEqual(try kc.value(SyncAccount.self, for: DeckStore.mainScope), account, "nobody is logged out by the update")
        XCTAssertEqual(d.object(forKey: "kartei.sync.last.\(DeckStore.mainScope)") as? Date, last)
        XCTAssertEqual(ReminderSettings.load(d, scope: DeckStore.mainScope), ReminderSettings(enabled: true, hour: 7, minute: 15))
        XCTAssertNil(try kc.value(SyncAccount.self, for: legacy))

        // A later launch (or a new container path) finds nothing under the old key and leaves the stable one alone.
        SyncScope.migrate(from: "/another/path", to: DeckStore.mainScope, keychain: kc, defaults: d)
        XCTAssertEqual(try kc.value(SyncAccount.self, for: DeckStore.mainScope), account)
    }

    func testTestCollectionsKeepTheirOwnScope() throws {
        let dir = tempFolder()
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = DeckStore()
        store.load(folder: dir)
        XCTAssertTrue(spin { store.backend != nil })
        XCTAssertEqual(store.reachScope, dir.standardizedFileURL.path)
        XCTAssertNotEqual(store.reachScope, DeckStore.mainScope)
    }
}

// MARK: - 4, 13, 14. DeckStore: config maps follow sync, writes merge, errors show, load once

final class DeckStoreConfigTests: XCTestCase {
    private var dir: URL!
    private var store: DeckStore!

    override func setUpWithError() throws {
        dir = tempFolder()
        store = DeckStore()
        store.load(folder: dir)
        XCTAssertTrue(spin { if case .ready = self.store.phase { return true } else { return false } })
    }

    override func tearDown() {
        if let b = store.backend { close(b) }
        try? FileManager.default.removeItem(at: dir)
    }

    private func map(_ key: String) -> [String: String] { store.backend?.config(key, as: [String: String].self) ?? [:] }

    func testExamEditKeepsADateThatArrivedBySync() throws {
        try store.backend!.setConfig("kartei.examDates", ["77": "2027-02-01"])  // another device, via sync
        store.setExam(DateComponents(calendar: .current, year: 2027, month: 3, day: 1).date, for: 1)
        settle()
        XCTAssertEqual(map("kartei.examDates")["77"], "2027-02-01")
        XCTAssertEqual(map("kartei.examDates")["1"], "2027-03-01")
    }

    func testLanguageEditKeepsALanguageThatArrivedBySync() throws {
        try store.backend!.setConfig("kartei.deckLang", ["77": "de"])
        store.setLanguage("en", for: 1)
        settle()
        XCTAssertEqual(map("kartei.deckLang"), ["77": "de", "1": "en"])
    }

    func testRefreshReadsExamDatesAndLanguagesAgain() throws {
        try store.backend!.setConfig("kartei.examDates", ["88": "2027-04-01"])
        try store.backend!.setConfig("kartei.deckLang", ["88": "fr"])
        store.refresh()
        XCTAssertTrue(spin(5) { self.store.examDates[88] != nil && self.store.deckLanguages[88] == "fr" })
    }

    func testAFailedExamWriteIsShown() {
        close(store.backend!)
        store.setExam(Date(), for: 1)
        XCTAssertTrue(spin(5) { self.store.importMessage != nil })
    }

    func testAFailedRefreshIsShown() {
        close(store.backend!)
        store.refresh()
        XCTAssertTrue(spin(5) { self.store.importMessage != nil })
    }

    func testLoadingTwiceKeepsTheOpenCollection() {
        let first = store.backend
        store.load(folder: dir)
        settle()
        XCTAssertTrue(store.backend === first)
        if case .ready = store.phase {} else { XCTFail("phase changed to \(store.phase)") }
    }
}

// MARK: - 3, 13. StudyPrefs writes off the main thread and reports failures

final class StudyPrefsTests: XCTestCase {
    func testAFailedWriteIsShown() throws {
        let col = try TestCollection()
        defer { try? FileManager.default.removeItem(at: col.dir) }
        let prefs = StudyPrefs()
        prefs.load(col.backend)
        XCTAssertTrue(spin { prefs.loaded })
        col.close()
        prefs.setDetail(.full)
        XCTAssertTrue(spin(5) { prefs.problem != nil })
    }
}

// MARK: - 5, 13. Undo and flags in the review session

final class ReviewUndoTests: XCTestCase {
    private var col: TestCollection!

    override func setUpWithError() throws {
        col = try TestCollection()
        for i in 1...4 { try col.note("Basic", ["Q\(i)", "A\(i)"]) }
    }
    override func tearDown() { col.close(); try? FileManager.default.removeItem(at: col.dir) }

    private func session() -> ReviewSession {
        let s = ReviewSession(backend: col.backend, deckID: 1, deckName: "Test")
        s.attach(audio: RecordingAudio())
        s.start()
        XCTAssertTrue(spin { s.isQuestion })
        return s
    }

    private func answerGood(_ s: ReviewSession) {
        let before = s.answered
        s.showAnswer()
        XCTAssertTrue(spin { s.isAnswer })
        s.answer(.good)
        XCTAssertTrue(spin { s.isQuestion && s.answered == before + 1 })
    }

    private var failed: (ReviewSession) -> Bool = { if case .failed = $0.phase { true } else { false } }

    func testUndoingABuryKeepsTheAnswerCountThenUndoesTheAnswer() {
        let s = session()
        answerGood(s)
        s.put(away: false)
        settle()
        XCTAssertTrue(s.canUndo)
        s.undo()
        settle()
        XCTAssertEqual(s.answered, 1, "undoing a bury must not take back an answer")
        XCTAssertEqual(s.remembered, 1)
        XCTAssertTrue(s.canUndo, "the answer before the bury can still be undone")
        s.undo()
        settle()
        XCTAssertEqual(s.answered, 0)
        XCTAssertEqual(s.remembered, 0, "remembered follows the undone answer")
        XCTAssertFalse(failed(s))
    }

    func testUndoingOwnFlagLeavesTheCountAlone() {
        let s = session()
        answerGood(s)
        s.setFlag(2)
        settle()
        s.undo()
        settle()
        XCTAssertEqual(s.flag, 0)
        XCTAssertEqual(s.answered, 1)
        XCTAssertFalse(failed(s))
    }

    func testUndoNeverUndoesSomeoneElsesChange() throws {
        let s = session()
        answerGood(s)
        let other = try col.cards("deck:*").last!
        var req = Anki_Cards_SetFlagRequest()
        req.cardIds = [other]
        req.flag = 1
        let _: Anki_Collection_OpChangesWithCount = try col.backend.call(CardsMethods.setFlag, req)  // e.g. from the browser
        s.undo()
        settle()
        XCTAssertEqual(try col.card(other).flags & 0b111, 1, "the session undid an operation that was not its own")
        XCTAssertEqual(s.answered, 1)
        XCTAssertFalse(s.canUndo)
        XCTAssertNotNil(s.notice)
        XCTAssertFalse(failed(s))
    }

    func testUndoAfterAnUndoableConfigWriteIsAMessageNotADeadSession() throws {
        let s = session()
        answerGood(s)
        try col.backend.setConfig("kartei.detail", StudyPrefs.Detail.full)  // clears Anki's undo queue
        s.undo()
        settle()
        XCTAssertFalse(failed(s), "the session died: \(s.phase)")
        XCTAssertNotNil(s.notice)
        XCTAssertEqual(s.answered, 1)
        XCTAssertFalse(s.canUndo)
    }

    func testAFailedFlagIsShownAndRolledBack() {
        let s = session()
        col.close()
        s.setFlag(3)
        XCTAssertTrue(spin(5) { s.notice != nil })
        XCTAssertEqual(s.flag, 0)
    }
}

// MARK: - 13. Browser actions report failures

final class BrowseErrorTests: XCTestCase {
    func testAFailedFlagIsShown() throws {
        let col = try TestCollection()
        defer { try? FileManager.default.removeItem(at: col.dir) }
        let model = BrowseModel()
        model.attach(col.backend)
        settle(0.5)
        col.close()
        model.setFlag(1, on: 12345)
        XCTAssertTrue(spin(5) { model.message != nil })
    }

    func testAFailedSuspendIsShown() throws {
        let col = try TestCollection()
        defer { try? FileManager.default.removeItem(at: col.dir) }
        let model = BrowseModel()
        model.attach(col.backend)
        settle(0.5)
        col.close()
        model.setSuspended(true, [12345])
        XCTAssertTrue(spin(5) { model.message != nil })
    }
}

// MARK: - 6. Card page navigation

final class CardNavigationTests: XCTestCase {
    func testOnlyTheCardPageLoadsAndWebLinksOpenOutside() {
        let page = URL(string: "kartei://media/")!
        XCTAssertEqual(CardNavigation.policy(for: page, linkActivated: false), .allow)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "about:blank"), linkActivated: false), .allow)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "https://example.com/x"), linkActivated: true), .openOutside)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "http://example.com/x"), linkActivated: true), .openOutside)
        // Scripted navigation away from the card, or any other scheme, is stopped.
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "https://example.com/x"), linkActivated: false), .cancel)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "file:///etc/passwd"), linkActivated: false), .cancel)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "kartei://media/other.html"), linkActivated: true), .cancel)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "kartei://media/#note"), linkActivated: true), .allow)
        XCTAssertEqual(CardNavigation.policy(for: URL(string: "javascript:alert(1)"), linkActivated: true), .cancel)
        XCTAssertEqual(CardNavigation.policy(for: nil, linkActivated: false), .cancel)
    }

    func testMediaIsNotSharedAcrossOrigins() {
        let headers = CardSchemeHandler.headers(for: URL(string: "kartei://media/a.png")!, type: "png", length: 3)
        XCTAssertNil(headers["Access-Control-Allow-Origin"])
        XCTAssertEqual(headers["Content-Type"], "image/png")
    }
}

// MARK: - 7. Backup before a download replaces the collection

final class SyncBackupTests: XCTestCase {
    func testBackupIsWrittenBeforeADownload() throws {
        let col = try TempCollection()
        let folder = col.dir.appendingPathComponent("backups")
        try SyncController.backup(col.backend, to: folder)
        let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        XCTAssertEqual(files.filter { $0.hasSuffix(".colpkg") }.count, 1, "\(files)")
    }
}

// MARK: - 8. Studied days follow Anki's day, not midnight

final class StudyDayTests: XCTestCase {
    private var cal: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Berlin")!
        return c
    }()

    private func date(_ d: Int, _ h: Int) -> Date { cal.date(from: DateComponents(year: 2026, month: 11, day: d, hour: h))! }

    func testAnkiTodayIsYesterdayBeforeTheRollover() {
        XCTAssertEqual(StudyDay.today(nextDayAt: Int64(date(14, 4).timeIntervalSince1970), calendar: cal), cal.startOfDay(for: date(13, 12)))
        XCTAssertEqual(StudyDay.today(nextDayAt: Int64(date(15, 4).timeIntervalSince1970), calendar: cal), cal.startOfDay(for: date(14, 12)))
    }

    func testSnapshotAtTwoInTheMorningKeepsAnkiDays() {
        let now = date(14, 2)  // Anki's day still began on the 13th at 4:00
        let s = ReachCoordinator.snapshot(now: now, studied: [0, -1], forecast: [5], secondsPerCard: 8,
                                          nextDayAt: Int64(date(14, 4).timeIntervalSince1970), calendar: cal)
        XCTAssertEqual(s.studied, ["2026-11-12", "2026-11-13"])
        // The widget reads it with the same rollover: at 2:00 Anki's today is still today's cell.
        XCTAssertEqual(s.studiedOffsets(relativeTo: now, calendar: cal), [0, -1])
        // After 4:00 a new day has begun.
        XCTAssertEqual(s.studiedOffsets(relativeTo: date(14, 10), calendar: cal), [-1, -2])
    }
}

// MARK: - 9. FSRS fit lands on the preset it was started for

final class FsrsFitTests: XCTestCase {
    func testFitResultGoesToThePresetItWasStartedFor() throws {
        let col = try TestCollection()
        defer { col.close(); try? FileManager.default.removeItem(at: col.dir) }
        let a = try col.deck("A"), b = try col.deck("B")
        try col.note("Basic", ["q1", "a1"], deck: a)
        try col.note("Basic", ["q2", "a2"], deck: b)
        let u = try PaceStore.forUpdate(col.backend, deck: b)
        var own = u.defaults
        own.id = 0
        own.name = "B preset"
        try PaceStore.write(col.backend, config: own, fsrs: true, deck: b, update: u)
        let presets = try PaceStore.presets(col.backend)
        let presetA = try XCTUnwrap(presets.first { $0.decks.contains(a) }).id
        let presetB = try XCTUnwrap(presets.first { $0.decks.contains(b) }).id
        XCTAssertNotEqual(presetA, presetB)

        let pace = PaceStore()
        pace.attach(col.backend, secondsPerCard: 8)
        XCTAssertTrue(spin { pace.loaded })
        pace.select(presetA)
        XCTAssertTrue(spin { pace.selected == presetA })
        // The person starts a fit on A, then switches to B before it finishes.
        let started = try XCTUnwrap(pace.startFit())
        pace.select(presetB)
        XCTAssertTrue(spin { pace.selected == presetB })
        var fitted = Anki_Scheduler_ComputeFsrsParamsResponse()
        fitted.params = [0.3, 1.2, 2.3, 8.3, 6.4, 0.83, 3.0, 0.002, 1.87, 0.17, 0.8, 1.48, 0.06, 0.26, 1.65, 0.6, 1.87, 0.54, 0.09, 0.07, 0.15]
        fitted.fsrsItems = 500
        func params(_ deck: Int64, _ preset: Int64) throws -> [Float] {
            let u = try PaceStore.forUpdate(col.backend, deck: deck)
            return u.allConfig.first { $0.config.id == preset }?.config.config.fsrsParams6 ?? []
        }
        let bBefore = try params(b, presetB)
        XCTAssertNotEqual(bBefore, fitted.params)
        pace.finishFit(.success(fitted), started: started)
        settle(2)

        XCTAssertEqual(try params(a, presetA), fitted.params)
        XCTAssertEqual(try params(b, presetB), bBefore, "the fit went into the preset that happened to be selected")
        XCTAssertEqual(pace.config.config.fsrsParams6, bBefore)
    }
}

// MARK: - 10, 12. Wording and audio paths

final class SmallFixTests: XCTestCase {
    func testDeleteWordingSaysTheDeletionSyncs() {
        XCTAssertTrue(DeleteCopy.message(hasChildren: false, synced: false).contains("from this device"))
        let synced = DeleteCopy.message(hasChildren: true, synced: true)
        // a filtered deck only borrows cards: no warning about deleted cards
        let filtered = DeleteCopy.message(hasChildren: false, synced: true, filtered: true)
        XCTAssertTrue(filtered.contains("go back to their own decks"))
        XCTAssertFalse(filtered.contains("can't be undone"))
        XCTAssertFalse(synced.contains("from this device"))
        XCTAssertTrue(synced.contains("next sync"), synced)
        XCTAssertTrue(synced.contains("subdecks"))
    }

    func testSoundNamesStayInsideTheMediaFolder() {
        let folder = URL(fileURLWithPath: "/tmp/kartei-media", isDirectory: true)
        XCTAssertNil(CardAudioPlayer.mediaURL("../collection.anki2", in: folder))
        XCTAssertNil(CardAudioPlayer.mediaURL("sub/x.mp3", in: folder))
        XCTAssertEqual(CardAudioPlayer.mediaURL("a b.mp3", in: folder)?.lastPathComponent, "a b.mp3")
    }
}
