// Belgium: SNCB/NMBS's GTFS-Realtime (trip updates and service alerts)
// through the Belgian Mobility Company's API gateway (Azure API Management),
// with the subscription key BE_SNCB_KEY (AGENTS.md) only in the
// Ocp-Apim-Subscription-Key header. Its trip ids are the static GTFS's
// (the same gateway's /nmbssncb/static, the deploy's timetable).
//
// Terms: the national access point marks SNCB's feeds non-commercial; the
// maintainer has SNCB's written permission (confirmed 12 December 2026,
// docs/europe/west-central.md).

const CLIENT = "Metranos-TrainRadar";

export const BE = {
  code: "be",
  prefix: "be/rt/",
  base: "https://api-management-opendata-production.azure-api.net/api/gtfs/feed/nmbssncb/rt/",
  // The gateway allows 100 live calls a day (refused from the 101st, until
  // midnight UTC): one every 15 minutes is 96, so delays last all day. (Every
  // 30 s until Dec 2026: the day's calls were spent by 00:50 UTC.) Alerts
  // take one turn in 12, every 3 hours; delays then wait 30 minutes.
  cycleMs: 15 * 60_000,
  feeds: [
    { name: "trip_updates.pb", path: "trip-update?format=protobuf", every: 1 },
    { name: "alerts.pb", path: "alert?format=protobuf", every: 12 },
  ],
  source: "SNCB/NMBS, GTFS-Realtime via the Belgian Mobility Company's open data gateway",
  // The Worker's BE_ENABLED is set from the GitHub variable BE_LIVE_ENABLED.
  enabled: (env) => env.BE_ENABLED === "true" && !!env.BE_SNCB_KEY,
  missing: (env) => (env.BE_SNCB_KEY ? null : "no subscription key (BE_SNCB_KEY)"),
  headers: (env) => ({
    "Ocp-Apim-Subscription-Key": env.BE_SNCB_KEY,
    "user-agent": CLIENT,
    accept: "application/x-protobuf, application/octet-stream",
  }),
  keep: () => null,
};
