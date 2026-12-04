// "Delays now" follows the map: the trains inside the view, not the whole
// country's. Pure helpers (bounds as [west, south, east, north]).

/** Whether a point is inside the bounds (a view across the antimeridian has west > east). */
export function inBounds(lon, lat, [w, s, e, n]) {
  if (lat < s || lat > n) return false;
  return w <= e ? lon >= w && lon <= e : lon >= w || lon <= e;
}

/**
 * Trains in view by delay class, from the engine's positions (6 numbers per
 * train: lon, lat, class 0–2 or 3 unknown, bearing, fix age, flags):
 * { c: [on time, minor, major, unknown], live, scheduled } (`scheduled`:
 * placed by the timetable only, flag 4, not counted in `c`).
 */
export function countInView(pos, bounds, scheduledFlag = 4) {
  const c = [0, 0, 0, 0];
  let live = 0;
  let scheduled = 0;
  for (let i = 0; i + 5 < pos.length; i += 6) {
    if (bounds && !inBounds(pos[i], pos[i + 1], bounds)) continue;
    if (pos[i + 5] & scheduledFlag) scheduled += 1;
    else {
      c[pos[i + 2]] += 1;
      live += 1;
    }
  }
  return { c, live, scheduled };
}

/** The delayed list's trains inside the view, at most `max` (they come worst first). */
export function delayedInView(list, bounds, max = 50) {
  return (bounds ? list.filter((t) => inBounds(t.lon, t.lat, bounds)) : list).slice(0, max);
}
