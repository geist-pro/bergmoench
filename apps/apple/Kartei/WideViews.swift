// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import SwiftUI
#if os(iOS)
import PencilKit
#endif

/// The iPad's sidebar (in place of the tab bar): the screens, then the decks with what is due in each.
/// A deck tapped here is picked, as a sidebar selects rather than acts (Router.pick): Today offers it to study,
/// Browse shows its cards. Command-1 to 4 switch screens, Control-Command-S hides the sidebar.
struct LibrarySidebar: View {
    let store: DeckStore
    @Bindable var router: Router

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Bergmönch").font(Type.display(26, heavy: true)).foregroundStyle(Ink.display)
                    .lineLimit(1).minimumScaleFactor(0.7)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                SidebarToggle(router: router)
            }
            .padding(.leading, 12).padding(.top, 4).padding(.bottom, 14)
            ForEach(Array(Tab.shown.enumerated()), id: \.element) { index, t in
                item(t == .decks ? "Today" : t.rawValue, selected: router.tab == t,
                     count: t == .decks && store.cardsToday > 0 ? "\(store.cardsToday)" : nil) {
                    router.tab = t
                    router.browseDeck = nil
                    router.homeDeck = nil
                }
                .keyboardShortcut(KeyEquivalent(Character("\(index + 1)")), modifiers: .command)
            }
            Text("DECKS").font(Type.body(12, 600)).tracking(0.6).foregroundStyle(Ink.muted)
                .padding(.horizontal, 12).padding(.top, 22).padding(.bottom, 6)
                .accessibilityAddTraits(.isHeader)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(store.rows) { row in
                        deck(row)
                    }
                }
            }
            .scrollIndicators(.hidden)
            Spacer(minLength: 8)
            SyncStatusLine(store: store).padding(.horizontal, 12)
        }
        .padding(.horizontal, 10).padding(.vertical, 16)
        .frame(maxHeight: .infinity, alignment: .top)
        .background(Ink.surface)
    }

    private func item(_ title: String, selected: Bool, count: String?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).font(Type.body(16, selected ? 600 : 400))
                Spacer(minLength: 8)
                if let count { Text(count).font(Type.data(15)).foregroundStyle(Ink.accent) }
            }
            .foregroundStyle(selected ? Ink.text : Ink.muted)
            .padding(.horizontal, 12).frame(minHeight: 44)
            .background { if selected { RoundedRectangle(cornerRadius: 10).fill(Ink.surface2) } }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }

    private func deck(_ row: DeckRow) -> some View {
        let browsing = router.tab == .browse
        let picked = browsing ? router.browseDeck == row.id : router.tab == .decks && router.homeDeck == row.id
        let due = row.new + row.learning + row.due
        return Button {
            router.pick(deck: row.id)
        } label: {
            HStack(spacing: 8) {
                Text(row.name).font(Type.body(15, row.depth == 0 ? 500 : 400)).lineLimit(2)
                    .foregroundStyle(row.depth == 0 || picked ? Ink.text : Ink.muted)
                Spacer(minLength: 6)
                if due > 0 { Text("\(due)").font(Type.data(14)).foregroundStyle(Ink.text) }
            }
            .padding(.leading, 12 + CGFloat(row.depth) * 16).padding(.trailing, 12)
            .frame(minHeight: 44)
            .background { if picked { RoundedRectangle(cornerRadius: 10).fill(Ink.surface2) } }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(row.name), \(due) to study")
        .accessibilityHint(browsing ? "Shows this deck’s cards" : "Picks this deck to study")
        .accessibilityAddTraits(picked ? [.isSelected] : [])
    }
}

/// Hides or shows the iPad sidebar (Control-Command-S, as in Apple's apps).
struct SidebarToggle: View {
    @Bindable var router: Router

    var body: some View {
        NavCircleButton(symbol: "sidebar.left", label: router.sidebarHidden ? "Show sidebar" : "Hide sidebar") {
            withAnimation(.snappy) { router.sidebarHidden.toggle() }
        }
        .keyboardShortcut("s", modifiers: [.control, .command])
    }
}

/// Beside the card on a wide iPad: this session, this card's history, and the keys for a keyboard.
struct ReviewPanel: View {
    let session: ReviewSession
    let secondsPerCard: Double
    @Environment(StudyPrefs.self) private var prefs
    @State private var stats: Anki_Stats_CardStatsResponse?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                VStack(alignment: .leading, spacing: 12) {
                    heading("This session")
                    if Type.isLarge {
                        VStack(alignment: .leading, spacing: 6) {
                            countRow(session.counts.new, "new", Ink.new)
                            countRow(session.counts.learning, "learning", Ink.learning)
                            countRow(session.counts.review, "due", Ink.text)
                        }
                    } else {
                        HStack(spacing: 8) {
                            tile(session.counts.new, "new", Ink.new)
                            tile(session.counts.learning, "learning", Ink.learning)
                            tile(session.counts.review, "due", Ink.text)
                        }
                    }
                    Text(sessionLine).font(Type.body(15)).foregroundStyle(Ink.muted).fixedSize(horizontal: false, vertical: true)
                }
                if let stats, session.currentCardID != nil {
                    VStack(alignment: .leading, spacing: 0) {
                        heading("This card").padding(.bottom, 6)
                        fact("Last seen", lastSeen(stats))
                        fact("Reviews", reviews(stats))
                        if stats.hasFsrsRetrievability {
                            fact("Chance you remember", "\(Int((stats.fsrsRetrievability * 100).rounded()))%")
                        }
                    }
                }
                VStack(alignment: .leading, spacing: 8) {
                    heading("With a keyboard")
                    Text(prefs.detail == .simple ? "Space shows the answer, then 1 Forgot, Space Got it. ⌘Z undoes, . opens the card actions."
                                                 : "Space shows the answer, then 1 Forgot, 2 Hard, 3 Good, 4 Easy. ⌘Z undoes, . opens the card actions.")
                        .font(Type.body(14)).foregroundStyle(Ink.muted).lineSpacing(3).fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 24).padding(.vertical, 20)
        }
        .scrollIndicators(.hidden)
        .frame(maxHeight: .infinity, alignment: .top)
        .background(Ink.surface)
        .task(id: session.currentCardID) { await load() }
    }

    private var sessionLine: String {
        let minutes = max(1, Int((Double(session.remaining) * secondsPerCard / 60).rounded()))
        guard session.answered > 0 else { return "About \(minutes) min for the \(session.remaining) cards." }
        return "\(session.remembered) of \(session.answered) remembered so far" + (session.remaining > 0 ? ", about \(minutes) min left." : ".")
    }

    private func load() async {
        guard let cid = session.currentCardID else { stats = nil; return }
        let backend = session.statsBackend
        let loaded: Anki_Stats_CardStatsResponse? = await Task.detached(priority: .utility) {
            var id = Anki_Cards_CardId()
            id.cid = cid
            return try? backend.call(StatsMethods.cardStats, id)
        }.value
        if session.currentCardID == cid { stats = loaded }
    }

    private func lastSeen(_ s: Anki_Stats_CardStatsResponse) -> String {
        guard let last = s.revlog.map(\.time).max() else { return "never" }
        let days = Int(Date.now.timeIntervalSince(Date(timeIntervalSince1970: TimeInterval(last))) / 86_400)
        return days == 0 ? "today" : days == 1 ? "yesterday" : "\(days) days ago"
    }

    private func reviews(_ s: Anki_Stats_CardStatsResponse) -> String {
        let n = s.revlog.filter { $0.buttonChosen > 0 }.count
        guard n > 0 else { return "new card" }
        return s.lapses == 0 ? "\(n)" : "\(n), forgotten \(s.lapses == 1 ? "once" : "\(s.lapses) times")"
    }

    private func heading(_ text: String) -> some View {
        Text(text.uppercased()).font(Type.body(12, 600)).tracking(0.6).foregroundStyle(Ink.muted).accessibilityAddTraits(.isHeader)
    }

    private func tile(_ n: Int, _ word: String, _ colour: Color) -> some View {
        VStack(spacing: 2) {
            Text("\(n)").font(Type.data(24)).foregroundStyle(colour).lineLimit(1).minimumScaleFactor(0.6)
            Text(word).font(Type.body(13)).foregroundStyle(Ink.text).lineLimit(1).minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity).padding(.vertical, 12)
        .background(RoundedRectangle(cornerRadius: 10).fill(Ink.surface2))
        .accessibilityElement(children: .combine)
    }

    /// Large text: one count per line, so neither the number nor its word has to break.
    private func countRow(_ n: Int, _ word: String, _ colour: Color) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("\(n)").font(Type.data(20)).foregroundStyle(colour)
            Text(word).font(Type.body(15)).foregroundStyle(Ink.text)
        }
        .accessibilityElement(children: .combine)
    }

    private func fact(_ name: String, _ value: String) -> some View {
        HStack {
            Text(name).foregroundStyle(Ink.muted)
            Spacer(minLength: 8)
            Text(value).foregroundStyle(Ink.text).multilineTextAlignment(.trailing)
        }
        .font(Type.body(15))
        .padding(.vertical, 10)
        .overlay(alignment: .bottom) { Rule() }
        .accessibilityElement(children: .combine)
    }
}

#if os(iOS)
/// The Pencil desk: a page beside the question to write the answer on before looking. It starts empty with each card.
struct PencilDesk: View {
    enum Tool: CaseIterable { case pen, marker, eraser }
    @State private var tool = Tool.pen
    @State private var clears = 0

    var body: some View {
        ZStack(alignment: .topTrailing) {
            DotGrid().accessibilityHidden(true)
            PencilCanvas(tool: tool, ink: Ink.text, marker: Ink.learning, clears: clears)
                .accessibilityLabel("Writing area")
                .accessibilityHint("Write your answer here with the Pencil before you look")
            palette.padding(14)
        }
        .overlay(alignment: .bottomLeading) {
            Text("Write your answer, then show the answer to compare.")
                .font(Type.body(13)).foregroundStyle(Ink.muted).padding(16).allowsHitTesting(false)
        }
        .background(Ink.surface)
        .clipShape(RoundedRectangle(cornerRadius: 18))
    }

    private var palette: some View {
        VStack(spacing: 6) {
            toolButton(.pen, "pencil.tip", "Pen")
            toolButton(.marker, "highlighter", "Highlighter")
            toolButton(.eraser, "eraser", "Eraser")
            Button { clears += 1 } label: {
                Image(systemName: "trash").font(Type.symbol(17)).foregroundStyle(Ink.muted)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain).accessibilityLabel("Clear the page")
        }
        .padding(6)
        .background(RoundedRectangle(cornerRadius: 14).fill(Ink.surface2))
    }

    private func toolButton(_ t: Tool, _ symbol: String, _ label: String) -> some View {
        Button { tool = t } label: {
            Image(systemName: symbol).font(Type.symbol(17))
                .foregroundStyle(tool == t ? Ink.onAccent : Ink.text)
                .frame(width: 44, height: 44)
                .background { if tool == t { RoundedRectangle(cornerRadius: 10).fill(Ink.accent) } }
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(tool == t ? [.isSelected] : [])
    }
}

private struct DotGrid: View {
    var body: some View {
        Canvas { context, size in
            let step: CGFloat = 28
            for x in stride(from: step / 2, to: size.width, by: step) {
                for y in stride(from: step / 2, to: size.height, by: step) {
                    context.fill(Path(ellipseIn: CGRect(x: x - 1.4, y: y - 1.4, width: 2.8, height: 2.8)), with: .color(Ink.rule))
                }
            }
        }
    }
}

/// PencilKit's canvas. With the system's "Only draw with Apple Pencil" a finger scrolls and taps; without it a
/// finger writes too. Light interface style: PencilKit would otherwise lighten or darken the ink for the mode.
private struct PencilCanvas: UIViewRepresentable {
    let tool: PencilDesk.Tool
    let ink: Color
    let marker: Color
    let clears: Int

    final class Coordinator { var clears = 0 }
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> PKCanvasView {
        let view = PKCanvasView()
        view.backgroundColor = .clear
        view.isOpaque = false
        view.drawingPolicy = .default
        view.overrideUserInterfaceStyle = .light
        return view
    }

    func updateUIView(_ view: PKCanvasView, context: Context) {
        switch tool {
        case .pen: view.tool = PKInkingTool(.pen, color: UIColor(ink), width: 4)
        case .marker: view.tool = PKInkingTool(.marker, color: UIColor(marker), width: 16)
        case .eraser: view.tool = PKEraserTool(.vector)
        }
        if context.coordinator.clears != clears {
            context.coordinator.clears = clears
            view.drawing = PKDrawing()
        }
    }
}
#endif

/// A row that shares its own width by weight: [1, 2] makes the second view twice as wide as the first. A weight of 0
/// keeps a view at its ideal width (a divider). All views take the height of the tallest.
struct WeightedRow: Layout {
    let weights: [CGFloat]
    var spacing: CGFloat = 0

    private func widths(_ total: CGFloat, _ subviews: Subviews) -> [CGFloat] {
        let fixed = subviews.indices.reduce(CGFloat(0)) { sum, i in
            weight(i) == 0 ? sum + subviews[i].sizeThatFits(.unspecified).width : sum
        }
        let free = max(0, total - fixed - spacing * CGFloat(max(0, subviews.count - 1)))
        let parts = subviews.indices.reduce(CGFloat(0)) { $0 + weight($1) }
        return subviews.indices.map { i in
            weight(i) == 0 ? subviews[i].sizeThatFits(.unspecified).width : free * weight(i) / max(parts, 1)
        }
    }

    private func weight(_ i: Int) -> CGFloat { i < weights.count ? weights[i] : 1 }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? subviews.reduce(0) { $0 + $1.sizeThatFits(.unspecified).width }
        let w = widths(width, subviews)
        let height = subviews.indices.map { subviews[$0].sizeThatFits(ProposedViewSize(width: w[$0], height: proposal.height)).height }.max() ?? 0
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let w = widths(bounds.width, subviews)
        var x = bounds.minX
        for i in subviews.indices {
            subviews[i].place(at: CGPoint(x: x, y: bounds.minY), proposal: ProposedViewSize(width: w[i], height: bounds.height))
            x += w[i] + spacing
        }
    }
}
