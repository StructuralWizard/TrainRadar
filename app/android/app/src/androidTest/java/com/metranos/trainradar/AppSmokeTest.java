package com.metranos.trainradar;

import static androidx.test.espresso.web.sugar.Web.onWebView;
import static androidx.test.espresso.web.webdriver.DriverAtoms.findElement;
import static androidx.test.espresso.web.webdriver.DriverAtoms.webClick;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.accessibilityservice.AccessibilityService;
import android.app.Activity;
import android.util.Log;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import androidx.test.espresso.web.model.Atoms;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.TimeUnit;
import androidx.test.espresso.web.webdriver.Locator;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * The app's test build (demo data and fixture feeds bundled, see
 * .github/workflows/android.yml): the map renders with trains, and a train
 * popup opens through the app's own search, without the free edition's
 * hidden details.
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class AppSmokeTest {
    private static final String TAG = "AppSmokeTest";
    /** JS: how the current page was loaded, for a reload's failure message. */
    private static final String RELOAD_INFO =
            "JSON.stringify({ navigation: (performance.getEntriesByType('navigation')[0] || {}).type, sinceLoadMs: Math.round(performance.now()) })";

    @Rule
    public ActivityScenarioRule<ClassicActivity> rule = new ActivityScenarioRule<>(
            // The WebView page itself: the app would open on the native map first.
            new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .setClass(androidx.test.core.app.ApplicationProvider.getApplicationContext(), ClassicActivity.class)
                    .putExtra(MainActivity.EXTRA_CLASSIC, true));

    /** Whether this test marked its page (markPage), so a reload can be told. */
    private static boolean marked;

    @Before
    public void unmarked() {
        marked = false;
    }

    /** Run a script in the page. A CI emulator can keep the page busy for
     * longer than Espresso-web's 10 s default (loading data), so allow 60 s
     * and retry twice before failing. */
    private static Object eval(String script) {
        RuntimeException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return onWebView().withTimeout(60, TimeUnit.SECONDS).forceJavascriptEnabled()
                        .perform(Atoms.script(script)).get().getValue();
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw last;
    }

    private static void waitFor(String condition, long timeoutMs) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            try {
                if (Boolean.TRUE.equals(eval("return !!(" + condition + ");"))) return;
            } catch (RuntimeException e) {
                // WebView not ready yet
            }
            Thread.sleep(500);
        }
        String state;
        try {
            state = String.valueOf(eval("return JSON.stringify({ href: location.href, status: (document.getElementById('status') || {}).textContent,"
                    + " stats: (document.getElementById('stats') || {}).textContent, engine: !!(window.__trainradar && window.__trainradar.engine),"
                    + " wasm: typeof WebAssembly, ua: navigator.userAgent });"));
        } catch (RuntimeException e) {
            state = "page not reachable: " + e;
        }
        String reload = "";
        try {
            if (marked && reloaded()) reload = "\nthe page reloaded meanwhile: " + whyReloaded();
        } catch (RuntimeException e) {
            // page not reachable: said above
        }
        throw new AssertionError("timed out waiting for: " + condition + "\npage: " + state + reload);
    }

    @Test
    public void mapRendersAndATrainPopupOpens() throws Exception {
        String[] got = openATrainPopup();
        if (got == null) {
            // The page was loaded again under the test (seen on CI, about one
            // run in six). The app's own reloads say why (main.js leaving());
            // one of those is a bug and fails here. Otherwise it came from
            // outside the page (the activity rebuilt, the WebView): log what
            // the activity saw, and try once more on the new page.
            String info = whyReloaded();
            assertTrue(info, eval("return sessionStorage.getItem('leaving');") == null);
            Log.w(TAG, "the page was loaded again mid-test, trying once more: " + info);
            got = openATrainPopup();
            assertTrue("the page was loaded again twice: " + (marked ? whyReloaded() : "activity: " + ClassicActivity.events()), got != null);
        }
        String number = got[0];
        String popup = got[1];
        assertTrue(popup, popup.contains(number.replaceFirst("^0+", "")));
        // The train details ("Más datos": origin, track…) are free, as on the web. The
        // trains ahead and behind are cards only when there is one.
        // The app opens in the phone's language: English on CI's emulator.
        assertTrue("free edition shows the train details: " + popup,
                popup.contains("Más datos") || popup.contains("More details"));
        String fav = (String) eval("var p = document.querySelector('.popup');"
                + "return !p ? (window.__smokeMark ? 'NO POPUP: same page, sheet closed' : 'RELOADED')"
                + " : p.querySelector('.fav-btn') ? 'ok' : 'popup without it: ' + p.className;");
        // A reload after the popup opened: not retried (it would hide how
        // often this happens), but explained like the one above.
        if ("RELOADED".equals(fav)) fav = "NO POPUP: the page reloaded after it opened; " + whyReloaded();
        assertTrue("favourite button: " + fav, "ok".equals(fav));
    }

    /** True when the page under test is a new one (its mark is gone). */
    private static boolean reloaded() {
        return !Boolean.TRUE.equals(eval("return !!window.__smokeMark;"));
    }

    /**
     * Mark this page load: a new page has no mark. The tab's sessionStorage
     * survives a reload and keeps why the app left (main.js leaving()) and
     * when the old page went (pagehide).
     */
    private static void markPage() {
        eval("window.__smokeMark = performance.timeOrigin; sessionStorage.removeItem('leaving');"
                + " sessionStorage.removeItem('smokePagehide');"
                + " addEventListener('pagehide', function () { sessionStorage.setItem('smokePagehide', String(Math.round(performance.now()))); });"
                + " return true;");
        marked = true;
    }

    /**
     * Why the marked page was loaded again, for any failure it causes: the
     * app's own reason (main.js leaving(): one of those is a bug), or "from
     * outside the page"; when the old page went, how the new one loaded, and
     * what the activity saw (ClassicActivity.events(): rebuilt, a page load, a
     * renderer crash). Never throws.
     */
    private static String whyReloaded() {
        String page;
        try {
            Object leaving = eval("return sessionStorage.getItem('leaving');");
            page = (leaving != null ? "the app itself loaded a new page (" + leaving + ")" : "loaded from outside the page")
                    + "; pagehide at " + eval("return sessionStorage.getItem('smokePagehide');") + " ms"
                    + ", now " + eval("return " + RELOAD_INFO + ";");
        } catch (RuntimeException e) {
            page = "page not reachable: " + e;
        }
        return page + "; activity: " + ClassicActivity.events();
    }

    /**
     * A matched train, found through the app's search, with its popup open:
     * {number, the popup's text}, or null if the page was loaded again
     * meanwhile (the caller says why).
     */
    private static String[] openATrainPopup() throws InterruptedException {
        waitFor("window.__trainradar && window.__trainradar.engine && window.__trainradar.engine.positions(Date.now()).length > 0", 90_000);
        waitFor("document.querySelector('.maplibregl-canvas')", 10_000);
        markPage();

        String number = (String) eval(
                "if (!window.__trainradar) return 'RELOADED';"
                        + "var e = window.__trainradar.engine, n = e.positions(Date.now()).length / 6;"
                        + "for (var i = 0; i < n; i++) { var t = JSON.parse(e.trainJson(i, Date.now()));"
                        + "  if (t.origin && !t.timetable_only && t.next_stop && t.next_stop !== t.destination) return t.number; }"
                        + "return null;");
        if ("RELOADED".equals(number) || reloaded()) return null;
        assertTrue("a matched train", number != null);
        eval("var q = document.getElementById('search-q'); q.value = '" + number + "';"
                + "q.dispatchEvent(new Event('input', { bubbles: true })); return true;");
        waitFor("document.querySelector('#search-results li button')", 10_000);
        onWebView().withTimeout(60, TimeUnit.SECONDS)
                .withElement(findElement(Locator.CSS_SELECTOR, "#search-results li button")).perform(webClick());
        // The map flies to the train first: slow on the emulator (one run
        // took over 10 s), so give it time.
        try {
            waitFor("document.querySelector('.popup .popup-title')", 30_000);
        } catch (AssertionError e) {
            if (reloaded()) return null;
            throw e;
        }
        String popup = (String) eval("var p = document.querySelector('.popup'); return p ? p.textContent : null;");
        if (popup == null && reloaded()) return null;
        assertTrue("NO POPUP: same page, sheet closed", popup != null);
        return new String[] {number, popup};
    }

    /**
     * The UK (plan 3) through the network chip's picker: the page reloads
     * with Great Britain's data and Network Rail's feed (fixtures), and
     * Northern Ireland's trains by timetable. Spain is chosen again at the
     * end, so the other tests start where they expect.
     */
    @Test
    public void theUkLoadsFromThePicker() throws Exception {
        waitFor("window.__trainradar && window.__trainradar.engine && window.__trainradar.engine.positions(Date.now()).length > 0", 90_000);
        try {
            eval("document.getElementById('net-chip').click(); return true;");
            waitFor("document.querySelector('#networks:not([hidden]) #net-country option[value=\"uk\"]')", 10_000);
            eval("window.__beforeUk = true; var s = document.getElementById('net-country'); s.value = 'uk';"
                    + " s.dispatchEvent(new Event('change')); return true;");
            // A new page: the mark is gone once the UK has loaded.
            waitFor("!window.__beforeUk && window.__trainradar && window.__trainradar.engine && window.__trainradar.engine.positions(Date.now()).length > 0", 90_000);
            // The timetable places trains first; Network Rail's delays follow.
            waitFor("(function () { var e = window.__trainradar.engine, n = e.positions(Date.now()).length / 6;"
                    + " for (var i = 0; i < n; i++) if (JSON.parse(e.trainJson(i, Date.now())).delay != null) return true; return false; })()", 30_000);
            String trains = (String) eval("var e = window.__trainradar.engine, n = e.positions(Date.now()).length / 6, gb = 0, gbLive = 0, ni = 0;"
                    + "for (var i = 0; i < n; i++) { var t = JSON.parse(e.trainJson(i, Date.now()));"
                    + "  if (t.operator === 'NI Railways') { if (t.timetable_only) ni++; } else { gb++; if (t.delay != null) gbLive++; } }"
                    + "return gb + ' GB (' + gbLive + ' with a delay), ' + ni + ' NI; chip ' + document.getElementById('net-chip').textContent.trim()"
                    + " + '; saved ' + localStorage.getItem('country');");
            assertTrue("UK trains: " + trains, trains.matches("[1-9]\\d* GB \\([1-9]\\d* with a delay\\), [1-9]\\d* NI; chip UK; saved uk"));
        } finally {
            try {
                // Both places the app keeps the country (the native map's picker reads Preferences).
                eval("localStorage.setItem('country', 'es'); window.Capacitor.Plugins.Preferences.set({ key: 'country', value: 'es' }); return true;");
            } catch (RuntimeException e) {
                // the next test starts from the saved view anyway
            }
        }
    }

    /**
     * Cab-ride videos (docs/plan-cab-rides.md; the test build has the demo's
     * cabrides.json): a station found through the search lists them, each a
     * YouTube link at the station's moment, and tapping one leaves the app
     * for YouTube or the browser.
     */
    @Test
    public void cabRideVideosOpenOutsideTheApp() throws Exception {
        waitFor("window.__trainradar && window.__trainradar.engine && window.__trainradar.engine.positions(Date.now()).length > 0", 90_000);
        markPage();
        eval("var q = document.getElementById('search-q'); q.value = 'Barcelona-Sants';"
                + "q.dispatchEvent(new Event('input', { bubbles: true })); return true;");
        waitFor("Array.prototype.some.call(document.querySelectorAll('#search-results li button'), function (b) { return /Barcelona-Sants/.test(b.textContent); })", 10_000);
        eval("var b = Array.prototype.find.call(document.querySelectorAll('#search-results li button'), function (b) { return /Barcelona-Sants/.test(b.textContent); });"
                + " b.click(); return true;");
        // The videos' file loads the first time a station opens.
        waitFor("document.querySelector('#cab-list .cab-row')", 30_000);
        String links = (String) eval("return Array.prototype.map.call(document.querySelectorAll('#cab-list .cab-row'), function (a) { return a.href; }).join(' ');");
        assertTrue("YouTube links at a moment: " + links, links.matches("(https://www\\.youtube\\.com/watch\\?v=[\\w-]{11}&t=\\d+s ?)+"));

        // Tap the first: Android hands it to YouTube or the browser. The
        // station's sheet is drawn again when its area's timetable, the
        // videos' file or new live data arrive, and that replaces the list:
        // a row found just before is then gone ("Element is no longer
        // attached to the DOM") and nothing was tapped. Find the new row and
        // tap that one; any other error fails as before.
        RuntimeException gone = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                eval("document.querySelector('#cab-list .cab-row').scrollIntoView(); return true;");
                onWebView().withTimeout(60, TimeUnit.SECONDS)
                        .withElement(findElement(Locator.CSS_SELECTOR, "#cab-list .cab-row")).perform(webClick());
                gone = null;
                break;
            } catch (RuntimeException e) {
                if (!String.valueOf(e.getMessage()).contains("no longer attached to the DOM")) throw e;
                gone = e;
                Log.w(TAG, "the videos' list was drawn again before the tap (attempt " + (attempt + 1) + "): finding the row again");
            }
        }
        if (gone != null) throw gone;
        long until = System.currentTimeMillis() + 20_000;
        while (appInFront() && System.currentTimeMillis() < until) Thread.sleep(500);
        assertFalse("tapping a video left the app for YouTube or the browser", appInFront());
        // Back to the app (as after the share sheet).
        long end = System.currentTimeMillis() + 30_000;
        while (!appInFront() && System.currentTimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            long settle = System.currentTimeMillis() + 6_000;
            while (!appInFront() && System.currentTimeMillis() < settle) Thread.sleep(250);
        }
        // Coming back from another app can reload the page: not a failure
        // here, but logged with why, to tell it from the other reloads.
        try {
            if (appInFront() && reloaded()) Log.w(TAG, "the page reloaded while YouTube was in front: " + whyReloaded());
        } catch (RuntimeException e) {
            // the page isn't reachable yet: nothing to tell
        }
    }

    /**
     * My trips' exports go through Filesystem and Share: a CSV and a trip's
     * image card must reach Android's share sheet (the call stays pending
     * while the sheet is open) and not fail.
     */
    @Test
    public void exportsReachTheShareSheet() throws Exception {
        waitFor("window.__trainradar && window.__trainradar.exportFile", 90_000);
        markPage();
        share("window.__trainradar.exportFile('trainradar-test.csv', 'fecha;tren\\n2026-11-08;MD 1\\n', 'text/csv')");
        share("window.__trainradar.tripCard('es', { id: 'x', day: '2026-11-08', trainNo: '13911', label: 'MD 13911',"
                + " origin: 'Málaga', destination: 'Sevilla', schedArr: 1762600000, stops: [], arrDelayMin: 7, lastDelayMin: 7,"
                + " maxDelayMin: 9, estimated: false, endedAt: 1 })"
                + ".then(function (b) { if (!b) throw new Error('no image'); return window.__trainradar.exportBlob('trainradar-test.png', b); })");
    }

    private static void share(String promise) throws InterruptedException {
        eval("window.__shared = 'pending'; " + promise
                + ".then(function () { window.__shared = 'done'; }, function (e) { window.__shared = 'error: ' + (e && e.message || e); });"
                + " return true;");
        // Drawing an image can take several seconds on a CI emulator: wait
        // up to 30 s for the share sheet, failing early if the call fails.
        long until = System.currentTimeMillis() + 30_000;
        while (appInFront()) {
            String state;
            try {
                state = String.valueOf(eval("return window.__shared;"));
            } catch (RuntimeException e) {
                // The sheet opened between the check and the script, so
                // the app has no resumed screen: that's the pass we wait for.
                if (!appInFront()) break;
                throw e;
            }
            if (state.startsWith("error") || System.currentTimeMillis() > until) {
                throw new AssertionError("the share sheet didn't open; export: " + state
                        + (reloaded() ? "; the page reloaded: " + whyReloaded() : ""));
            }
            Thread.sleep(1_000);
        }
        // The sheet is open, which is what this checks. Close it (Back; the
        // sheet can ignore a press while it animates, so retry), then make
        // sure the call didn't fail for another reason.
        // After each press, wait up to 6 s for the app to come back before
        // pressing again: a press that lands once the app is back would
        // close the app itself.
        long end = System.currentTimeMillis() + 30_000;
        while (!appInFront() && System.currentTimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            long settle = System.currentTimeMillis() + 6_000;
            while (!appInFront() && System.currentTimeMillis() < settle) Thread.sleep(250);
        }
        if (!appInFront()) return; // still showing the sheet: the export reached it
        String after = String.valueOf(eval("return window.__shared;"));
        // A reload behind the sheet isn't what this checks: say so in the log.
        if (reloaded()) {
            Log.w(TAG, "the page reloaded behind the share sheet: " + whyReloaded());
            return;
        }
        assertFalse("export failed: " + after, after.startsWith("error") && !after.toLowerCase().contains("cancel"));
    }

    /** Whether the app's own screen is in front (not the share sheet). */
    private static boolean appInFront() {
        final boolean[] front = { false };
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                if (a instanceof ClassicActivity) front[0] = true;
            }
        });
        return front[0];
    }
}
