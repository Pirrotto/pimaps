# PiMaps translations

PiMaps texts live apart from the CoMaps ones, so upstream imports never touch them:

| What | File |
|---|---|
| App strings (source: English) | `android/app/src/main/res/values/strings_pimaps.xml` |
| App strings per language | `android/app/src/main/res/values-XX/strings_pimaps.xml` |
| Privacy page | `data/privacy.html` (one `<div id="privacy-XX">` per language) |
| Welcome page | `data/welcome.html` (`<div id="welcome-XX">`) |
| PiMaps credits | `data/copyright.html`, PiMaps section (`<div id="pimaps-credits-XX">`) |

The HTML pages pick the block whose id matches the phone language (`navigator.language`, first part only, e.g. `pt` for
`pt-BR`) and fall back to English. CoMaps texts (`strings.xml`, the FAQ body) are translated upstream and are not
edited here.

Languages: it (original), en (source), de, fr, es, pt-rBR, nl, pl, ru, uk, tr, ar, zh (Simplified), ja.

Spoken alerts (traffic jams, incidents, closures, arrival, speed) use the **voice language** chosen in the navigation
settings, not the app language (`PiMapsVoiceText`). If a language has no translation, Android falls back to English.

## Review by native speakers wanted

The translations were made by the maintainers with AI help. These texts matter most and should be checked by someone
who speaks the language natively. Open an issue or a pull request with corrections.

1. **Google traffic consent** — `pimaps_google_consent_title`, `pimaps_google_consent_message`,
   `pimaps_google_traffic_summary`. It must stay clear that the feature is **unofficial, not affiliated with Google,
   can stop working**, and that position and destination (rounded) are sent every 2 minutes, only while navigating.
2. **"Unofficial feature"** wording — in the consent above and in the Google item of `privacy.html`.
3. **Privacy page** — the whole `privacy-XX` block of `data/privacy.html` (what stays on the phone, what is sent and
   to whom, logs).
4. **Safety alerts** (spoken while driving, must be short and natural when read by the phone voice):
   `pimaps_jam_alert_m`, `pimaps_jam_alert_km`, `pimaps_incident_alert`, `pimaps_minutes` (plural),
   `pimaps_speed_warning`, `pimaps_closure_uncertain`, `pimaps_closure_confirmed`, `pimaps_arrived`.
5. **Enforcement alerts** — `pimaps_enforcement_summary` (legal meaning: never active where forbidden).

Known doubts:

- **pl, ru, uk**: distances in spoken alerts use `m` / `km` (and ar uses `كم`) to avoid wrong noun cases after
  numbers. Please check that the phone voice reads them as "metres"/"kilometres".
- **ar**: `pimaps_minutes` keeps the number in every form (`%d دقيقة`, `%d دقيقتان`, …); the more natural
  "دقيقة واحدة" for one would drop the number. Check the Settings breadcrumb `الإعدادات ‹ الملاحة`.
- **tr, ja, zh**: word order changes in `pimaps_incident_alert` (`%2$d` before `%1$s`): check the spoken result.
- **pt-rBR** is Brazilian Portuguese; European Portuguese falls back to it on the HTML pages (`pt`).
- **ja**: `pimaps_incident_camera` uses "移動式オービス" (colloquial); "移動式速度取締機" is more formal.
- **FAQ**: the FAQ body comes from CoMaps and has no it, nl, ar, ja; those languages see the English FAQ.

## How to add or fix a language

1. Copy `android/app/src/main/res/values/strings_pimaps.xml` to `values-XX/strings_pimaps.xml`
   (`XX` = Android code, e.g. `values-cs`, `values-pt-rBR`, `values-zh`).
2. Remove every entry marked `translatable="false"` (links, keys, names) and the `<string-array>`.
3. Translate the texts, following these rules:
   - keep placeholders exactly: `%1$s`, `%2$d`, `%d` (you may change their order, not their numbers);
   - keep `\n` and `\n\n` (paragraph breaks) in the same number; never put a real line break inside a string;
   - escape `'` as `\'` and `"` as `\"`; or use typographic quotes (’ “ ” « »), which need no escape;
   - keep unchanged: PiMaps, TomTom, Google, OpenStreetMap, CoMaps, Android Auto, `© OpenStreetMap`, links, HTML tags;
   - plurals (`pimaps_minutes`): give every category your language needs — `one`/`other` for most languages,
     `one`/`few`/`many`/`other` for ru, uk, pl, all six for ar, only `other` for ja, zh;
   - Android Auto and spoken alert texts must stay short;
   - tone: informal where it is usual in apps (de "du", es "tú", nl "je"), polite where it is usual (fr "vous",
     pt-BR "você"); keep a neutral form where possible.
4. For the HTML pages, copy the English block (`id="privacy-en"`, `welcome-en`, `pimaps-credits-en`), change the id
   suffix and `lang` to your language code (add `dir="rtl"` for right-to-left languages) and translate the text.
5. Add the language code to `LANGS` in `tools/pimaps/check_translations.py` and run:

   ```
   python3 tools/pimaps/check_translations.py
   ```

   It reports missing or extra strings, broken placeholders, `\n` mismatches, real line breaks, missing names,
   wrong plural categories, unescaped quotes and texts much longer than English. The same check runs in the
   "Java check" workflow.
