# Paperless Books

Android book reader (phones and tablets) for Paperless-ngx and local files. Black interface, real page-curl turns.

- **Tablet in landscape:** two-page spread with a spine. **Phone, or tablet in portrait:** one page.
- **Turning pages:** drag a page corner (the fold follows your finger), flick, or tap the right/left third of the screen. Reading is full screen (status and navigation bars hidden; swipe from the edge to see them); the top bar hides itself after a few seconds and a tap in the middle brings it back.
- **Zoom:** pinch in/out (up to 4×). While zoomed, one finger moves around the page, a swipe at the page edge or a side tap turns the page, and the zoom stays for the next pages (new page starts at its top-left). Double-tap returns to normal size.
- **Several books open:** each open book is a tab in the top bar. The Library also lists open books to resume.
- **Pin (★):** pins the current page, and the book always opens there. Tap ★ again to unpin. "Go to pin" jumps back to it.
- **Night / Day (top bar):** light text on black pages, remembered. Pictures keep their real colors: text books draw only the text light; on PDF pages the app finds picture areas and leaves them untouched (black-and-white line drawings may be inverted like text).
- **Save as PDF (share icon):** converts EPUB/DOCX/ODT/FB2/HTML/TXT into a real A5 PDF with selectable text.
- Position, pins and downloaded books are remembered per book. Paperless downloads are cached.

## Formats

| Format | How |
|---|---|
| PDF | Android PdfRenderer, original page shape |
| EPUB, DOCX, ODT, FB2 (also .fb2.zip), HTML, TXT | reflowed into book pages (serif, hyphenated, chapters start on a new page, EPUB images included) |
| Kindle: MOBI, AZW, AZW3 (KF8), PRC, Palm .pdb | unpacked from the Palm database (PalmDOC compression), with pictures and chapters, reflowed like EPUB |
| RTF | text and paragraphs (formatting, fonts and field codes dropped) |
| Word 97–2003 .doc | the document's main text, read from its piece table (fields show their result, not their code) |
| Comics: CBZ, CBR | one picture per page, whole and in real colours (also at night), in natural page order (page2 before page10) |
| Paperless documents (any type) | the archived PDF Paperless makes, so Office files open as PDF |

Not readable, with a clear message: DRM-locked Kindle books, KFX (Amazon's locked format; get AZW3 or EPUB), Kindle books with Huffman compression, DjVu (convert to PDF), RAR5 and 7-Zip comics (repack as CBZ), Word 6/95 and password-protected .doc.

Online libraries offer whichever of these formats they have (EPUB first, then PDF, Kindle, FB2, comics, Office, HTML, text), also when a library sends files with a generic type and only the file name says what they are.

## Install

1. Download the APK from the [releases](../../releases), or build: `gradlew assembleDebug` (JDK 17+, Android SDK 35). The APK is `app/build/outputs/apk/debug/app-debug.apk`.
2. Install: `adb install -r app-debug.apk`, or copy the APK to the device and open it.

## Set up Paperless

Settings (gear icon):
- **Home address**: e.g. `http://192.168.1.20:8000`. Tried first (1.5 s check); used whenever it answers.
- **Away address**: e.g. `https://paperless.example.com`, optionally behind Cloudflare Access (email code). Used when home doesn't answer.
- **Paperless username + password**, then **Sign in**. The app swaps them for your own API token (`POST /api/token/`), keeps only the token (encrypted), and forgets the password. Or paste an API token instead (Paperless → My Profile), e.g. if the account uses two-factor login.

Away from home, the first sign-in opens Cloudflare's email-code page inside the app; after you enter the code the app keeps Cloudflare's session cookie and sends it with every request. When that session expires (about 30 days), the page opens again on its own. There is deliberately no Cloudflare service-token option.

**Books folder:** the "Books" tab shows documents tagged **Libros** (changeable in Settings). The account you sign in with must be able to see the tag (Paperless object permissions). "All documents" opens any document without tagging it.

The app only reads from Paperless, except sign-in and the explicit "Send to Paperless" upload. It never changes or deletes documents. Token and Cloudflare cookie are stored encrypted on the device (EncryptedSharedPreferences), never in this repo.

## Online libraries (OPDS)

Library → **Online**. Browse, search, see a book's details and **Read**: the book downloads to the device, joins "On this device" and opens with the same page curl, spread and remembered position. EPUB is preferred (with images when offered), then PDF, FB2, HTML, text.

- Preloaded (free, legal, checked 13/11/2026): **Project Gutenberg** (full catalog + search) and **Standard Ebooks: new releases**. Standard Ebooks' full OPDS catalog needs a Patrons Circle login, and the Internet Archive and Feedbooks catalogs no longer exist.
- **Add library (OPDS link)**: any OPDS 1.2 (Atom) or 2.0 (JSON) catalog, with optional username/password (stored encrypted, sent only to that catalog's own host). Long-press a library you added to remove it.
- **Send to Paperless** (PDF books only; Paperless doesn't take EPUB): uploads to `POST /api/documents/post_document/` with the books tag. Needs an account allowed to add documents (your own; not the read-only test account). EPUBs stay on the device.

## Local files

Library → **+** → pick a file. It stays in "On this device". Long-press a cover to remove it from the list (the file itself is untouched).

## Accent colour

The A.R.T. accent, the same as the launchers: Settings → Accent colour. **This device only** keeps a colour here; **All devices** writes `accent` into the A.R.T. master overlay so every device follows it; **Follow shared** drops this device's own colour. The order is this device's colour, then the shared one, then the A.R.T. orange `#E8650A`. Sharing needs the master's address and token in `local.properties` (git-ignored, never in the repo):

```
overlay.master=<master overlay URL>
overlay.token=<its token>
```

Without them the app offers only **This device only** and the default orange.

## Language

English and Spanish. Settings → Language: Automatic (the device's language), English or Español; it switches at once.
New text goes through `t("English", "Español")` in `Lang.kt`.

## Testing without a real server

`tools/mock_paperless.py` is a read-only fake Paperless API: 130 books under a `Libros` tag, thumbnails, PDF download. From a folder holding `book.pdf` and `thumb.png`, run `python tools/mock_paperless.py` (add `--cf` to emulate Cloudflare Access with a fake email-code page; set `CF_OK=other` to simulate an expired session). In the emulator app use away address `http://10.0.2.2:8765`, an unreachable home address, and sign in as `reader` / `pw` (or paste token `test-token`).

## Testing formats

`app/src/androidTest/.../FormatsTest.kt` opens one sample of every format and checks text, title, chapters, pictures and comic page order. Put the samples in a folder and push it (the test skips missing files): `adb push <folder> /data/local/tmp/fmt`, then `adb shell chmod 644 '/data/local/tmp/fmt/*'` and run `adb shell am instrument -w -e class me.mauri.books.FormatsTest me.mauri.paperlessbooks.test/androidx.test.runner.AndroidJUnitRunner`. Samples used: `alice.azw3` (Standard Ebooks), `SampleDoc.doc`, `Bug47286.doc`, `rasp.doc`, `test-fields.doc`, `word95err.doc` and `biosketch.doc` (Apache POI test data), plus `test.mobi`, `test.rtf`, `test.fb2.zip`, `test.cbz` made by `python tools/make_format_samples.py <folder>` (needs Pillow; it also writes `cbr_src/`), `test.cbr` (RAR4) by `python tools/make_rar4_comic.py <folder>/cbr_src <folder>/test.cbr`, and `test5.cbr` (RAR5) from WinRAR.

## Code map

- `BookView.kt`: spread/single layout, gestures, page-curl renderer (fold reflection with crease and cast shadows)
- `Sources.kt`: PDF / EPUB / DOCX / ODT / FB2 / HTML / TXT page sources, format detection (`openSource`), PDF export
- `Formats.kt`: Kindle/Palm (MOBI, AZW3), comics (CBZ, CBR), RTF and Word .doc readers
- `Paperless.kt`: REST client (`/api/token/`, `/api/tags/`, `/api/documents/`, `/thumb/`, `/download/`, `post_document`), home-first address, Cloudflare login signal
- `Opds.kt` + `OnlineScreen.kt`: online libraries (OPDS 1.2/2.0 browse, search, download)
- `Store.kt`: encrypted settings, reading positions, pins, local file list
- `MainActivity.kt`: screens (connect, library, reader with tabs)
