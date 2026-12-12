// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import Foundation
import Observation

extension Backend {
    /// Read a JSON value from the collection's config (it travels with the collection when it syncs).
    func config<T: Decodable>(_ key: String, as type: T.Type = T.self) -> T? {
        var k = Anki_Generic_String()
        k.val = key
        guard let json: Anki_Generic_Json = try? call(ConfigMethods.getConfigJson, k) else { return nil }
        return try? JSONDecoder().decode(T.self, from: json.json)
    }

    /// Like `config`, but a failed read throws instead of looking like a key that was never set (nil).
    func storedConfig<T: Decodable>(_ key: String, as type: T.Type = T.self) throws -> T? {
        var k = Anki_Generic_String()
        k.val = key
        do {
            let json: Anki_Generic_Json = try call(ConfigMethods.getConfigJson, k)
            return try JSONDecoder().decode(T.self, from: json.json)
        } catch let failure as BackendFailure where failure.kind == .notFoundError {
            return nil
        }
    }

    /// Write a JSON value to the collection's config, without an undo entry.
    func setConfig<T: Encodable>(_ key: String, _ value: T) throws {
        var req = Anki_Config_SetConfigJsonRequest()
        req.key = key
        req.valueJson = try JSONEncoder().encode(value)
        req.undoable = false
        let _: Anki_Generic_Empty = try call(ConfigMethods.setConfigJsonNoUndo, req)
    }

    /// True when the collection has cards or review history, i.e. it was used before (here, in Anki, or on another device).
    func hasContent() -> Bool {
        let cards = (try? DB.query(self, "select exists(select 1 from cards) or exists(select 1 from revlog)", []).first?.first) ?? 0
        return cards != 0
    }
}

/// Kartei's own study settings, stored in the collection config. Defaults follow docs/science-defaults.md.
@Observable
final class StudyPrefs {
    enum Detail: String, Codable { case simple, full }

    static let detailKey = "kartei.detail"
    static let onboardedKey = "kartei.onboarded"

    /// Simple (Forgot / Got it) is the default for new users: two and four buttons are equally accurate for FSRS
    /// and two buttons remove the Hard misuse. Anki users can pick Full.
    var detail: Detail = .simple
    var onboarded = true
    var loaded = false
    /// A settings write that did not reach the collection, in words for the Study section.
    var problem: String?

    @ObservationIgnored private var backend: Backend?
    /// Backend calls wait for Anki's collection lock, which a sync or an import holds for a long time, so they run
    /// here, in order, instead of on the main thread.
    @ObservationIgnored private let work = DispatchQueue(label: "app.kartei.prefs")

    /// Read the settings. On the first read of a collection, one that already has cards or review history (an Anki
    /// collection that arrived by sync, or one used before onboarding existed) counts as onboarded: onboarding's
    /// start defaults would otherwise overwrite its deck options and sync them out. Later reads (after a sync)
    /// never send someone who has finished onboarding back into it, even when a download replaced the config.
    func load(_ backend: Backend) {
        let first = self.backend !== backend
        let known = loaded && onboarded
        self.backend = backend
        work.async {
            let detail = backend.config(Self.detailKey, as: Detail.self) ?? .simple
            var onboarded = backend.config(Self.onboardedKey, as: Bool.self)
            if onboarded == nil && (first ? backend.hasContent() : known) {
                onboarded = true
                try? Self.markOnboarded(backend)  // only saves the inference; the next read infers the same again
            }
            DispatchQueue.main.async {
                self.detail = detail
                self.onboarded = onboarded ?? false
                self.loaded = true
            }
        }
    }

    /// Record that this collection needs no onboarding (also after a full download from the sync server). It also
    /// skips the one-time FSRS switch (FirstRunDefaults): a collection someone set up elsewhere keeps their scheduler.
    static func markOnboarded(_ backend: Backend) throws {
        try backend.setConfig(onboardedKey, true)
        if backend.config(FirstRunDefaults.fsrsKey, as: Bool.self) == nil { try backend.setConfig(FirstRunDefaults.fsrsKey, true) }
    }

    func setDetail(_ d: Detail) { detail = d; write(Self.detailKey, d) }
    func finishOnboarding() { onboarded = true; write(Self.onboardedKey, true) }

    private func write<T: Encodable>(_ key: String, _ value: T) {
        guard let backend else { return }
        work.async {
            let problem: String?
            do { try backend.setConfig(key, value); problem = nil } catch { problem = "Could not save this setting: \(error.localizedDescription)" }
            DispatchQueue.main.async { self.problem = problem }
        }
    }
}
