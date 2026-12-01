// The provider's own words when a request fails, for status errors.

/** The start of an error response, as one line of text: " (…)" or "".
 * HTML and JSON alike; any `key=`/`token=` in it masked (the cycle masks
 * the keys themselves too). */
export async function providerSaid(r) {
  const text = (await r.text().catch(() => ""))
    .replace(/<[^>]*>/g, " ")
    .replace(/((?:api[_-]?)?key|token|secret|subscription-key)=[^&\s"'<>]*/gi, "$1=***")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 160);
  return text ? ` (${text})` : "";
}
