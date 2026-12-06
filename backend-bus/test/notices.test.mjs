import { test } from "node:test";
import assert from "node:assert/strict";
import { noticeKind, noticesOf } from "../src/notices.js";

test("what a notice is about, from its words", () => {
  assert.equal(noticeKind("ROUTE 1 is on diversion towards Canada Water due to works."), "diversion");
  assert.equal(noticeKind("Buses will divert via Crowndale Road."), "diversion");
  assert.equal(noticeKind("Blackwall Tunnel: The tunnel will be closed southbound."), "closure");
  assert.equal(noticeKind("Stop K is not served."), "closure");
  assert.equal(noticeKind("Route 38: delays of up to 20 minutes."), "notice");
});

test("TfL's status → notices by route: good service, repeats and past ones left out", () => {
  const now = Date.parse("2026-12-04T09:00:00Z") / 1000;
  const lines = [
    { id: "1", name: "1", lineStatuses: [
      { statusSeverity: 0, reason: "ROUTE 1 is on  diversion\n via Euston Road.", validityPeriods: [{ toDate: "2026-12-30T18:00:00Z" }] },
      { statusSeverity: 0, reason: "ROUTE 1 is on diversion via Euston Road.", validityPeriods: [{ toDate: "2026-12-30T18:00:00Z" }] },
      { statusSeverity: 0, reason: "Over already.", validityPeriods: [{ toDate: "2026-12-01T18:00:00Z" }] },
    ] },
    { id: "38", name: "38", lineStatuses: [{ statusSeverity: 10, statusSeverityDescription: "Good Service" }] },
    { id: "n9", name: "N9", lineStatuses: [{ statusSeverity: 0, disruption: { description: "Stop closed at Aldwych." }, validityPeriods: [] }] },
  ];
  assert.deepEqual(noticesOf(lines, now), {
    1: [["diversion", "ROUTE 1 is on diversion via Euston Road.", Date.parse("2026-12-30T18:00:00Z") / 1000]],
    N9: [["closure", "Stop closed at Aldwych.", 0]],
  });
  assert.deepEqual(noticesOf(null, now), {});
});

test("/v1/notices: TfL asked with the key in a header only; a failure says TfL's status", async () => {
  const { notices } = await import("../src/notices.js");
  const store = new Map();
  globalThis.caches = { default: { match: async (k) => store.get(k.url), put: async (k, v) => store.set(k.url, v) } };
  const ctx = { waitUntil: (p) => p };
  let asked;
  const ok = async (url, init) => {
    asked = { url, headers: init.headers };
    return new Response(JSON.stringify([{ name: "1", lineStatuses: [{ statusSeverity: 0, reason: "On diversion.", validityPeriods: [] }] }]));
  };
  const res = await notices({ UK_TFL_APP_KEY: " k1 " }, ctx, 1_000_000, ok);
  assert.equal(res.status, 200);
  assert.deepEqual((await res.json()).r, { 1: [["diversion", "On diversion.", 0]] });
  assert.equal(asked.headers.app_key, "k1");
  assert.ok(!asked.url.includes("k1") && asked.headers["User-Agent"]);
  const bad = await notices({}, ctx, 9_000_000, async () => new Response("no", { status: 429 }));
  assert.equal(bad.status, 503);
  assert.equal((await bad.json()).why, "TfL 429; no key", "both sources' statuses, never a key");
});

const SX = (inner) => `<?xml version="1.0"?><Siri xmlns="http://www.siri.org.uk/siri"><ServiceDelivery><SituationExchangeDelivery><Situations>${inner}</Situations></SituationExchangeDelivery></ServiceDelivery></Siri>`;
const SIT = ({ start = "2026-12-01T00:00:00Z", end = "2026-12-20T00:00:00Z", summary = "Meadow Street, Upperthorpe (Sheffield)", desc = "Meadow Street is closed. Service 31 &amp; 31a are subject to diversion.", lines = ["31", "31a"], stops = [["370010101", -1.49, 53.39], ["370010102", -1.48, 53.4]], reason = "roadworks" } = {}) =>
  `<PtSituationElement><ParticipantRef>SYMCA</ParticipantRef><Progress>open</Progress><ValidityPeriod><StartTime>${start}</StartTime>${end ? `<EndTime>${end}</EndTime>` : ""}</ValidityPeriod>` +
  `<MiscellaneousReason>${reason}</MiscellaneousReason><Summary xml:lang="en">${summary}</Summary><Description>${desc}</Description><Consequences><Consequence><Affects><Networks><AffectedNetwork>` +
  lines.map((l) => `<AffectedLine><AffectedOperator><OperatorRef>FSYO</OperatorRef></AffectedOperator><LineRef>x${l}</LineRef><PublishedLineName>${l}</PublishedLineName></AffectedLine>`).join("") +
  `</AffectedNetwork></Networks><StopPoints>` +
  stops.map(([id, lon, lat]) => `<AffectedStopPoint><StopPointRef>${id}</StopPointRef><Location><Longitude>${lon}</Longitude><Latitude>${lat}</Latitude></Location></AffectedStopPoint>`).join("") +
  `</StopPoints></Affects></Consequence></Consequences></PtSituationElement>`;

test("England's disruptions (BODS SIRI-SX): placed by their stops, with their lines; stale and unplaced ones left out", async () => {
  const { disruptionsOf, unescapeXml } = await import("../src/disruptions.js");
  const now = Date.parse("2026-12-06T09:00:00Z") / 1000;
  assert.equal(unescapeXml("a &amp; b &lt;c&gt; &#233; &#x41; &bogus;"), "a & b <c> é A &bogus;");
  const xml = SX(
    SIT() +
      SIT({ summary: "Over", end: "2026-12-05T00:00:00Z" }) +
      SIT({ summary: "Next month", start: "2027-01-10T00:00:00Z", end: "2027-01-20T00:00:00Z" }) +
      SIT({ summary: "Forgotten", start: "2026-06-01T00:00:00Z", end: "" }) +
      SIT({ summary: "No stops", stops: [] }) +
      SIT({ summary: "Tomorrow's road closure", desc: "Church Lane is affected by bridge works.", start: "2026-12-07T08:00:00Z", end: "", lines: ["141"], stops: [["450012345", -1.4, 53.74]], reason: "roadClosed" }) +
      SIT(),
  );
  const got = disruptionsOf(xml, now);
  assert.equal(got.length, 2, "over, far ahead, forgotten, unplaced and repeated ones left out");
  const [a, b] = got;
  assert.equal(a[0], "diversion");
  assert.equal(a[1], "Meadow Street, Upperthorpe (Sheffield). Meadow Street is closed. Service 31 & 31a are subject to diversion.");
  assert.equal(a[2], Date.parse("2026-12-20T00:00:00Z") / 1000);
  assert.deepEqual(a.slice(3, 5), [-1.485, 53.395]);
  assert.ok(a[5] >= 3 && a[5] < 5, `a few kilometres around its stops: ${a[5]}`);
  assert.deepEqual(a[6], ["31", "31A"]);
  assert.deepEqual(a[7], ["370010101", "370010102"]);
  assert.deepEqual([b[0], b[2], b[6]], ["closure", 0, ["141"]], "a road closed with no end, starting within a day");
  assert.deepEqual(disruptionsOf("", now), []);
  assert.deepEqual(disruptionsOf("<html>error</html>", now), []);
});

test("/v1/notices: London's and England's together; one source down leaves the other's", async () => {
  const { notices } = await import("../src/notices.js");
  const store = new Map();
  globalThis.caches = { default: { match: async (k) => store.get(k.url), put: async (k, v) => store.set(k.url, v) } };
  const ctx = { waitUntil: (p) => p };
  const now = Date.parse("2026-12-06T09:00:00Z");
  const asked = [];
  const both = async (url) => {
    asked.push(url);
    return url.includes("siri-sx") ? new Response(SX(SIT())) : new Response(JSON.stringify([{ name: "1", lineStatuses: [{ statusSeverity: 0, reason: "On diversion.", validityPeriods: [] }] }]));
  };
  const env = { UK_TFL_APP_KEY: "k1", UK_BODS_API_KEY: "secret-bods" };
  const doc = await (await notices(env, ctx, now, both)).json();
  assert.deepEqual(Object.keys(doc.r), ["1"]);
  assert.equal(doc.e.length, 1);
  assert.ok(asked.some((u) => u.includes("api_key=secret-bods")), "BODS takes its key in the URL only");
  assert.ok(!JSON.stringify(doc).includes("secret-bods"));
  // BODS down: London's notices still come, for a minute, and the answer says which failed.
  const half = await notices(env, ctx, now + 3_600_000, async (url) => (url.includes("siri-sx") ? new Response("no", { status: 500 }) : both(url)));
  assert.equal(half.status, 200);
  assert.match(half.headers.get("Cache-Control"), /max-age=60/);
  const halfDoc = await half.json();
  assert.deepEqual([Object.keys(halfDoc.r).length, halfDoc.e.length, halfDoc.why], [1, 0, "BODS 500"]);
});
