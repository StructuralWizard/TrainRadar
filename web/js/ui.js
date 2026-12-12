// DOM for the stats bar, legend, delayed list and train popup. Feed text is
// untrusted: it only ever goes into textContent, never innerHTML.
import { locale, t } from "./i18n.js";
import {
  formatAgo,
  formatClock,
  formatCount,
  formatDay,
  formatDelay,
  formatDistance,
  formatDuration,
  formatMedian,
} from "./format.js";
import { COLORS, SCHEDULED_COLOR, SERVICE_COLORS } from "./map.js";

/** Create an element: el("div", { class: "x", onclick }, child, "text"). */
export function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k === "class") e.className = v;
    else e.setAttribute(k, v === true ? "" : v);
  }
  for (const c of children.flat(Infinity)) {
    if (c === null || c === undefined || c === false) continue;
    e.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return e;
}

export function statsText(lang, stats) {
  const parts = [t(lang, "trains", { n: formatCount(lang, stats.trains) })];
  parts.push(t(lang, "delayed", { n: formatCount(lang, stats.delayed) }));
  if (stats.median_delay !== null) {
    parts.push(formatMedian(lang, stats.median_delay));
  }
  return parts.join(" · ");
}

export function legend(lang) {
  const items = [
    [COLORS[0], "legendOnTime"],
    [COLORS[1], "legendMinor"],
    [COLORS[2], "legendMajor"],
    [COLORS[3], "legendUnknown"],
  ];
  return items.map(([c, k]) =>
    el("span", { class: "legend-item" }, el("i", { style: `background:${c}` }), t(lang, k)),
  );
}

/** Buses mode's key (UK): a bus's dot (no delays yet) and a route's line. */
export function busLegend(lang, lineColor) {
  return [
    el("span", { class: "legend-item" }, el("i", { style: `background:${lineColor}` }), t(lang, "legendBus")),
    el("span", { class: "legend-item" }, el("i", { class: "legend-line", style: `background:${lineColor};opacity:0.45` }), t(lang, "legendBusRoute")),
    // A stop: a white square with a border in the buses' colour, as on the map.
    el("span", { class: "legend-item" }, el("i", { class: "legend-stop", style: `background:#fff;border-color:${lineColor}` }), t(lang, "legendBusStop")),
  ];
}

/** The kind-of-service key: the colour of track and of each train's ring. */
export function serviceLegend(lang, short = false, own = "legendCer") {
  const item = (cls, style, k) => el("span", { class: "legend-item" }, el("i", { class: `legend-line ${cls}`, style }), t(lang, k));
  return [
    el("span", { class: "legend-head" }, `${t(lang, short ? "legendServiceShort" : "legendService")}:`),
    item("", `background:${SERVICE_COLORS.av}`, "legendAv"),
    item("", `background:${SERVICE_COLORS.conv}`, "legendConv"),
    // Lines in their own colours (`own`: the string's key, or none):
    // Spain's Cercanías; London's Underground, DLR and Trams.
    own ? item("legend-line-cer", null, own) : null,
  ].filter(Boolean);
}

/** "AVE 03071", "C3 · 20015", or just the number. */
export function trainTitle(info) {
  const route = info.route || info.line;
  return route ? `${route} ${info.number}`.trim() : info.number || info.trip_id;
}

function row(label, ...value) {
  return el("div", { class: "row" }, el("span", { class: "label" }, label), el("span", { class: "value" }, ...value));
}

/** "C3 20111 · 2 min · 3,2 km", the train name a button when we can show it. */
function gapText(lang, g, onTrain) {
  if (!g) return t(lang, "none");
  const s = t(lang, "gap", { time: formatDuration(lang, g.time_secs), dist: formatDistance(lang, g.distance_m) });
  const rest = `${g.estimated ? "≈ " : ""}${s}`;
  if (!g.title) return rest;
  const name = g.i !== undefined && onTrain ? el("button", { class: "link", onclick: () => onTrain(g.i) }, g.title) : g.title;
  return [name, ` · ${rest}`];
}

/** Next train the other way: "AVE 03112 · cruce en ≈ 4 min · 9,1 km". */
function oncomingText(lang, o, onTrain) {
  const name = onTrain ? el("button", { class: "link", onclick: () => onTrain(o.i) }, o.title || "?") : o.title;
  const when = o.time_secs !== undefined && o.time_secs !== null
    ? t(lang, "meetIn", { time: formatDuration(lang, o.time_secs) })
    : "";
  return [name, ` · ${[when, formatDistance(lang, o.distance_m)].filter(Boolean).join(" · ")}`];
}

/** A UK train (plan 3): placed by Network Rail's timetable + TRUST delay. */
/** Trains placed by timetable plus a live delay (no GPS in the open data):
 * the UK, Ireland and France. Who publishes the delay and the timetable,
 * and where to see the operator's own live page, by the region's operator. */
const isPlaced = (info) => info.feed === "timetable" && !info.timetable_only;
const PLACED_SOURCES = {
  "National Rail": { by: "Network Rail", delay: "srcUkDelay", timetable: "srcUkTimetable", link: ["linkNationalRail", "https://www.nationalrail.co.uk/"] },
  // Their own sites are the ticket links (ticketSite): no second link.
  "Iarnród Éireann": { by: "NTA", delay: "srcIeDelay", timetable: "srcIeTimetable", link: null },
  SNCF: { by: "SNCF", delay: "srcFrDelay", timetable: "srcFrTimetable", link: null },
  NS: { by: "NDOV", delay: "srcNlDelay", timetable: "srcNlTimetable", link: null },
  // Finland's and Norway's trains without GPS.
  VR: { by: "Fintraffic", delay: "srcFiDelay", timetable: "srcFiTimetable", link: null },
  Entur: { by: "Entur", delay: "srcNoDelay", timetable: "srcNoTimetable", link: null },
  SBB: { by: "opentransportdata.swiss", delay: "srcChDelay", timetable: "srcChTimetable", link: null },
  Trafiklab: { by: "Trafiklab", delay: "srcSeDelay", timetable: "srcSeTimetable", link: null },
  "PKP PLK": { by: "PKP PLK", delay: "srcPlDelay", timetable: "srcPlTimetable", link: null },
  // Czechia: PID's trains from Golemio (GPS), the rest by CIS JŘ's timetable.
  ČD: { by: "PID", delay: "srcCzDelay", timetable: "srcCzTimetable", link: null },
  DSB: { by: "Rejseplanen", delay: "srcDkDelay", timetable: "srcDkTimetable", link: null },
  DB: { by: "DB", delay: "srcDeDelay", timetable: "srcDeTimetable", link: null },
};
/** Operators whose name on the sheet isn't their code in the data. */
const OPERATOR_NAMES = { TfNSW: "Transport for NSW", AT: "Auckland Transport" };
/** Who publishes a train and its delay: never another operator's name (it
 * was Renfe's or Network Rail's for those not listed). */
export const publisher = (op) => PLACED_SOURCES[op]?.by || OPERATOR_NAMES[op] || op;
const delayBy = (lang, op) => `${t(lang, "delay")}: ${t(lang, "sourceBy", { by: publisher(op) })}.`;
const sourcesBox = (lang, parts) => el("details", { class: "small muted sources" }, el("summary", {}, t(lang, "dataSources")), parts.join(" "));

function sourceNote(lang, info) {
  if (isPlaced(info)) {
    const src = PLACED_SOURCES[info.operator];
    const parts = [t(lang, src?.by === "Network Rail" ? "srcUkPos" : "srcPlacedPos")];
    if (!src) {
      if (info.delay_source) parts.push(delayBy(lang, info.operator));
      return [sourcesBox(lang, parts)];
    }
    if (info.delay_source) parts.push(t(lang, src.delay));
    parts.push(t(lang, src.timetable));
    return [
      el("details", { class: "small muted sources" }, el("summary", {}, t(lang, "dataSources")), parts.join(" ")),
      src.link && el("a", { class: "small", href: src.link[1], target: "_blank", rel: "noopener" }, `${t(lang, src.link[0])} ↗`),
    ].filter(Boolean);
  }
  // GPS outside Spain (Finland, Norway): their operator's sources.
  const gps = info.operator !== "Renfe" && PLACED_SOURCES[info.operator];
  if (gps) {
    const parts = [t(lang, "srcGpsPos", { by: gps.by })];
    if (info.delay_source) parts.push(t(lang, gps.delay));
    parts.push(t(lang, gps.timetable));
    return [el("details", { class: "small muted sources" }, el("summary", {}, t(lang, "dataSources")), parts.join(" "))];
  }
  // Any other operator (Toei, Transport for NSW…): its GPS, its delay or ours.
  if (info.operator && info.operator !== "Renfe") {
    const own = [t(lang, "srcGpsPos", { by: publisher(info.operator) })];
    if (info.delay_source === "renfe") own.push(delayBy(lang, info.operator));
    else if (info.delay_source) own.push(t(lang, "srcDelayEstimated"));
    return [sourcesBox(lang, own)];
  }
  const parts = [];
  parts.push(t(lang, info.feed === "vp_cer" ? "srcPosCer" : "srcPosLd"));
  if (info.delay_source === "renfe") parts.push(t(lang, "srcDelayRenfe"));
  else if (info.delay_source) parts.push(t(lang, "srcDelayEstimated"));
  if (info.origin) parts.push(t(lang, "srcTimetable"));
  const site = info.feed === "vp_cer" ? "https://tiempo-real.renfe.com/" : "https://tiempo-real.largorecorrido.renfe.com/";
  return [
    el(
      "details",
      { class: "small muted sources" },
      el("summary", {}, t(lang, "dataSources")),
      parts.join(" "),
    ),
    el("a", { class: "small", href: site, target: "_blank", rel: "noopener" }, t(lang, info.feed === "vp_cer" ? "linkRenfe" : "linkRenfeLd") + " ↗"),
  ];
}

/** Official pages for live information we can't reuse. */
export const OFFICIAL_LINKS = [
  ["linkAdif", "https://www.adif.es/viajeros/estado-de-la-red"],
  ["linkRenfe", "https://tiempo-real.renfe.com/"],
  ["linkRenfeLd", "https://tiempo-real.largorecorrido.renfe.com/"],
  ["linkOuigo", "https://www.ouigo.com/es/"],
  ["linkIryo", "https://iryo.eu/es"],
  ["linkAdifMap", "https://www.adif.es/sobre-adif/red-ferroviaria/mapa"],
];
const OPERATOR_SITES = { OUIGO: "https://www.ouigo.com/es/", "NI Railways": "https://www.translink.co.uk/" };

/** Where to buy tickets, by the region's operator, and by product where a
 * brand sells its own (docs/plan-operators.md). Spain's (OFFICIAL_LINKS)
 * and the UK's (National Rail, Translink) have their own links already. */
const TICKET_SITES = {
  SNCF: ["SNCF Connect", "https://www.sncf-connect.com/"],
  "SNCF/OUIGO": ["OUIGO", "https://www.ouigo.com/"],
  "SNCF/Lyria": ["TGV Lyria", "https://www.tgv-lyria.com/"],
  "SNCF/ICE": ["SNCF Connect", "https://www.sncf-connect.com/"],
  "Iarnród Éireann": ["Irish Rail", "https://www.irishrail.ie/"],
  CFL: ["CFL", "https://www.cfl.lu/"],
  VR: ["VR", "https://www.vr.fi/"],
  // Entur sells every Norwegian operator's tickets.
  Entur: ["Entur", "https://entur.no/"],
  NS: ["NS", "https://www.ns.nl/"],
  ZSSK: ["ZSSK", "https://www.zssk.sk/"],
  Elron: ["Elron", "https://elron.ee/"],
  SBB: ["SBB", "https://www.sbb.ch/"],
  ÖBB: ["ÖBB", "https://www.oebb.at/"],
  // Czechia: several operators; České dráhy sells for most of them.
  ČD: ["České dráhy", "https://www.cd.cz/"],
  Trenord: ["Trenord", "https://www.trenord.it/"],
  Trenitalia: ["Trenitalia", "https://www.trenitalia.com/"],
  // Italo's trains are in Trenitalia's file, route ITA.
  "Trenitalia/ITA": ["Italo", "https://www.italotreno.com/"],
  // MÁV sells GYSEV's tickets too.
  MÁV: ["MÁV", "https://jegy.mav.hu/"],
  // bahn.de sells nearly every German operator's tickets.
  DB: ["bahn.de", "https://www.bahn.de/"],
  SNCB: ["SNCB/NMBS", "https://www.belgiantrain.be/"],
  // Opal fares: Transport for NSW's trip planner.
  TfNSW: ["Transport for NSW", "https://transportnsw.info/"],
  // Myki fares: PTV's journey planner.
  PTV: ["PTV", "https://www.ptv.vic.gov.au/"],
  // Snapper and Motu fares: Metlink's journey planner.
  Metlink: ["Metlink", "https://www.metlink.org.nz/"],
  // AT HOP fares: Auckland Transport's journey planner.
  AT: ["Auckland Transport", "https://at.govt.nz/"],
  DSB: ["DSB", "https://www.dsb.dk/"],
  // Koleo sells most Polish operators' tickets.
  "PKP PLK": ["Koleo", "https://koleo.pl/"],
};

/** [name, url] of the site selling this train's tickets, or null. */
export function ticketSite(operator, route) {
  return TICKET_SITES[`${operator}/${route}`] || TICKET_SITES[operator] || null;
}

export function officialLinks(lang) {
  return [
    el("h3", {}, t(lang, "otherSources")),
    el(
      "ul",
      { class: "links" },
      OFFICIAL_LINKS.map(([k, href]) =>
        el("li", {}, el("a", { href, target: "_blank", rel: "noopener" }, `${t(lang, k)} ↗`)),
      ),
    ),
  ];
}

function gaugeName(lang, mm) {
  return { 1668: "gaugeIberian", 1435: "gaugeStandard", 1000: "gaugeMetric", 1: "gaugeDual" }[mm];
}

/** Popup body for one train (engine.trainJson). */
/** Required by the Copernicus WorldDEM-30 licence for modified data. */
export const COPERNICUS_NOTICE =
  "Produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 " +
  "provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge " +
  "of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.";

/** Gradient label: "+12 ‰ uphill", "−8 ‰ downhill", "level". */
function gradeText(lang, g) {
  if (Math.abs(g) < 2) return t(lang, "gradeLevel");
  return t(lang, g > 0 ? "gradeUp" : "gradeDown", { v: Math.abs(g) });
}

const SVG = "http://www.w3.org/2000/svg";
function svg(tag, attrs, ...children) {
  const e = document.createElementNS(SVG, tag);
  for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, String(v));
  for (const c of children) if (c) e.append(c);
  return e;
}

/** Small height-profile chart of the trip with the train's position. */
export function profileChart(lang, p) {
  if (!p || !p.km?.length) return null;
  const known = p.h.filter((h) => h !== null);
  if (known.length < 2) return null;
  const W = 260, H = 64, pad = 2;
  const lo = Math.min(...known), hi = Math.max(...known);
  const span = Math.max(hi - lo, 50); // don't blow 5 m of noise up into cliffs
  const total = p.km[p.km.length - 1] || 1;
  const x = (km) => pad + (km / total) * (W - 2 * pad);
  const y = (h) => H - pad - ((h - lo) / span) * (H - 2 * pad - 10);
  let d = "";
  let pen = false;
  p.km.forEach((km, i) => {
    const h = p.h[i];
    if (h === null) { pen = false; return; }
    d += `${pen ? "L" : "M"}${x(km).toFixed(1)},${y(h).toFixed(1)}`;
    pen = true;
  });
  const chart = svg("svg", { viewBox: `0 0 ${W} ${H}`, class: "profile", role: "img", "aria-label": t(lang, "profile") });
  chart.append(svg("path", { d, class: "profile-line" }));
  if (p.at !== null && p.at !== undefined) {
    const i = Math.max(0, p.km.findIndex((k) => k >= p.at));
    const h = p.h[i];
    if (h !== null) chart.append(svg("circle", { cx: x(p.at).toFixed(1), cy: y(h).toFixed(1), r: 3.5, class: "profile-train" }));
  }
  return el(
    "div",
    { class: "profile-box" },
    chart,
    el("div", { class: "small muted profile-scale" },
      el("span", {}, `${Math.round(lo)}–${Math.round(hi)} m`),
      el("span", {}, `${Math.round(total)} km`)),
  );
}

/** About panel: what TrainRadar is, where the live data comes from, legal
 * pages, licences, and (when configured) the app and coffee links. The
 * coffee link is web only, never inside the Android app. */
export function aboutPanel(lang, { spain = true, countryName = "", credit = "", playUrl = "", coffeeUrl = "", platform = "web", feedMode = "fallback", onSettings = null, version = "dev" } = {}) {
  const link = (href, text) => el("a", { href, target: "_blank", rel: "noopener" }, text);
  const out = [el("p", {}, spain ? t(lang, "aboutText") : t(lang, "aboutTextCountry", { country: countryName }))];
  if (onSettings) {
    out.push(el("p", {}, el("button", { class: "pill", type: "button", id: "settings-btn", onclick: onSettings }, `⚙ ${t(lang, platform === "android" ? "settingsPro" : "settings")}`)));
  }
  // Google's official badge (icons/play/<lang>.png), its text as the alt.
  if (playUrl && platform === "web") out.push(el("p", {}, el("a", { class: "play-badge", href: playUrl, target: "_blank", rel: "noopener" }, el("img", { src: `icons/play/${lang}.png`, alt: t(lang, "getApp"), width: "155", height: "60" }))));
  if (coffeeUrl && platform === "web") out.push(el("p", {}, link(coffeeUrl, `☕ ${t(lang, "coffee")}`)));
  // Where Spain's live data comes from (a copy of Renfe's open data).
  if (spain) out.push(el("p", { class: "small muted" }, t(lang, "feedSource", { source: t(lang, feedMode === "live" ? "feedLive" : "feedProxy") })));
  if (!spain && credit) {
    // The country's sources and licences: the credit line's own text (a
    // fixed string from i18n.js, with its links).
    const p = el("p", { class: "small about-credit" });
    p.innerHTML = credit;
    out.push(el("h3", {}, t(lang, "aboutData")), p);
  }
  out.push(el("h3", {}, t(lang, "legal")));
  out.push(
    el(
      "ul",
      { class: "links" },
      [
        ["legal/privacy.html", "legalPrivacy"],
        ["legal/terms.html", "legalTerms"],
        ["legal/provider.html", "legalProvider"],
        ["legal/licences.html", "legalLicences"],
      ].map(([href, k]) => el("li", {}, link(href, t(lang, k)))),
    ),
  );
  if (platform === "web" && spain) {
    // Guide pages (static text on the site; not bundled in the app): Spain's.
    const guides = lang === "en"
      ? [["en/spain-train-delays/", "guideDelays"], ["en/renfe-delay-compensation/", "guideClaims"]]
      : [["retrasos-trenes-renfe/", "guideDelays"], ["indemnizacion-retrasos-renfe/", "guideClaims"]];
    out.push(el("h3", {}, t(lang, "guides")));
    out.push(el("ul", { class: "links" }, guides.map(([href, k]) => el("li", {}, el("a", { href }, t(lang, k))))));
  }
  if (spain) out.push(...officialLinks(lang)); // Renfe's and Adif's pages
  out.push(el("p", { class: "small" }, link("https://github.com/StructuralWizard/TrainRadar", `${t(lang, "sourceCode")} ↗`)));
  out.push(el("p", { class: "small" }, link("https://github.com/StructuralWizard/TrainRadar/issues/new/choose", `${t(lang, "moreFeedback")} ↗`)));
  out.push(el("p", { class: "small muted", id: "about-version" }, t(lang, "aboutBy", { v: version })));
  return out;
}

export function trainPopup(lang, info, network, onIncidents, opts = {}) {
  const { fav = null, onShare = null, trip = null } = opts;
  const title = el(
    "div",
    { class: "popup-title", style: info.timetable_only ? `color:${SCHEDULED_COLOR}` : null },
    trainTitle(info),
  );
  const sub = trainSub(lang, info, network);
  return el(
    "div",
    { class: "popup" },
    title,
    sub.length ? el("div", { class: "muted" }, sub.join(" · ")) : null,
    popupActions(lang, fav, onShare),
    trip && info.origin
      ? el(
          "div",
          { class: "popup-actions" },
          el(
            "button",
            { class: "pill small trip-btn", type: "button", "aria-pressed": String(trip.on), onclick: trip.onToggle },
            trip.on ? `🧳 ${t(lang, "tripOn")}` : `🧳 ${t(lang, trip.pro ? "tripStart" : "tripStartPro")}`,
          ),
        )
      : null,
    trainRows(lang, info, onIncidents, opts),
  );
}

/** Cancelled, stopped, timetable only, notices: shown first. */
export function trainAlerts(lang, info, onIncidents) {
  const rows = [];
  if (info.canceled) rows.push(el("div", { class: "badge badge-red" }, t(lang, "canceled")));
  if (info.timetable_only && String(info.trip_id || "").startsWith("est-")) {
    // Singapore: drawn from the line's frequency, not a timetable.
    rows.push(el("div", { class: "notice-box" }, t(lang, "estimatedPosition")));
  } else if (info.timetable_only) {
    rows.push(el("div", { class: "notice-box" }, t(lang, info.operator === "NI Railways" ? "timetableOnlyNi" : info.operator === "TfL" ? "timetableOnlyTfl" : "timetableOnly", { op: info.operator })));
  }
  if (info.stopped) {
    const vars = { a: info.stopped.after, b: info.stopped.before, t: formatDuration(lang, Date.now() / 1000 - info.stopped.since) };
    rows.push(el("div", { class: "badge badge-red" }, t(lang, info.stopped.confirmed ? "stoppedConfirmed" : "stoppedLikely", vars)));
  }
  // Notices first: they matter more than the details below, and the end of
  // a long popup can sit behind the bottom buttons on a phone.
  if (info.incidents > 0 && onIncidents) {
    rows.push(
      el(
        "button",
        { class: "link warn", onclick: () => onIncidents(info) },
        info.incidents === 1 ? t(lang, "trainIncident") : t(lang, "trainIncidents", { n: info.incidents }),
      ),
    );
  }
  return rows;
}

/** "Cercanías Madrid · Vía 6". */
export function trainSub(lang, info, network) {
  const sub = [];
  if (info.feed === "vp_cer" && network) sub.push(network);
  if (info.platform) sub.push(t(lang, "platform", { p: info.platform }));
  return sub;
}

/**
 * A train's details, as rows. `skip`: parts the caller already shows
 * ("route", "next", "delay", "history", "speed", "accessible", "position",
 * "app") — the phone sheet has its own header, stops list and meta line.
 */
export function trainRows(
  lang,
  info,
  onIncidents,
  { napDate, profile, onTrain, appUrl, history, proLink = null, onHistory = null } = {},
  skip = new Set(),
) {
  const rows = skip.has("alerts") ? [] : trainAlerts(lang, info, onIncidents);
  if (info.origin) {
    if (!skip.has("route")) {
      rows.push(row(t(lang, "from"), info.origin));
      rows.push(row(t(lang, "to"), info.destination));
    }
  } else {
    rows.push(el("div", { class: "muted" }, t(lang, "unmatched")));
  }
  if (info.next_stop && !skip.has("next")) {
    rows.push(
      row(
        t(lang, "nextStop"),
        info.next_stop,
        info.next_arrival ? ` ${t(lang, "at", { time: formatClock(info.next_arrival) })}` : "",
      ),
    );
  }
  const cls = info.delay === null ? 3 : info.delay < 300 ? 0 : info.delay < 900 ? 1 : 2;
  if (!skip.has("delay")) rows.push(
    row(
      t(lang, "delay"),
      el("strong", { style: `color:${COLORS[cls]}` }, formatDelay(lang, info.delay)),
      info.delay_source
        ? el("span", { class: "muted" }, ` (${isPlaced(info) || (info.operator && info.operator !== "Renfe" && info.delay_source === "renfe") ? t(lang, "sourceBy", { by: publisher(info.operator) }) : t(lang, info.delay_source === "renfe" ? "sourceRenfe" : "sourceEstimated")})`)
        : "",
    ),
  );
  if (history && info.origin && !skip.has("history")) rows.push(historyBox(lang, history, appUrl, proLink, onHistory));
  // A timetabled 0 km/h just means "dwelling at a station": not worth a row.
  if (!skip.has("speed") && info.speed_kmh !== null && info.speed_kmh !== undefined && (info.speed_measured || info.speed_kmh > 0)) {
    rows.push(
      row(t(lang, "speed"), t(lang, info.speed_measured ? "speedMeasured" : "speedScheduled", { v: info.speed_kmh })),
    );
  }
  if ((info.gauge_mm || info.max_kmh || info.tracks || info.electrified)) {
    const parts = [];
    if (info.tracks) parts.push(t(lang, info.tracks === 1 ? "trackSingle" : info.tracks === 2 ? "trackDouble" : "trackMany", { n: info.tracks }));
    if (info.electrified) parts.push(t(lang, info.electrified === 2 ? "electrified" : "notElectrified"));
    const g = gaugeName(lang, info.gauge_mm);
    if (g) parts.push(t(lang, g));
    if (info.max_kmh) parts.push(t(lang, "maxSpeed", { v: info.max_kmh }));
    const src = info.tracks || info.electrified ? "trackSourceIgn" : "trackSource";
    rows.push(row(t(lang, "track"), parts.join(" · "), el("span", { class: "muted" }, ` ${t(lang, src)}`)));
  }
  if (info.grade_permille !== undefined) {
    rows.push(
      row(
        t(lang, "grade"),
        gradeText(lang, info.grade_permille),
        el("span", { class: "muted" }, ` · ${t(lang, "altitude", { v: info.altitude_m })}`),
      ),
    );
    const chart = profileChart(lang, profile);
    if (chart) rows.push(chart);
    rows.push(el("details", { class: "small muted" }, el("summary", {}, t(lang, "gradeSource")), COPERNICUS_NOTICE));
  }
  if (info.accessible && !skip.has("accessible")) rows.push(el("div", { class: "small" }, t(lang, info.accessible === "yes" ? "accessibleYes" : "accessibleNo")));
  const age = formatAgo(lang, info.fix_age);
  if (info.timetable_only && info.operator === "NI Railways") {
    // Northern Ireland (plan 4): Translink's timetable, OGL.
    rows.push(el("div", { class: "small muted" }, t(lang, "timetableSourceNi")));
    rows.push(el("a", { class: "small", href: OPERATOR_SITES["NI Railways"], target: "_blank", rel: "noopener" }, t(lang, "operatorLive", { op: "Translink" })));
  } else if (info.timetable_only && info.operator === "OUIGO") {
    // OUIGO in Spain: its timetable from the NAP (MITRAMS's credit).
    const site = OPERATOR_SITES[info.operator];
    if (napDate) rows.push(el("div", { class: "small muted" }, t(lang, "timetableSource", { date: formatDay(lang, napDate) })));
    if (site) rows.push(el("a", { class: "small", href: site, target: "_blank", rel: "noopener" }, t(lang, "operatorLive", { op: info.operator })));
    rows.push(el("a", { class: "small", href: "https://www.transportes.gob.es/", target: "_blank", rel: "noopener" }, "Powered by MITRAMS"));
  } else if (info.timetable_only && !String(info.trip_id || "").startsWith("est-")) {
    // Another country with no live data yet (Luxembourg): by timetable.
    rows.push(el("div", { class: "small muted" }, t(lang, "timetableOnly")));
  }
  const tickets = ticketSite(info.operator, info.route);
  if (tickets && !skip.has("tickets")) {
    rows.push(el("a", { class: "small", href: tickets[1], target: "_blank", rel: "noopener" }, t(lang, "operatorTickets", { op: tickets[0] })));
  }
  if (!info.timetable_only && !skip.has("position")) rows.push(
    row(
      t(lang, "position"),
      // Under a minute old, the dot is effectively at the GPS fix.
      info.position === "scheduled"
        ? t(lang, "ukPosition") // the UK: no GPS in its open data (plan 3)
        : info.position === "gps" || info.fix_age < 60
          ? t(lang, "gpsAgo", { age })
          : t(lang, "estimatedPos", { age }),
    ),
  );
  if (info.origin && !skip.has("gaps")) {
    rows.push(row(t(lang, "ahead"), gapText(lang, info.ahead, onTrain)));
    rows.push(row(t(lang, "behind"), gapText(lang, info.behind, onTrain)));
    if (info.oncoming) rows.push(row(t(lang, "oncoming"), oncomingText(lang, info.oncoming, onTrain)));
  }
  if (!info.timetable_only) rows.push(...sourceNote(lang, info));
  if (appUrl && info.origin && !skip.has("app")) {
    rows.push(el("a", { class: "small app-link", href: appUrl, target: "_blank", rel: "noopener" }, `🔔 ${t(lang, "appAlerts")}`));
  }
  return rows;
}

/** ☆ Save / ★ Saved and Share buttons under a popup's title. */
function popupActions(lang, fav, onShare) {
  if (!fav && !onShare) return null;
  return el(
    "div",
    { class: "popup-actions" },
    fav
      ? el(
          "button",
          { class: "pill small fav-btn", type: "button", "aria-pressed": String(fav.on), onclick: fav.onToggle },
          fav.on ? `★ ${t(lang, "favOn")}` : `☆ ${t(lang, "favAdd")}`,
        )
      : null,
    onShare ? el("button", { class: "pill small", type: "button", onclick: onShare }, t(lang, "share")) : null,
    fav?.full ? el("div", { class: "small muted fav-full" }, t(lang, "favFull", { n: fav.limit })) : null,
  );
}

/** Settings: TrainRadar Pro and tips (Android app), backup of the user's
 * own data (both). `pro`: entitlement.decide()'s result; `catalogue`:
 * Billing.catalogue() (null outside the app or before Play answers). */
export function settingsPanel(lang, { platform, pro, catalogue, message, onBuy, onRestore, onManage, onExport, onImport, onDelete, reports = null }) {
  const out = [];
  // Travellers' reports (the UK): on or off, which withdraws consent as
  // easily as it was given, and deleting this phone's reports.
  if (reports) {
    out.push(el("h3", {}, t(lang, "reportsTitle")));
    out.push(el("p", { class: "small" }, t(lang, "reportsSetting")));
    out.push(el("p", { class: reports.on ? "pro-on" : "muted", id: "reports-state" }, t(lang, reports.on ? "reportsStateOn" : "reportsStateOff")));
    out.push(
      el(
        "p",
        { class: "popup-actions" },
        el("button", { class: "pill small", type: "button", id: "reports-toggle", onclick: reports.onToggle }, t(lang, reports.on ? "reportsTurnOff" : "reportsTurnOn")),
        el("button", { class: "pill small", type: "button", id: "reports-forget", onclick: reports.onForget }, t(lang, "reportsForget")),
      ),
    );
  }
  if (platform === "android") {
    const sub = catalogue?.find((p) => p.kind === "subscription" && p.sell !== false);
    out.push(el("h3", {}, "TrainRadar Pro"));
    out.push(el("p", { class: pro?.pro ? "pro-on" : "muted", id: "pro-state" }, t(lang, `proState_${pro?.state || "none"}`)));
    out.push(el("p", { class: "small" }, t(lang, "proIncludes")));
    out.push(el("ul", { class: "small pro-features" }, ["proFavourites", "proShortcuts", "proTrips", "proAlerts", "proWidget", "proHistory", "proCommute", "proReplay", "proNotices"].map((k) => el("li", {}, t(lang, k)))));
    // Mis viajes, Moviola, Trayecto habitual, alerts and widget: in "Más".
    if (pro?.pro) out.push(el("p", { class: "small muted", id: "pro-in-more" }, t(lang, "proInMore")));
    out.push(el("p", { class: "small muted" }, t(lang, "proSoon")));
    // Two ways to buy: yearly, or once for life. A yearly subscriber can still
    // buy for life (told to cancel the subscription in Play themselves).
    const life = catalogue?.find((p) => p.kind === "lifetime");
    const lifeBtn = life?.canBuy && pro?.state !== "lifetime"
      ? el("button", { class: pro?.pro ? "pill" : "pill pill-strong", type: "button", id: "pro-buy-lifetime", onclick: () => onBuy(life.id, { hasSub: pro?.state === "active" }) }, t(lang, "proBuyLifetime", { price: life.price || "" }))
      : null;
    if (!pro?.pro) {
      out.push(
        el(
          "p",
          { class: "popup-actions" },
          sub?.canBuy ? el("button", { class: "pill pill-strong", type: "button", id: "pro-buy", onclick: () => onBuy(sub.id) }, t(lang, "proBuy", { price: sub.price || "" })) : null,
          lifeBtn,
          !sub?.canBuy && !lifeBtn ? el("span", { class: "small muted" }, t(lang, catalogue ? "proUnavailable" : "proLoading")) : null,
        ),
      );
      out.push(el("p", { class: "small muted" }, t(lang, "proTerms")));
      if (lifeBtn) out.push(el("p", { class: "small muted", id: "pro-lifetime-note" }, t(lang, "proLifetimeNote")));
    } else if (lifeBtn && pro?.state === "active") {
      out.push(el("p", {}, lifeBtn));
      out.push(el("p", { class: "small muted", id: "pro-lifetime-note" }, `${t(lang, "proLifetimeNote")} ${t(lang, "proLifetimeHasSub")}`));
    }
    out.push(
      el(
        "p",
        { class: "popup-actions" },
        el("button", { class: "pill small", type: "button", id: "pro-restore", onclick: onRestore }, t(lang, "proRestore")),
        pro?.pro && pro?.state !== "lifetime" ? el("button", { class: "pill small", type: "button", onclick: onManage }, t(lang, "proManage")) : null,
      ),
    );
    const tips = (catalogue || []).filter((p) => p.kind === "tip" && p.canBuy);
    if (tips.length) {
      out.push(el("h3", {}, t(lang, "tipsTitle")));
      out.push(el("p", { class: "small" }, t(lang, "tipsText")));
      out.push(el("p", { class: "popup-actions" }, tips.map((p) => el("button", { class: "pill small", type: "button", onclick: () => onBuy(p.id) }, `${t(lang, `tip_${p.id}`)} · ${p.price || ""}`))));
    }
  }
  out.push(el("h3", {}, t(lang, "backupTitle")));
  out.push(el("p", { class: "small" }, t(lang, platform === "android" ? "backupAuto" : "backupWeb")));
  const file = el("input", { type: "file", accept: "application/json,.json", id: "import-file", hidden: true, onchange: (e) => e.target.files?.[0] && onImport(e.target.files[0]) });
  out.push(
    el(
      "p",
      { class: "popup-actions" },
      el("button", { class: "pill small", type: "button", id: "backup-export", onclick: onExport }, t(lang, "backupExport")),
      el("button", { class: "pill small", type: "button", id: "backup-import", onclick: () => file.click() }, t(lang, "backupImport")),
      file,
    ),
  );
  out.push(el("p", {}, el("button", { class: "pill small danger", type: "button", id: "delete-all", onclick: onDelete }, t(lang, "deleteAll"))));
  if (message) out.push(el("p", { class: "small notice-box", id: "settings-msg", role: "status" }, message));
  return out;
}


/** Bars of on-time share per day (green ≥ 80 %, amber ≥ 60 %, red below). */
export function punctualityChart(lang, series) {
  const w = 300;
  const h = 90;
  const n = Math.max(series.length, 1);
  const bw = w / n;
  const color = (p) => (p >= 80 ? "#16a34a" : p >= 60 ? "#f59e0b" : "#dc2626");
  const bars = series.map((d, i) => {
    const bh = Math.max(1, (d.onTimePct / 100) * h);
    return svg("rect", { x: (i * bw).toFixed(2), y: (h - bh).toFixed(2), width: Math.max(bw - (n > 60 ? 0 : 1), 0.5).toFixed(2), height: bh.toFixed(2), fill: color(d.onTimePct) },
      svg("title", {}, document.createTextNode(`${d.date}: ${d.onTimePct} % ${t(lang, "histOnTime")}`)));
  });
  return svg("svg", { viewBox: `0 0 ${w} ${h + 14}`, class: "history-chart", role: "img", "aria-label": t(lang, "histChart") },
    svg("line", { x1: 0, y1: h * 0.2, x2: w, y2: h * 0.2, stroke: "#cbd5e1", "stroke-dasharray": "3 3" }),
    ...bars,
    svg("text", { x: 0, y: h + 12, "font-size": 9, fill: "#64748b" }, document.createTextNode(series[0]?.date || "")),
    svg("text", { x: w, y: h + 12, "font-size": 9, fill: "#64748b", "text-anchor": "end" }, document.createTextNode(series[series.length - 1]?.date || "")));
}

/** The history screen: range buttons (longer ranges with Pro), the chart of
 * the line or station, and for a train its runs. */
export function historyPanel(lang, { title, series, runs, days, ranges, onRange, onPro, state, since = null, sinceShort = false, officialUrl = null }) {
  const out = [el("p", {}, el("strong", {}, title))];
  out.push(
    el(
      "p",
      { class: "popup-actions" },
      ranges.map((r) =>
        el(
          "button",
          { class: "pill small", type: "button", "aria-pressed": String(r.days === days), onclick: () => (r.locked ? onPro?.() : onRange(r.days)) },
          `${t(lang, "histDays", { n: r.days })}${r.locked ? " 🔒" : ""}`,
        ),
      ),
    ),
  );
  // When the history starts, and Renfe's own monthly figures (another method).
  const sinceDate = since ? formatDay(lang, Date.parse(`${since}T12:00:00Z`) / 1000) : "";
  const footer = [];
  if (since) footer.push(el("p", { class: "small muted", id: "hist-since" }, t(lang, sinceShort ? "histSinceShort" : "histSince", { date: sinceDate })));
  if (officialUrl) {
    footer.push(
      el(
        "p",
        { class: "small" },
        el("a", { href: officialUrl, target: "_blank", rel: "noopener", id: "hist-official" }, `${t(lang, "histOfficial")} ↗`),
        el("span", { class: "muted" }, ` ${t(lang, "histOfficialNote")}`),
      ),
    );
  }
  if (state === "loading") return [...out, el("p", { class: "muted" }, t(lang, "loading"))];
  if (state === "error") return [...out, el("p", { class: "muted" }, t(lang, "histUnavailable")), ...footer];
  if (!series.length && !(runs || []).length) return [...out, el("p", { class: "muted" }, t(lang, "histNone")), ...footer];
  if (series.length) {
    const avg = Math.round(series.reduce((a, d) => a + d.onTimePct, 0) / series.length);
    out.push(el("p", { class: "small" }, t(lang, "histAvg", { p: avg, d: series.length })), punctualityChart(lang, series));
  }
  if (runs?.length) {
    out.push(el("h3", {}, t(lang, "histRuns2")));
    out.push(
      el(
        "ul",
        { class: "board" },
        [...runs].reverse().slice(0, 30).map((r) => {
          const d = r.arr_delay_min ?? r.last_delay_min ?? null;
          return el(
            "li",
            {},
            el("span", {}, r.date.split("-").reverse().join("/")),
            " ",
            el("span", { class: "board-delay" }, r.cancelled ? t(lang, "canceled") : d === null ? "—" : formatDelay(lang, d * 60)),
          );
        }),
      ),
    );
  }
  out.push(el("p", { class: "small muted" }, t(lang, "histNote")), ...footer);
  return out;
}

/** Commute mode (Pro): the next trains from one saved station to another. */
/**
 * A commute's saved trains (Pro, plan journeys J3): today's state of each
 * train and change, then the days, the reminder and which alerts.
 */
export function savedJourneyBox(lang, { journey, status, today, native, alerts = true, onTrain, onAlternatives, onUpdate, onForget }) {
  const short = t(lang, "dayShort").split(",");
  const long = t(lang, "dayLong").split(",");
  const runs = journey.days.includes(today);
  const items = [];
  journey.legs.forEach((l, i) => {
    const st = status.legs[i];
    if (i > 0) {
      const c = status.changes[i - 1];
      const min = Math.round(c.margin / 60);
      items.push(el("li", { class: `journey-change small${c.risk ? " at-risk" : ""}` }, t(lang, c.risk ? "jChangeShort" : "jChange", { station: c.at, min: Math.max(0, min) })));
    }
    const label = [l.route, l.number].filter(Boolean).join(" ");
    const state = !runs ? "" : st.canceled ? t(lang, "canceled") : st.delay === null ? "" : formatDelay(lang, st.delay);
    const tone = st.canceled ? "major" : st.delay >= 900 ? "major" : st.delay >= 300 ? "minor" : "ok";
    items.push(
      el(
        "li",
        { class: "journey-leg" },
        el(
          "div",
          { class: "journey-leg-btn" },
          el(
            "span",
            { class: "route-main" },
            el("span", { class: "journey-leg-times" }, el("strong", {}, l.dep), " – ", l.arr),
            el("span", { class: "journey-leg-train" }, onTrain ? el("button", { type: "button", class: "link", onclick: () => onTrain(l) }, el("strong", {}, label)) : el("strong", {}, label)),
            el("span", { class: "small muted" }, `${l.from_name} → ${l.to_name}`, st.platform ? ` · ${st.platform}` : ""),
          ),
          el("span", { class: `route-delay tone-text-${tone}` }, state),
        ),
      ),
    );
  });
  const warn = !runs
    ? null
    : status.legs.findIndex((x) => x.canceled) >= 0
      ? t(lang, "jCanceled", { train: [journey.legs[status.legs.findIndex((x) => x.canceled)].route, journey.legs[status.legs.findIndex((x) => x.canceled)].number].filter(Boolean).join(" ") })
      : status.broken
        ? t(lang, "jBroken")
        : null;
  const dayChips = el(
    "p",
    { class: "journey-days", role: "group", "aria-label": t(lang, "jDays") },
    short.map((d, i) => {
      const on = journey.days.includes(i + 1);
      return el(
        "button",
        {
          type: "button",
          class: on ? "pill small pill-strong" : "pill small",
          "aria-pressed": String(on),
          "aria-label": long[i],
          "data-day": String(i + 1),
          onclick: () => onUpdate({ days: on ? journey.days.filter((x) => x !== i + 1) : [...journey.days, i + 1] }),
        },
        d,
      );
    }),
  );
  const remind = el(
    "select",
    { id: "journey-remind", "aria-label": t(lang, "jRemind"), onchange: (e) => onUpdate({ remind: Number(e.target.value) }) },
    [0, 15, 30, 45, 60, 90].map((m) => el("option", { value: String(m), selected: m === journey.remind }, m ? t(lang, "jRemindMin", { min: m }) : t(lang, "jRemindOff"))),
  );
  const kinds = [
    ["delay", "jNotifyDelay"],
    ["risk", "jNotifyRisk"],
    ["remind", "jNotifyRemind"],
    ["platform", "jNotifyPlatform"],
    ["stations", "jNotifyStations"],
  ];
  return el(
    "section",
    { class: "journey-saved", id: "journey-saved" },
    el("h3", { class: "group-h" }, t(lang, "jSaved"), el("span", { class: "muted small" }, ` · ${runs ? t(lang, "jToday") : t(lang, "jNotToday", { days: journey.days.map((d) => short[d - 1]).join(" ") })}`)),
    el("ol", { class: "journey-legs" }, items),
    warn ? el("p", { class: "small warn", id: "journey-warn" }, warn) : null,
    el(
      "p",
      { class: "popup-actions" },
      el("button", { class: "pill small", type: "button", id: "journey-alt", onclick: onAlternatives }, t(lang, "jAlternatives")),
      el("button", { class: "pill small", type: "button", id: "journey-forget", onclick: onForget }, t(lang, "jForget")),
    ),
    el("p", { class: "small" }, el("strong", {}, t(lang, "jDays"))),
    dayChips,
    el("p", { class: "small journey-remind" }, el("label", { for: "journey-remind" }, `${t(lang, "jRemind")}: `), remind),
    alerts ? el("p", { class: "small" }, el("strong", {}, t(lang, "jNotify"))) : null,
    alerts
      ? el(
          "ul",
          { class: "journey-notify" },
          kinds.map(([k, label]) =>
            el(
              "li",
              {},
              el(
                "label",
                { class: "small" },
                el("input", { type: "checkbox", "data-kind": k, checked: journey.notify[k], onchange: (e) => onUpdate({ notify: { [k]: e.target.checked } }) }),
                ` ${t(lang, label)}`,
              ),
            ),
          ),
        )
      : el("p", { class: "small muted", id: "journey-no-alerts" }, t(lang, "nativeSpainOnly")),
    native || !alerts ? null : el("p", { class: "small muted" }, t(lang, "jNotifyNative")),
  );
}

export function commutePanel(lang, { from, to, rows, list = [], active = -1, draft = null, note = "", saved = null, onSelect = () => {}, onTrain, onSwap, onClear }) {
  const out = [];
  if (note) out.push(el("p", { class: "small" }, note));
  // Saved commutes as tabs when there's more than one.
  if (list.length > 1) {
    out.push(
      el(
        "p",
        { class: "commute-tabs" },
        list.map((c, i) =>
          el(
            "button",
            { class: i === active ? "pill small pill-strong" : "pill small", type: "button", "aria-pressed": String(i === active), onclick: () => onSelect(i) },
            `${c.from.name} → ${c.to.name}`,
          ),
        ),
      ),
    );
  }
  const help = el("p", { class: "small muted" }, draft ? t(lang, "commuteDraft", { station: draft.name }) : t(lang, list.length ? "commuteAddHelp" : "commuteHelp"));
  if (!from || !to) return [...out, help];
  const clock = (u) => formatClock(u);
  out.push(el("p", {}, el("strong", {}, `${from.name} → ${to.name}`)));
  if (saved) out.push(saved);
  out.push(
    rows.length
      ? el(
          "ul",
          { class: "board" },
          rows.map((r) =>
            el(
              "li",
              {},
              el("span", { class: "board-time" }, clock(r.expected_dep)),
              " ",
              r.live ? el("button", { class: "link", onclick: () => onTrain(r) }, el("strong", {}, `${r.route} ${r.number}`)) : el("strong", {}, `${r.route} ${r.number}`),
              el("span", { class: "board-main muted" }, ` ${t(lang, "commuteArrives", { time: clock(r.expected_arr) })}`),
              " ",
              el("span", { class: "board-delay" }, r.canceled ? t(lang, "canceled") : formatDelay(lang, r.delay)),
            ),
          ),
        )
      : el("p", { class: "muted" }, t(lang, "commuteNone")),
  );
  out.push(
    el(
      "p",
      { class: "popup-actions" },
      el("button", { class: "pill small", type: "button", onclick: onSwap }, t(lang, "commuteSwap")),
      el("button", { class: "pill small", type: "button", onclick: onClear }, t(lang, "commuteClear")),
    ),
  );
  out.push(help);
  return out;
}

/** My trips (Pro): monthly figures, then each trip with its claim summary,
 * image card and delete. */
export function tripsPanel(lang, { trips, stats, message = "", onClaim, onCard, onDelete, onCsv, onDeleteAll }) {
  if (!trips.length) return [el("p", { class: "muted" }, t(lang, "tripsEmpty"))];
  const out = [];
  if (message) out.push(el("p", { class: "small warn", id: "trips-msg" }, message));
  if (stats.length) {
    out.push(
      el(
        "table",
        { class: "small trips-stats" },
        el("tr", {}, ["tripsMonth", "tripsCount", "tripsLate", "tripsAvg"].map((k) => el("th", {}, t(lang, k)))),
        stats.map((m) => el("tr", {}, el("td", {}, m.month), el("td", {}, String(m.trips)), el("td", {}, m.latePct === null ? "—" : `${m.latePct} %`), el("td", {}, m.avgDelay === null ? "—" : `${m.avgDelay} min`))),
      ),
    );
  }
  const list = [...trips].sort((a, b) => b.startedAt - a.startedAt);
  out.push(
    el(
      "ul",
      { class: "board trips-list" },
      list.map((tr) => {
        const d = tr.arrDelayMin ?? tr.lastDelayMin;
        // Three lines, so nothing overlaps on a narrow phone: train and
        // delay; date and route; actions.
        return el(
          "li",
          {},
          el(
            "div",
            { class: "trip-head" },
            el("strong", {}, tr.label),
            el(
              "span",
              { class: "board-delay" },
              tr.endedAt ? (d === null ? "—" : formatDelay(lang, d * 60)) : t(lang, "tripLive"),
              tr.estimated ? el("span", { class: "small muted" }, ` ${t(lang, "tripEstimated")}`) : null,
            ),
          ),
          el("div", { class: "small muted" }, `${tr.day.split("-").reverse().join("/")} · ${tr.origin} → ${tr.destination}`),
          el(
            "div",
            { class: "popup-actions" },
            tr.endedAt ? el("button", { class: "pill small", type: "button", onclick: () => onClaim(tr) }, t(lang, "tripClaim")) : null,
            tr.endedAt ? el("button", { class: "pill small", type: "button", onclick: () => onCard(tr) }, t(lang, "tripCard")) : null,
            el("button", { class: "pill small", type: "button", "aria-label": t(lang, "tripDelete"), onclick: () => onDelete(tr) }, "✕"),
          ),
        );
      }),
    ),
  );
  out.push(el("p", { class: "small muted" }, t(lang, "tripsNote")));
  out.push(
    el(
      "p",
      { class: "popup-actions" },
      el("button", { class: "pill small", type: "button", id: "trips-csv", onclick: onCsv }, t(lang, "tripsCsv")),
      el("button", { class: "pill small danger", type: "button", onclick: onDeleteAll }, t(lang, "tripsDeleteAll")),
    ),
  );
  return out;
}

/** The claim helper: the facts, a copy button and Renfe's official page. */
export function claimBox(lang, text, url, onCopy) {
  return [
    el("p", { class: "small" }, t(lang, "claimIntro")),
    el("pre", { class: "claim-text", id: "claim-text" }, text),
    el(
      "p",
      { class: "popup-actions" },
      el("button", { class: "pill small", type: "button", onclick: onCopy }, t(lang, "claimCopy")),
      el("a", { class: "pill small", href: url, target: "_blank", rel: "noopener" }, `${t(lang, "claimRenfe")} ↗`),
    ),
    el("p", { class: "small muted" }, t(lang, "claimNote")),
  ];
}

/** The favourites sheet: each station, then `middle` (the usual commutes,
 * on Android), then each train with its live state. `shortcut(f)` (Android):
 * a button that puts the favourite on the home screen, or null. `extra`:
 * more groups after the trains (the saved bus stops and routes). */
export function favouritesPanel(lang, list, { trainInfo, onTrain, onStation, onRemove, onMove, limit, middle = [], extra = [], shortcut = () => null }) {
  if (!list.length) return [...middle, ...(extra.length ? extra : [el("p", { class: "muted" }, t(lang, "favEmpty"))])];
  const item = (f, i) => {
    const remove = el("button", { class: "pill small", type: "button", "aria-label": t(lang, "favRemove"), onclick: () => onRemove(f) }, "✕");
    const label = f.type === "station" ? f.name : f.label;
    const handle = onMove ? dragHandle(t(lang, "favMove", { name: label }), i, (to) => onMove(f, to)) : null;
    if (f.type === "station") {
      return el("li", { class: "fav-row" }, handle, el("button", { class: "link", onclick: () => onStation(f) }, el("strong", {}, `■ ${f.name}`)), " ", shortcut(f), remove);
    }
    const info = trainInfo(f);
    const state = info
      ? el("span", { class: "board-delay" }, formatDelay(lang, info.delay))
      : el("span", { class: "muted" }, ` ${t(lang, "favNotRunning")}`);
    const name = el("strong", {}, info ? trainTitle(info) : f.label);
    return el(
      "li",
      { class: "fav-row" },
      handle,
      info ? el("button", { class: "link", onclick: () => onTrain(info) }, name) : name,
      info?.destination ? el("span", { class: "board-main muted" }, ` → ${info.destination}`) : null,
      " ",
      state,
      " ",
      shortcut(f),
      remove,
    );
  };
  const group = (type, title) => {
    const items = list.filter((f) => f.type === type);
    if (!items.length) return [];
    return [el("h3", { class: "group-h", id: `favs-${type}s-h` }, title), el("ul", { class: "board fav-list", id: `favs-${type}s` }, items.map(item))];
  };
  return [
    ...group("station", t(lang, "favStations")),
    ...middle,
    ...group("train", t(lang, "favTrains")),
    ...extra,
    el("p", { class: "small muted" }, Number.isFinite(limit) ? t(lang, "favNote", { n: limit }) : t(lang, "favNotePro")),
  ];
}

/**
 * A row's drag handle (⠿): drag it up or down its list, or press ↑ / ↓ on
 * it. `onMove(to)` gets the row's new position in its list.
 */
function dragHandle(label, index, onMove) {
  const h = el("button", { class: "fav-handle", type: "button", "aria-label": label, title: label }, "⠿");
  h.addEventListener("keydown", (e) => {
    if (e.key === "ArrowUp" || e.key === "ArrowDown") {
      e.preventDefault();
      onMove(index + (e.key === "ArrowUp" ? -1 : 1));
    }
  });
  h.addEventListener("pointerdown", (e) => {
    const row = h.closest("li");
    const ul = row?.parentElement;
    if (!ul) return;
    e.preventDefault();
    e.stopPropagation(); // not the sheet's drag
    // Listen on the document: moving the row in the list would drop a
    // pointer capture on the handle.
    const id = e.pointerId;
    row.classList.add("dragging");
    const move = (ev) => {
      if (ev.pointerId !== id) return;
      // Put the row before the first sibling whose middle is below the pointer.
      const others = [...ul.children].filter((x) => x !== row);
      const next = others.find((x) => {
        const r = x.getBoundingClientRect();
        return ev.clientY < r.top + r.height / 2;
      });
      if (next) ul.insertBefore(row, next);
      else ul.appendChild(row);
    };
    const up = (ev) => {
      if (ev.pointerId !== id) return;
      document.removeEventListener("pointermove", move);
      document.removeEventListener("pointerup", up);
      document.removeEventListener("pointercancel", up);
      row.classList.remove("dragging");
      const to = [...ul.children].indexOf(row);
      if (to !== index) onMove(to);
    };
    document.addEventListener("pointermove", move);
    document.addEventListener("pointerup", up);
    document.addEventListener("pointercancel", up);
  });
  return h;
}

/**
 * "Trayecto habitual" in Favoritos (Android): each saved commute opens its
 * next trains; with none, a button to add one; without Pro, the offer.
 */
export function favCommutes(lang, { list, active, pro, onOpen, onAdd, onPro, shortcut = () => null }) {
  const head = el("h3", { class: "group-h", id: "favs-commutes-h" }, t(lang, "commuteTitle"), pro ? null : el("span", { class: "pro-tag" }, "Pro"));
  if (!pro) return [head, el("button", { class: "link small", type: "button", id: "favs-commute-pro", onclick: onPro }, t(lang, "favCommutePro"))];
  if (!list.length) return [head, el("button", { class: "pill small", type: "button", id: "favs-commute-add", onclick: onAdd }, `+ ${t(lang, "commuteAddBtn")}`)];
  return [
    head,
    el(
      "ul",
      { class: "board", id: "favs-commutes" },
      list.map((c, i) =>
        el(
          "li",
          { class: "fav-row" },
          el("button", { class: "link", type: "button", onclick: () => onOpen(i), "aria-current": i === active ? "true" : null }, el("strong", {}, `${c.from.name} → ${c.to.name}`)),
          " ",
          shortcut(c, i),
        ),
      ),
    ),
  ];
}

/** The line's last 7 days (phase C2b), from the history API's summary. */
export function historyBox(lang, h, proUrl, onPro = null, onHistory = null) {
  const n = (x) => x.toLocaleString(locale(lang));
  const parts = [t(lang, "histLine", { p: h.onTimePct, l: h.late5Pct })];
  if (h.medianMin !== null && h.medianMin > 0) parts.push(t(lang, "histMedian", { m: h.medianMin }));
  const runs = [t(lang, "histRuns", { n: n(h.trips), d: h.days })];
  if (h.cancelled) runs.push(h.cancelled === 1 ? t(lang, "histCancelled1") : t(lang, "histCancelled", { n: n(h.cancelled) }));
  return el(
    "div",
    { class: "history-box", id: "history-box" },
    el("div", { class: "history-title" }, t(lang, "histTitle")),
    el("div", {}, parts.join(" · ")),
    el("div", { class: "small muted" }, runs.join(" · ")),
    el("div", { class: "small muted" }, t(lang, "histNote")),
    onHistory ? el("button", { class: "link small", type: "button", id: "history-open", onclick: onHistory }, t(lang, "histOpen")) : null,
    onPro
      ? el("button", { class: "link small", type: "button", onclick: onPro }, t(lang, "histPro"))
      : proUrl
        ? el("a", { class: "small", href: proUrl, target: "_blank", rel: "noopener" }, t(lang, "histPro"))
        : null,
  );
}

export function minutesUntil(lang, unix) {
  const m = Math.round((unix - Date.now() / 1000) / 60);
  return m <= 0 ? t(lang, "now") : t(lang, "inMin", { m });
}

/** "¿Voy en este tren?" status line, with a button to show the train. */
export function onboardBlock(lang, v, trainTitles, onShow) {
  let text;
  let show = null;
  const conf = (c) => t(lang, c === "high" ? "confHigh" : c === "medium" ? "confMedium" : "confLow");
  switch (v.status) {
    case "collecting":
      text = t(lang, "onboardCollecting", { n: v.samples, s: v.span_secs });
      break;
    case "stationary":
      text = t(lang, "onboardStationary");
      break;
    case "none":
      text = t(lang, "onboardNone");
      break;
    case "match": {
      const c = v.candidates[0];
      text = t(lang, "onboardMatch", { train: trainTitles(c), conf: conf(c.confidence) });
      if (c.index >= 0) show = c;
      break;
    }
    default:
      text = t(lang, "onboardAmbiguous", { trains: v.candidates.map(trainTitles).join(", ") });
  }
  return el(
    "div",
    { class: "onboard" },
    el("h3", {}, t(lang, "onboardTitle")),
    el("p", {}, text),
    show ? el("button", { class: "pill", onclick: () => onShow(show) }, t(lang, "showTrain")) : null,
  );
}

/** Nearest stations with a board for the closest and trains approaching it. */
export function nearPanel(lang, { stations, board, approaching, onStation, onTrain }) {
  const out = [];
  if (stations.length) {
    const s0 = stations[0];
    out.push(el("h3", {}, t(lang, "nextTrains", { station: s0.name })));
    out.push(boardList(lang, board));
    out.push(el("h3", {}, t(lang, "approaching", { station: s0.name })));
    out.push(
      approaching.length
        ? el(
            "ul",
            { class: "board" },
            approaching.map((a) =>
              el(
                "li",
                {},
                el("button", { class: "link", onclick: () => onTrain(a) }, el("strong", {}, trainTitle(a))),
                el("span", { class: "board-main muted" }, ` ${minutesUntil(lang, a.eta)} · ${formatDistance(lang, a.distance_m)}`),
                el("span", { class: "board-delay" }, formatDelay(lang, a.delay)),
              ),
            ),
          )
        : el("p", { class: "muted" }, t(lang, "noneApproaching")),
    );
    out.push(el("h3", {}, t(lang, "nearestStations")));
    out.push(
      el(
        "ul",
        { class: "board" },
        stations.map((s) =>
          el(
            "li",
            {},
            el("button", { class: "link", onclick: () => onStation(s) }, s.name),
            el("span", { class: "board-delay muted" }, formatDistance(lang, s.distance_m)),
          ),
        ),
      ),
    );
  }
  return out;
}

/** Departures board rows (engine.stationBoardJson). */
export function boardList(lang, board) {
  return board.length
    ? el(
        "ul",
        { class: "board" },
        board.map((r) =>
          el(
            "li",
            { class: r.canceled ? "canceled" : "" },
            el("span", { class: "board-time" }, formatClock(r.sched)),
            el(
              "span",
              { class: "board-main" },
              el("strong", {}, `${r.route} ${r.number}`.trim()),
              " ",
              r.terminates ? t(lang, "fromOrigin", { origin: r.other_end }) : t(lang, "toDest", { dest: r.other_end }),
            ),
            el(
              "span",
              { class: "board-delay", style: `color:${COLORS[r.delay === null ? 3 : r.delay < 300 ? 0 : r.delay < 900 ? 1 : 2]}` },
              r.canceled ? t(lang, "canceled") : formatDelay(lang, r.delay),
            ),
          ),
        ),
      )
    : el("p", { class: "muted" }, t(lang, "noTrainsSoon"));
}

/** Popup for a station: next trains, and trains on their way. */
export function stationPopup(lang, station, board, approaching, onTrain, { fav = null, onShare = null, onHistory = null, commute = null, onOtherDay = null } = {}) {
  return el(
    "div",
    { class: "popup" },
    el("div", { class: "popup-title" }, station.name),
    popupActions(lang, fav, onShare),
    onHistory || commute || onOtherDay
      ? el(
          "div",
          { class: "popup-actions" },
          onHistory ? el("button", { class: "pill small", type: "button", id: "station-history", onclick: onHistory }, `📊 ${t(lang, "histStation")}`) : null,
          onOtherDay ? el("button", { class: "pill small", type: "button", id: "station-other-day", onclick: onOtherDay }, t(lang, "otherDay")) : null,
          commute ? el("button", { class: "pill small", type: "button", id: "commute-from", onclick: commute.setFrom }, t(lang, commute.isFrom ? "commuteIsFrom" : "commuteFrom")) : null,
          commute ? el("button", { class: "pill small", type: "button", id: "commute-to", onclick: commute.setTo }, t(lang, commute.isTo ? "commuteIsTo" : "commuteTo")) : null,
        )
      : null,
    el("h3", {}, t(lang, "departuresNext")),
    boardList(lang, board),
    el("h3", {}, t(lang, "approachingShort")),
    approaching.length
      ? el(
          "ul",
          { class: "board" },
          approaching.map((a) =>
            el(
              "li",
              {},
              el("button", { class: "link", onclick: () => onTrain(a) }, el("strong", {}, trainTitle(a))),
              el("span", { class: "board-main muted" }, ` ${minutesUntil(lang, a.eta)} · ${formatDistance(lang, a.distance_m)}`),
              el("span", { class: "board-delay" }, formatDelay(lang, a.delay)),
            ),
          ),
        )
      : el("p", { class: "muted" }, t(lang, "noneApproaching")),
  );
}

/** One row of the delayed-arrivals list. */
export function delayedItem(lang, info, onSelect, color = null) {
  // How late (a pill in the delay's tone), the line (a badge in the line's
  // colour, as on the map), the train and where it goes; below, its next
  // stop and when. What the feed doesn't give is left out.
  const route = info.route || info.line || "";
  const tone = info.delay < 900 ? "minor" : "major";
  const badge = route ? el("span", { class: "line-badge", style: /^#[0-9a-f]{6}$/i.test(color || "") ? `background:${color};color:${badgeText(color)}` : null }, route) : null;
  return el(
    "li",
    {},
    el(
      "button",
      { class: "delayed-item", onclick: () => onSelect(info) },
      el("span", { class: `delay-pill delayed-delay tone-${tone}` }, formatDelay(lang, info.delay)),
      el(
        "span",
        { class: "delayed-main" },
        el("span", { class: "delayed-top" }, badge, el("strong", {}, info.number || (route ? "" : info.trip_id) || ""), info.destination ? el("span", { class: "delayed-dest" }, `→ ${info.destination}`) : null),
        info.next_stop ? el("span", { class: "delayed-sub muted" }, `${info.next_stop}${info.next_arrival ? ` · ${formatClock(info.next_arrival)}` : ""}`) : null,
      ),
    ),
  );
}
/** Black or white, whichever reads on a badge of this colour. */
function badgeText(hex) {
  const n = Number.parseInt(hex.slice(1), 16);
  const lum = (0.299 * ((n >> 16) & 255) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255;
  return lum > 0.6 ? "#111827" : "#ffffff";
}

/** The notices panel body: feed age, optional filter, list, Adif link. */
export function incidentsPanel(lang, { list, modifiedMs, filter, regionName, onShowAll, onStop, stopped, onTrain, operator = "Renfe", isNew = null }) {
  const out = stopped ? stoppedPanel(lang, stopped, onTrain) : [];
  // Spain's are Renfe's; other countries' name their operator (SNCF, Irish Rail).
  const renfe = operator === "Renfe";
  out.push(el("h3", {}, renfe ? t(lang, "incidentsTitle") : t(lang, "incidentsTitleOp", { op: operator })));
  if (modifiedMs) {
    const ageSecs = (Date.now() - modifiedMs) / 1000;
    const vars = { date: formatDay(lang, modifiedMs / 1000), ago: formatAgo(lang, ageSecs) };
    const stale = ageSecs > 2 * 86_400;
    const key = stale ? "incidentsStale" : "incidentsAge";
    out.push(el("p", { class: stale ? "small warn" : "small muted" }, renfe ? t(lang, key, vars) : t(lang, `${key}Op`, { ...vars, op: operator })));
  }
  if (filter && !filter.commute) {
    out.push(
      el(
        "p",
        { class: "small" },
        t(lang, "filteredBy", { what: filter.label }),
        " · ",
        el("button", { class: "link", onclick: onShowAll }, t(lang, "showAll")),
      ),
    );
  }
  const shown = filter ? list.filter(filter.test) : list;
  if (!shown.length) out.push(el("p", { class: "muted" }, filter?.none || (filter?.commute ? t(lang, "noIncidentsCommute", { what: filter.label }) : t(lang, "noIncidents"))));
  out.push(incidentList(lang, shown, regionName, onStop, isNew));
  if (renfe) out.push(...officialLinks(lang));
  return out;
}

/** Renfe notices as a list (feed text shown as text only). `seen`: the
 * notices history's [first, last] unix seconds, shown when present. */
export function incidentList(lang, shown, regionName, onStop, isNew = null) {
  const { items, sep } = readOrder(shown, isNew);
  return el(
    "ul",
    { class: "incidents" },
    items.map((i, k) => [
      k === sep ? readSeparator(lang, items.length - sep) : null,
      el(
        "li",
        { class: noticeClass(i, isNew) },
        el(
          "div",
          { class: "incident-meta" },
          isNew?.(i.id) ? el("span", { class: "chip chip-new" }, t(lang, "noticeNew")) : null,
          i.kind ? el("span", { class: `chip chip-kind kind-${i.kind}` }, t(lang, `kind_${i.kind}`)) : null,
          (i.nucleos || []).map((n) => el("span", { class: "chip chip-region" }, regionName(n) || n)),
          (i.lines || []).map((l) => el("span", { class: "chip" }, l)),
          el(
            "span",
            { class: "muted" },
            i.from ? t(lang, "published", { date: formatDay(lang, i.from) }) : "",
            i.until ? ` ${t(lang, "untilDate", { date: formatDay(lang, i.until) })}` : "",
          ),
        ),
        el("p", { class: "incident-text" }, i.text),
        i.seen ? el("p", { class: "small muted" }, t(lang, "noticesSeen", { from: clock(i.seen[0]), to: clock(i.seen[1]) })) : null,
        i.stops?.length
          ? el(
              "p",
              { class: "small" },
              i.stops.map((s, k) => [k ? ", " : "", s.lat !== null && s.lat !== undefined ? el("button", { class: "link", onclick: () => onStop(s) }, s.name) : s.name]),
            )
          : null,
      ),
    ]),
  );
}

/** Once some notices are marked as read (`isNew` given): the new ones first,
 * then the read ones after a heading; `sep` is where the read ones start
 * (-1 when there's no heading to show). Without `isNew`, as they came. */
export function readOrder(list, isNew) {
  if (!isNew) return { items: list, sep: -1 };
  const fresh = list.filter((i) => isNew(i.id));
  const read = list.filter((i) => !isNew(i.id));
  return { items: [...fresh, ...read], sep: read.length ? fresh.length : -1 };
}
const noticeClass = (i, isNew) => (!isNew ? null : isNew(i.id) ? "notice-new" : "notice-read");
const readSeparator = (lang, n) => el("li", { class: "notice-sep", "aria-hidden": "false" }, t(lang, "noticesAlreadyRead", { n }));

/** Madrid clock time ("14:05") of unix seconds. */
function clock(unix) {
  return new Date(unix * 1000).toLocaleTimeString("es-ES", { timeZone: "Europe/Madrid", hour: "2-digit", minute: "2-digit" });
}

/**
 * Notices history (TrainRadar Pro): the Renfe notices seen on a past day.
 * `state`: "loading" | "ok" | "none" | "error"; `doc`: the day file.
 */
export function noticesHistoryPanel(lang, { day, min, max, state, doc, regionName, onDay, onLive, onStop }) {
  const list = doc?.notices || [];
  return [
    el(
      "div",
      { class: "notices-history-bar" },
      el("button", { class: "pill small", type: "button", id: "notices-live", onclick: onLive }, `← ${t(lang, "noticesLive")}`),
      el("input", { type: "date", id: "notices-day", value: day, min, max, "aria-label": t(lang, "noticesDay"), onchange: (e) => e.target.value && onDay(e.target.value) }),
    ),
    el("h3", {}, t(lang, "noticesHistoryTitle")),
    state === "loading"
      ? el("p", { class: "muted" }, t(lang, "replayLoading"))
      : state === "error"
        ? el("p", { class: "warn" }, t(lang, "noticesError"))
        : !list.length
          ? el("p", { class: "muted" }, t(lang, "noticesNone", { since: min.split("-").reverse().join("/") }))
          : [el("p", { class: "small muted" }, t(lang, "noticesCountDay", { n: list.length })), incidentList(lang, list, regionName, onStop)],
  ].flat();
}

/**
 * The UK's notices (plan 3): National Rail's Knowledgebase incidents from
 * uk/rt/incidents.json (backend-uk/src/kb.js). Text only. `doc` null =
 * loading. The credit to National Rail and the accuracy notice
 * come with the data, as its licence asks.
 */
export function ukIncidentsPanel(lang, doc, up = {}) {
  const out = [];
  if (!doc) return [el("p", { class: "muted" }, t(lang, "ukIncidentsLoading"))];
  const list = doc.incidents || [];
  if (!list.length) out.push(el("p", { class: "muted" }, t(lang, "ukIncidentsNone")));
  out.push(
    el(
      "ul",
      { class: "incidents", id: "uk-incidents" },
      ((o) => o.items.map((i, k) => [k === o.sep ? readSeparator(lang, o.items.length - o.sep) : null, ukNotice(i)]))(readOrder(list, up.isNew)),
    ),
  );
  function ukNotice(i) {
    return el(
          "li",
          { class: noticeClass(i, up.isNew) },
          el(
            "div",
            { class: "incident-meta" },
            up.isNew?.(i.id) ? el("span", { class: "chip chip-new" }, t(lang, "noticeNew")) : null,
            el("span", { class: `chip chip-kind ${i.planned ? "kind-works" : "kind-disruption"}` }, t(lang, i.planned ? "ukPlanned" : "ukDisruption")),
            (i.operators || []).map((o) => el("span", { class: "chip" }, o.name || o.code)),
            el(
              "span",
              { class: "muted" },
              i.from ? t(lang, "published", { date: formatDay(lang, i.from) }) : "",
              i.until ? ` ${t(lang, "untilDate", { date: formatDay(lang, i.until) })}` : "",
            ),
          ),
          el("p", { class: "incident-text" }, el("strong", {}, i.summary || "")),
          i.routes ? el("p", { class: "small" }, i.routes) : null,
          i.text ? el("details", { class: "small" }, el("summary", {}, t(lang, "moreInfo")), el("p", { class: "incident-text uk-text" }, i.text)) : null,
          // Only National Rail's own pages (the server keeps no other links).
          /^https:\/\/www\.nationalrail\.co\.uk\//.test(i.url || "")
            ? el("a", { class: "small", href: i.url, target: "_blank", rel: "noopener" }, t(lang, "ukMore"))
            : null,
    );
  }
  out.push(...ukUpcoming(lang, doc.upcoming || [], up));
  out.push(el("p", { class: "small muted", id: "uk-incidents-source" }, `${doc.notice || ""} ${t(lang, "ukSource", { source: doc.source || "" })}`));
  return out;
}

/** How many upcoming works show before "Ver todas". */
export const UPCOMING_SHOWN = 20;

/**
 * "Próximas obras" (UK, free): National Rail's planned works starting after
 * the next three days, soonest first; filter by operator. `up`: { operator,
 * onOperator(code), all, onAll }.
 */
function ukUpcoming(lang, list, up) {
  if (!list.length) return [];
  const ops = new Map();
  for (const i of list) for (const o of i.operators || []) if (o.code) ops.set(o.code, o.name || o.code);
  const shown = up.operator ? list.filter((i) => (i.operators || []).some((o) => o.code === up.operator)) : list;
  const visible = up.all ? shown : shown.slice(0, UPCOMING_SHOWN);
  const pick = el(
    "select",
    { id: "upcoming-operator", class: "upcoming-filter", "aria-label": t(lang, "upcomingOperator"), onchange: (e) => up.onOperator?.(e.target.value) },
    el("option", { value: "" }, t(lang, "upcomingAllOperators")),
    [...ops].sort((a, b) => a[1].localeCompare(b[1])).map(([code, name]) => el("option", { value: code, selected: code === up.operator }, name)),
  );
  return [
    el("h3", { id: "upcoming-h" }, t(lang, "upcomingTitle"), " ", el("span", { class: "muted small" }, `(${shown.length})`)),
    el("p", { class: "small muted" }, t(lang, "upcomingNoteUk")),
    pick,
    el(
      "ul",
      { class: "incidents upcoming", id: "uk-upcoming" },
      visible.map((i) =>
        el(
          "li",
          {},
          el(
            "div",
            { class: "incident-meta" },
            el("span", { class: "chip chip-kind kind-works" }, i.from ? formatDay(lang, i.from) : ""),
            (i.operators || []).map((o) => el("span", { class: "chip" }, o.name || o.code)),
            i.until ? el("span", { class: "muted" }, t(lang, "untilDate", { date: formatDay(lang, i.until) })) : null,
          ),
          el("p", { class: "incident-text" }, i.summary || ""),
          i.routes ? el("p", { class: "small muted" }, i.routes) : null,
          /^https:\/\/www\.nationalrail\.co\.uk\//.test(i.url || "")
            ? el("a", { class: "small", href: i.url, target: "_blank", rel: "noopener" }, t(lang, "ukMore"))
            : null,
        ),
      ),
    ),
    shown.length > visible.length
      ? el("button", { class: "pill small", type: "button", id: "upcoming-all", onclick: up.onAll }, t(lang, "upcomingAll", { n: shown.length }))
      : null,
  ];
}

/** "Próximas obras" (Spain, free): Renfe's notices that haven't started yet. */
export function upcomingSection(lang, list, regionName, onStop) {
  if (!list.length) return [];
  return [
    el("h3", { id: "upcoming-h" }, t(lang, "upcomingTitle"), " ", el("span", { class: "muted small" }, `(${list.length})`)),
    el("p", { class: "small muted" }, t(lang, "upcomingNoteEs")),
    incidentList(lang, list, regionName, onStop),
  ];
}

/** Trains stopped between stations, grouped by section to flag likely problems. */
export function stoppedPanel(lang, list, onSelect) {
  const out = [el("h3", {}, t(lang, "stoppedTitle"))];
  if (!list.length) {
    out.push(el("p", { class: "muted small" }, t(lang, "stoppedNone")));
    return out;
  }
  const bySection = new Map();
  for (const i of list) {
    const k = `${i.stopped.after}|${i.stopped.before}`;
    bySection.set(k, [...(bySection.get(k) || []), i]);
  }
  for (const [k, group] of bySection) {
    if (group.length >= 2) {
      const [a, b] = k.split("|");
      out.push(el("p", { class: "small warn" }, t(lang, "stoppedCluster", { n: group.length, a, b })));
    }
  }
  out.push(
    el(
      "ul",
      { class: "board" },
      list.map((i) =>
        el(
          "li",
          {},
          el("button", { class: "link", onclick: () => onSelect(i) }, el("strong", {}, trainTitle(i))),
          el(
            "span",
            { class: "board-main muted" },
            ` ${i.stopped.after} – ${i.stopped.before} · ${formatDuration(lang, Date.now() / 1000 - i.stopped.since)}${i.stopped.confirmed ? "" : " (?)"}`,
          ),
          el("span", { class: "board-delay" }, formatDelay(lang, i.delay)),
        ),
      ),
    ),
  );
  return out;
}
