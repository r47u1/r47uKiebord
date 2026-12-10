# GIF Search

Search and send GIFs from the keyboard: open the tools drawer → **GIFs**
(or pin the GIF tool to the toolbar), type to search, tap a GIF to send it
into the current app. Long-press copies it instead. An empty search shows
trending GIFs.

## An API key is required (free)

There is no keyless GIF search API: Google shut the Tenor API down on
2026-06-30 (new keys stopped 2026-01-13). Kiebord therefore uses a
**user-supplied free key**, stored only on the device
(Settings → GIF Search). No key is shipped with the app.

### Option 1: KLIPY (recommended, lifetime-free)

1. Create a free account at <https://partner.klipy.com/api-keys>
2. Open **API Keys**, add a platform (Android) to generate an app key.
3. Paste the key in Kiebord: Settings → GIF Search (or "Paste key" in the
   GIF panel).
4. Test keys allow 100 calls/hour. For unlimited calls, request
   production access in the Partner Panel. Disable ads for the app key
   there so only GIFs appear in the grid.

### Option 2: GIPHY

1. Create a free account at <https://developers.giphy.com/dashboard/>
2. Choose **Create an App → API**, name it, and copy the API key.
3. Paste it in Settings → GIF Search (select GIPHY as provider first).
4. New keys are free "beta" keys limited to 100 calls/hour; production
   keys are reviewed and priced by GIPHY.

## Implementation notes

- Providers: `GifProvider` abstraction with KLIPY and GIPHY
  implementations (`feature/ime/.../gif/`). One provider is shown at a
  time (provider terms forbid mixing sources in one grid), with required
  attribution ("Powered by KLIPY" / "Powered By GIPHY", and KLIPY's
  "Search KLIPY" placeholder).
- HTTP: `HttpURLConnection` (existing codebase pattern), HTTPS only,
  timeouts and size caps. JSON via kotlinx-serialization (already a
  project dependency). No Coil/Glide: previews are small and animation
  uses platform `ImageDecoder`/`AnimatedImageDrawable` (API 28+; static
  first frame below that), with a small in-memory LRU only.
- Sending: the chosen GIF is downloaded to `cacheDir/gif_shared/`
  (10 MB cap, GIF magic checked) and committed with
  `InputConnectionCompat.commitContent` (`image/gif`, FileProvider URI).
  If the target app does not accept rich content, the GIF is copied to
  the clipboard and a Share action is offered.
- Content safety: GIPHY `rating=pg`, KLIPY `content_filter=medium`.
