# Metro Keyboard

An Android keyboard (Kotlin) that looks and behaves like the Windows 10 Mobile keyboard. Its only
third-party library is sherpa-onnx, for offline voice typing; Turkish spelling is tinyfix-tr, ported
to Kotlin.

## What it does

- **Metro look**: flat square keys, hairline gaps, Segoe-style labels (Selawik), accent-coloured
  press feedback and key preview, the 20 Windows Phone accent colours, dark / light / system theme.
  Windows 10 Mobile colours (charcoal, lighter function keys), the language shown on the space
  bar (swipe it to switch). The cursor is moved from the text editing panel in the bar.
  Enter (in the accent) and backspace (red) light the keys around them: a soft wash and a brighter
  rim that fade with the distance from the whole edge of the key. A held key lights its neighbours too: the light fades in, stays a moment after
  the key is let go, then fades out.
- **Layouts**: English QWERTY, Turkish Q (ğ ü ş ı i ö ç), two symbol pages (1/2, 2/2), emoji panel
  with categories and recents, phone/number keypad, e-mail (`@`, `.com`) and URL variants.
- **Word Flow (shape writing)**: slide across the letters; the trace is drawn in the accent colour,
  the word is inserted with automatic spaces, alternatives appear in the suggestion bar, one
  backspace removes the whole flowed word.
- **Text suggestions and autocorrect**: keyboard-aware spelling correction (neighbouring keys,
  doubled/missed letters, swapped letters, missing apostrophes, missing Turkish accents:
  `gunaydin` → `günaydın`), completions, next-word predictions learned from your typing,
  backspace right after a correction undoes it (and the word is left alone afterwards),
  new words are learned (tap the plain word in the bar, or type it twice).
  Put the cursor at the end of a word written earlier and it is offered corrections again: the text
  only changes when you pick one, and space never corrects a word you wrote and left (type a letter
  into it and it counts as a word being written again).
- **Both languages at once** (settings → *type in both languages at once*, with more than one
  language chosen): the words of every chosen language are suggested, autocorrected and flowed
  together, so you can write türkçe with English words in it without switching. Each language
  ranks a word by how common it is in its own list and the bars are merged on that, so the better
  word wins whichever language it comes from. A plain word of one language is never corrected into
  another's, by the dictionary or by tinyfix, and is not learned as a new word. The keys, the
  capitals and the words learned still follow the language on the space bar: only one alphabet
  fits on the keys.
- **Turkish spelling rules (tinyfix)**: in Türkçe, [tinyfix-tr](https://github.com/imhalid/tinyfix-tr)
  (ported to Kotlin, offline) decides first at each space: apostrophes on names (`ankaraya` →
  `Ankara'ya`), joined and split words (`hiç bir` → `hiçbir`, `masa da` → `masada`,
  `geliyormusun` → `geliyor musun`), Turkish letters, known misspellings (`herkez` → `herkes`).
  Its morphology knows every inflected form, so rare forms are never "corrected" into a dictionary
  word, and unknown words get its ranked suggestions in the bar. When you end a sentence or pause
  for a second, the sentence is checked again with the words on both sides and a small context
  model (`bende geldim` → `ben de geldim`); its changes apply only where the text is still exactly
  as checked, and backspace right after undoes them. Undoing a correction makes tinyfix leave that
  text alone. Dictated Turkish gets the same rules. Settings: *turkish spelling rules (tinyfix)*,
  *check whole sentences with the context model*, *capitalise names and abbreviations (turkish)*
  (all on). Never in passwords, shortcut triggers, addresses or code.
- **Typing details**: sentence auto-capitalisation, double-tap shift for caps lock, double space
  inserts ". ", punctuation attaches to the previous word after a suggestion, long-press for
  accents and punctuation, backspace repeat, rolling multi-finger typing, Turkish İ/ı casing.
- **System spell checker**: the same dictionaries underline mistakes in every app.
- **Clipboard history**: the last 20 text clips (an hour each; pinned ones stay), a chip in the
  suggestion bar for something just copied, and a clipboard panel (clipboard icon in the idle bar).
  Clips marked sensitive or copied from password fields are skipped.
- **InPrivate fields**: in password fields and fields that ask for no personalised learning
  (incognito tabs), nothing is learned or remembered (words, emoji recents, clips); a small mark on
  the space bar shows it.
- **Optional number row** above the letters (setting *show number row*), with superscripts and
  fractions on long press.
- **Split keyboard in landscape** (setting *split the keyboard in landscape*, on by default): the
  letters and symbol pages part into a left and a right half with an empty band in the middle
  (`q w e r t | y u i o p`, Turkish `q w e r t y | u ı o p ğ ü`), a space key on each side. Word Flow
  still works across the gap; T9, the number pads and the panels stay full width.
- **Text editing panel** (cursor icon in the idle bar): arrows with key repeat around a *select*
  toggle, word left / right, line start / end, select all, cut, copy, paste, undo / redo,
  delete word.
- **Text shortcuts** (settings → *text shortcuts*): your own `brb` → *be right back*, `@@` → an e-mail
  address. A typed shortcut offers its phrase as the first suggestion; optionally space expands it
  (backspace right after undoes it). They work in private fields too, never in passwords.
- **Voice typing in Turkish, offline** (microphone in the idle bar while the keyboard is in Türkçe;
  not in password fields): a panel with a level meter and a stop button replaces the keys, the words
  appear as you speak and are committed at each pause, with a capital at sentence starts and a space
  before them as needed. Speech is recognised on the phone by [seda-v0.2](https://huggingface.co/atasoglu/seda-v0.2)
  models running in sherpa-onnx; nothing is recorded or sent anywhere, and the keyboard itself never
  goes online. The tiny model (0.64 s chunks, greedy) is built in; settings → *voice typing* asks for
  the microphone permission, tests it, and downloads bigger packs from Hugging Face (pinned
  revisions, SHA-256 checked, resumable): the tiny model with its language model (25.3 MB) and
  seda-v0.2 *balanced* (90.7 MB). The best installed pack is used. Listening stops by itself after
  8 s without new words. The text is spoken-form (lowercase, no punctuation, numbers as words): seda's
  formatter model (punctuation, casing, digits) needs ONNX Runtime's Java API and is not used yet.
- **Typing statistics and milestones** (settings → *typing statistics*): words by how they went in
  (typed, picked from suggestions, Word Flow, T9, voice, shortcuts), keystrokes saved per method
  (a pick saves the letters not typed, a flowed word its length − 1, T9 the presses of multi-tap
  keypads, a shortcut its phrase − trigger), how far your finger flowed (measured with the screen's
  density), corrections kept and undone, dictated words and listening time, typing speed (characters
  ÷ 5 per minute of active typing; pauses over 5 s don't count), streaks, the last 30 days as bars, and
  24 tiered milestones (a short accent banner in the bar when one is reached). Counts only, never text;
  nothing is counted in password and private fields. Setting *keep typing statistics* (on), *reset
  statistics* on the page.
- **Personal dictionary** (settings → *personal dictionary*): the learned words per language, with
  search, delete, add and clear; export / import of all words and shortcuts as a plain text file;
  import of Android's own personal dictionary (its words, and its shortcuts as text shortcuts).
- **From your phone** (settings → *from your phone*), each with its own switch:
  - *passwords and sign-ins from autofill* (Android 11+): the autofill service in use (Samsung Pass,
    Google, Bitwarden …) puts its sign-in chips in the bar. They are drawn by the service; the keyboard
    never sees what is in them, a tap fills the field.
  - *contacts with @*: type `@` at the start of a word (and a name, or nothing yet) and the bar lists
    matching contacts (Turkish letters folded: `@sukru` finds Şükrü); a tap replaces `@name` with
    `Name (number)`. `@` typed from the symbols goes straight back to the letters. The name after `@`
    is never autocorrected; `ali@mail` stays an address. Plain text fields only (contacts permission).
  - *codes from text messages*: the one-time code of a message from the last 10 minutes shows as a
    chip in the bar; a tap types it (SMS permission).
  Contacts and messages are read into memory only: never written to a file, backed up or sent.

## Build and install

The same code builds two apps that differ only in their look (product flavors, `Skin.CHANNEL`):

- **metro** (`com.metrokeyboard`): the Windows Phone keyboard described above.
- **channel** (`com.metrokeyboard.channel`, *Channel Keyboard*): the same keyboard in a bright
  console-menu style: pinstriped silver background, rounded tiles with grey frames and an accent
  pointer ring on the held key, and a curved bottom bar whose raised ends carry the symbols and
  enter keys as round buttons. It starts in the light theme with a sky-blue accent. Its drawing
  vocabulary is `ui/ChannelArt.kt`.

Both can be installed side by side.

```bash
./gradlew :app:assembleMetroDebug
adb install -r app/build/outputs/apk/metro/debug/app-metro-debug.apk
./gradlew :app:assembleChannelDebug
adb install -r app/build/outputs/apk/channel/debug/app-channel-debug.apk
```

The APK is for 64-bit ARM phones only (`arm64-v8a`; voice typing's native code). On an x86_64
emulator build with `-Pemulator`, which adds the x86_64 libraries: ONNX Runtime's ARM code crashes
under the emulator's ARM translation, so voice typing is offered only where the libraries run
natively. sherpa-onnx is vendored as the official AAR of its v2.0.4 release
(`app/libs/sherpa-onnx-2.0.4.aar`, SHA-256 checked before every build).

Open **Metro Keyboard** from the launcher, tap *enable the keyboard*, then *choose metro keyboard*.

## Tests

```bash
./gradlew :app:testMetroDebugUnitTest     # engine: autocorrect, Word Flow decoding, typing logic
python3 tools/device_test.py --shots shots # end-to-end on a device/emulator via adb
```

The tinyfix port is checked against golden output of the TypeScript engine
(`app/src/test/resources/tinyfix/golden/`, regenerated with the `tools/make_golden*.ts` scripts);
how it was ported and how the keyboard uses it: `docs/tinyfix-port.md`.

The device test needs the debug build selected as the input method; on an emulator with a
hardware keyboard also run `adb shell settings put secure show_ime_with_hard_keyboard 1`.

Voice typing on a device or emulator (debug builds): `adb shell am broadcast -n
com.metrokeyboard/.bench.VoiceProbe --es wav /data/local/tmp/speech.wav [--es pack large]` decodes a
16 kHz WAV with a pack and logs the text (tag `MetroVoiceProbe`); `--es feed <wav>` makes the
keyboard's voice typing listen to that recording instead of the microphone (`--es feed ""` undoes it).

## Credits

- Typeface: Selawik © Microsoft, SIL Open Font License 1.1 (`app/src/main/assets/fonts/OFL-Selawik.txt`).
- Word lists: FrequencyWords by Hermit Dave, CC BY-SA 4.0 (`app/src/main/assets/dict/LICENSE.txt`).
- Turkish autocorrect data (tinyfix-tr by imhalid, `app/src/main/assets/tinyfix/`): CC BY-SA 4.0; word frequencies
  from Turkish Wikipedia (CC BY-SA 4.0) and OpenSubtitles via OPUS (Lison & Tiedemann 2016), see `NOTICE.txt`.
- Turkish morphology: derived from Zemberek-NLP © 2018 Ahmet A. Akın, Mehmet D. Akın, Apache License 2.0
  (`app/src/main/assets/tinyfix/LICENSE-zemberek.txt`).
- Voice models: [seda-v0.2-tiny](https://huggingface.co/atasoglu/seda-v0.2-tiny) (built in, unmodified,
  `app/src/main/assets/voice/seda-v0.2-tiny/NOTICE.txt`) and [seda-v0.2](https://huggingface.co/atasoglu/seda-v0.2)
  (downloaded) by Ahmet Atasoğlu, CC BY-SA 4.0.
- Speech recognition: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (k2-fsa), Apache License 2.0,
  with [ONNX Runtime](https://github.com/microsoft/onnxruntime) (Microsoft), MIT License.

Windows and Windows Phone are trademarks of Microsoft; this project is not affiliated with Microsoft.
