import XCTest
@testable import OpenComsKit

final class SpokenTests: XCTestCase {
    func testReadsTheWordsAndNotTheMarks() {
        XCTAssertEqual(Spoken.plain("## Free\n**Two** slots, see [the page](https://example.com):\n- 3:00\n```\nlet a = 1\n```"), "Free Two slots, see the page: • 3:00")
        XCTAssertEqual(Spoken.plain("```\nls\n```"), "\nls\n")
        let long = String(repeating: "word ", count: 500).trimmingCharacters(in: .whitespaces)
        XCTAssertEqual(Spoken.plain(long), long, "all of it, however long")
    }

    func testCorrectionsReplaceWhatWasHeard() {
        var h = Heard()
        for t in ["by", "buy milk", "Buy milk and"] { h.add(t) }
        XCTAssertEqual(h.words, "Buy milk and")
        h.add("")
        XCTAssertEqual(h.words, "Buy milk and")
    }

    func testAPauseLosesNothing() {
        var h = Heard()
        h.add("Remind me to call Sam")
        h.add("and")
        h.add("and buy bread")
        XCTAssertEqual(h.words, "Remind me to call Sam and buy bread")
        h.keep()
        h.add("tomorrow")
        XCTAssertEqual(h.words, "Remind me to call Sam and buy bread tomorrow")
    }

    func testShortWordsBeforeAPauseStay() {
        var h = Heard()
        h.add("Hello", pause: true)
        h.add("what's the weather")
        XCTAssertEqual(h.words, "Hello what's the weather")
        var whole = Heard()
        whole.add("Hello", pause: true)
        whole.add("Hello what's the weather")
        XCTAssertEqual(whole.words, "Hello what's the weather", "a version that goes on with the whole text")
    }
}
