# In-keyboard translation

Open **Translate** from the tools drawer (or pin it to the toolbar by
dragging). The panel captures the selected text, or the text before the
cursor (current paragraph), and can **Insert** the translation at the
cursor, **Replace** the original, or **Copy** it. You can also type into
the panel directly. Default pair is Bangla → English; the last-used pair
is remembered, Arabic is in the searchable language list, and the pair
auto-flips when the captured text is clearly in the current target
language. Translation is disabled in password/incognito fields.

## Providers (researched Dec 2026)

| Provider | Key needed? | Free allowance | Notes |
|---|---|---|---|
| **MyMemory** (default) | No | 5,000 chars/day anonymous per IP; 50,000/day with your own contact email in Settings → Translation (no signup) | Keyless and works out of the box. Translation-memory + MT, so quality varies. Requests are capped at 500 UTF-8 bytes, so long text is chunked automatically. |
| **LibreTranslate** (optional) | Your instance | Self-hosted: free/unmetered | The public libretranslate.com instance now requires a paid API key and free community mirrors are unreliable, so bring your own instance URL (+ key if it requires one) in Settings → Translation. Self-host: `docker run -p 5000:5000 libretranslate/libretranslate`. |
| DeepL / Google / Microsoft | Yes (+ account, usually billing) | DeepL ~1M chars total for new devs; Google 500k/month; Microsoft 2M/month | Not bundled: all require the user to register and paste a key. The `TranslationProvider` abstraction makes adding one straightforward. |
| Argos (offline) | No | Free | Supports Bengali and Arabic (~71 MB per direction for bn↔en), but has no maintained Android/Kotlin runtime; would need native CTranslate2 + SentencePiece and ~140–230 MB of models. Rejected for now. |

No API key or email is hardcoded anywhere; credentials come only from the
user's own settings and are stored on-device.

## Privacy

Text is sent to the selected provider's server when you tap Translate
(or while typing, if auto-translate is enabled — off by default because
it burns MyMemory's free quota). Nothing is sent from password or
incognito fields.

## Known limitations

- Manual typing into the panel receives raw key text: fixed Bangla
  layouts and English work as-is, but the Borno phonetic layout produces
  Latin letters in the panel (capture-from-editor is the primary flow).
- Long-press symbol popups and gesture typing still commit to the editor
  while the panel is open; use the refresh button to re-capture.
- MyMemory language coverage/quality for some pairs (e.g. bn↔ar) is
  weaker than commercial MT.
