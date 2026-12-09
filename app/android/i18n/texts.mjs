// The native app's texts: the web app's own (web/js/i18n*.js, every
// language, written once), one JSON file per language in the APK's assets
// (texts/<lang>.json), read by WebTexts.kt with the web's t() rules.
// Run by Gradle (app/build.gradle, webTexts) into build/; never committed.
//
//   node texts.mjs <out-dir>
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const out = process.argv[2];
if (!out) {
  console.error("usage: node texts.mjs <out-dir>");
  process.exit(2);
}
const i18n = new URL("../../../web/js/i18n.js", import.meta.url);
const { LANGS, LOCALES, STRINGS } = await import(i18n.href);
const dir = join(out, "texts");
mkdirSync(dir, { recursive: true });
for (const lang of LANGS) {
  const s = STRINGS[lang];
  for (const [k, v] of Object.entries(s)) if (typeof v !== "string") throw new Error(`${lang}.${k} is not text`);
  writeFileSync(join(dir, `${lang}.json`), JSON.stringify(s));
}
writeFileSync(join(dir, "langs.json"), JSON.stringify({ langs: LANGS, locales: LOCALES }));
