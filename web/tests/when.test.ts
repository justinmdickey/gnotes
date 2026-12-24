// A note row's time, per docs/design/DESIGN-SYSTEM.md 7.4, against a fixed "now" so the answers
// do not depend on when the test runs. Run with: node --test tests/when.test.ts (Node strips the
// types; nothing else is needed).
import assert from "node:assert/strict";
import test from "node:test";
import { rowWhen } from "../src/lib/when.ts";

/** Wednesday 9 December 2026, 3:00 PM, the "now" every case is measured against. */
const now = new Date(2026, 11, 9, 15, 0).getTime();
const L = "en-US";
const at = (y: number, m: number, d: number, h = 12, min = 0) => new Date(y, m, d, h, min).getTime();

test("the clock is 12-hour in every locale", () => {
  assert.match(rowWhen(at(2026, 11, 9, 14, 1), now, "en-GB"), /^2:01\s?pm$/i);
  assert.match(rowWhen(at(2026, 11, 9, 14, 1), now, "de-DE"), /^2:01\s?PM$/i);
});

test("today shows the clock, 12-hour", () => {
  assert.equal(rowWhen(at(2026, 11, 9, 9, 5), now, L), "9:05 AM");
  // Both ends of the day are still today.
  assert.equal(rowWhen(at(2026, 11, 9, 0, 0), now, L), "12:00 AM");
  assert.equal(rowWhen(at(2026, 11, 9, 23, 59), now, L), "11:59 PM");
  // An hour ago and a moment ago are still the clock, never "5 min ago".
  assert.equal(rowWhen(at(2026, 11, 9, 14, 1), now, L), "2:01 PM");
  assert.equal(rowWhen(now - 1, now, L), "2:59 PM");
});

test("yesterday says Yesterday, whichever hour it was", () => {
  assert.equal(rowWhen(at(2026, 11, 8, 23, 59), now, L), "Yesterday");
  assert.equal(rowWhen(at(2026, 11, 8, 0, 0), now, L), "Yesterday");
  assert.equal(rowWhen(at(2026, 11, 8, 9, 5), now, L), "Yesterday");
  // Two days back is a date again.
  assert.equal(rowWhen(at(2026, 11, 7, 23, 59), now, L), "Dec 7");
});

test("earlier this year shows month and day", () => {
  assert.equal(rowWhen(at(2026, 9, 3), now, L), "Oct 3");
  assert.equal(rowWhen(at(2026, 0, 2), now, L), "Jan 2");
});

test("another year shows the year too", () => {
  assert.equal(rowWhen(at(2025, 9, 3), now, L), "Oct 3, 2025");
  assert.equal(rowWhen(at(2027, 0, 1), now, L), "Jan 1, 2027");
});

test("the new year is counted on calendar days, not 24 hours", () => {
  // Now is 2 January 2026 at 00:30; 1 January is yesterday, though the year changed.
  const januaryNow = new Date(2026, 0, 2, 0, 30).getTime();
  assert.equal(rowWhen(at(2026, 0, 1, 23, 59), januaryNow, L), "Yesterday");
  assert.equal(rowWhen(at(2026, 0, 1, 9, 5), januaryNow, L), "Yesterday");
  assert.equal(rowWhen(at(2025, 0, 1, 12, 0), januaryNow, L), "Jan 1, 2025");
});

test("a leap day is its own day", () => {
  const leapNow = new Date(2028, 2, 1, 12, 0).getTime();
  assert.equal(rowWhen(at(2028, 1, 29, 23, 59), leapNow, L), "Yesterday");
  assert.equal(rowWhen(at(2028, 1, 28), leapNow, L), "Feb 28");
});

test("no locale means the device's own", () => {
  // Same shape either way; only the wording follows the device.
  assert.equal(rowWhen(at(2026, 11, 8, 23, 59), now), "Yesterday");
  assert.match(rowWhen(at(2026, 9, 3), now), /Oct 3/);
  assert.match(rowWhen(at(2025, 9, 3), now), /Oct 3, 2025/);
  assert.match(rowWhen(at(2026, 11, 9, 9, 5), now), /9:05\s*AM/);
});
