<div align="center">

<img src="docs/images/tanitim-1024x500.png" alt="TileType Keyboard" width="100%" />

<br />
<br />

# TileType Keyboard

**Sharp flat-tile Android keyboard with on-device Turkish & English smart autocorrect.**

<p>
  <a href="https://github.com/imhalid/metrokeyboard/releases/latest">
    <img src="https://img.shields.io/github/v/release/imhalid/metrokeyboard?style=flat-square&color=0050EF&label=Release" alt="Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B_(API_26)-00ABA9?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-Pure_JVM-6A00FF?style=flat-square&logo=kotlin&logoColor=white" alt="Pure Kotlin" />
  <img src="https://img.shields.io/badge/APK-~4.6_MB-60A917?style=flat-square" alt="APK 4.6 MB" />
  <img src="https://img.shields.io/badge/Privacy-100%25_On--Device-FA6800?style=flat-square" alt="100% On-Device" />
  <img src="https://img.shields.io/badge/Languages-T%C3%BCrk%C3%A7e_%2B_English-D80073?style=flat-square" alt="Türkçe + English" />
</p>

<p>
  <a href="https://github.com/imhalid/metrokeyboard/releases/latest">
    <img src="https://img.shields.io/badge/%E2%AC%87%EF%B8%8F_Download_Latest_APK-0050EF?style=for-the-badge" alt="Download Latest APK" />
  </a>
</p>

</div>

---

## Screenshots

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/images/01-keskin-klavye.png" alt="Sharp flat-tile keyboard" width="100%" /><br />
      <sub><b>Sharp Flat-Tile Design</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/02-cumleyi-anlar.png" alt="Context-aware autocorrect" width="100%" /><br />
      <sub><b>Context-Aware Spelling</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/03-parmagini-kaydir.png" alt="Word Flow swipe typing" width="100%" /><br />
      <sub><b>Word Flow &amp; Space Caret</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/04-yirmi-vurgu-rengi.png" alt="20 accent colours" width="100%" /><br />
      <sub><b>20 Accent Colours</b></sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="25%">
      <img src="docs/images/05-iki-dil-tek-klavye.png" alt="Type in both languages at once" width="100%" /><br />
      <sub><b>Bilingual Typing</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/06-aninda-duzenle.png" alt="Text editing panel and clipboard" width="100%" /><br />
      <sub><b>Editing Panel &amp; Clipboard</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/07-telefonda-kalir.png" alt="On-device privacy" width="100%" /><br />
      <sub><b>100% On-Device Privacy</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/images/08-panorama-ayarlar.png" alt="Panorama settings and personal dictionary" width="100%" /><br />
      <sub><b>Panorama Settings &amp; Stats</b></sub>
    </td>
  </tr>
</table>

---

## Highlights

![Flat Tiles](https://img.shields.io/badge/Flat_Tiles-20_Accents-0050EF?style=flat-square)
![Word Flow](https://img.shields.io/badge/Word_Flow-Swipe_Typing-1BA1E2?style=flat-square)
![T9](https://img.shields.io/badge/T9-Phone_Keypad-00ABA9?style=flat-square)
![Split Layout](https://img.shields.io/badge/Landscape-Split_Keys-60A917?style=flat-square)
![Autofill](https://img.shields.io/badge/Android_11%2B-Autofill_Chips-FA6800?style=flat-square)
![InPrivate](https://img.shields.io/badge/InPrivate-Zero_Logging-E51400?style=flat-square)
![Spell Checker](https://img.shields.io/badge/System-Spell_Checker-6A00FF?style=flat-square)
![Zero Native Libs](https://img.shields.io/badge/Runtime-Zero_Native_SO-333333?style=flat-square)

- **Crisp Tile Layout:** Flat square keys with hairline gaps, optional coloured Enter/Delete keys with neighbour glow, sticky accent popups, hold-space cursor gliding, optional number row, and landscape split layout.
- **Type in Both Languages at Once:** Write Turkish and English seamlessly in the same sentence without switching layouts — merged completions, Word Flow decoding, and bilingual protection keep words of each language intact.
- **Full Productivity Suite:** Word Flow swipe typing, classic T9 keypad, built-in text editing panel (arrows, select mode, word jumps, cut/copy/paste, undo/redo), clipboard history with pinning, text shortcuts, `@` contact mentions, and local-only typing statistics with milestones.
- **Privacy First:** Zero analytics, zero ads, zero cloud sync. Nothing is learned, recorded, or copied from password or private/incognito fields. Internet access is used **only** when you explicitly tap download on a spelling model in Settings.

---

## On-Device Spelling Models

Works immediately with built-in frequency dictionaries; compact neural & morphological models can be downloaded on demand from **Settings → Languages → Spelling Models** (pinned revisions, SHA-256 verified, pure-Kotlin inference with no native runtime):

| Language | Engine | Size | What It Fixes | License |
| :--- | :--- | :---: | :--- | :---: |
| **Türkçe** | [`tinyfix-tr`](https://github.com/imhalid/tinyfix-tr) | 6.0 MB | Apostrophes (`ankaraya` → `Ankara'ya`), joined/split (`hiç bir` → `hiçbir`, `masa da` → `masada`, `geliyormusun` → `geliyor musun`), Turkish letters, morphology veto, sentence context (`bende geldim` → `ben de geldim`) | CC BY-SA 4.0 · Apache 2.0 |
| **English** | [`tinyfix`](https://github.com/cfahlgren1/tinyfix) + [`paperweight/tinyfix`](https://huggingface.co/paperweight/tinyfix) | 3.4 MB | Context-aware real-word mistakes (`form` → `from`, `their` → `there`, `to` → `too`, `your` → `you're`), misspellings, and contractions via a custom pure-Kotlin ONNX interpreter | MIT |

> Press **Backspace** right after any correction to undo it and protect that word automatically. Both engines also power Android's system-wide spell checker.

---

## Build Flavours

Two skins (`metro` · `channel`) × two distribution targets (`play` · `direct`):

| Flavour | App Name | Package ID | `READ_SMS` OTP | Target |
| :--- | :--- | :--- | :---: | :--- |
| `metroPlay` | **TileType Keyboard** | `com.imhalid.tiletype` | No *(Autofill only)* | Google Play (`.aab`) |
| `metroDirect` | **TileType Keyboard** | `com.imhalid.tiletype` | Optional (in-memory) | GitHub / Sideload (`.apk`) |
| `channelDirect` | **Channel Keyboard** | `com.imhalid.tiletype.channel` | Optional (in-memory) | Side-by-side console-menu theme |

---

## Build & Test

```bash
# Debug build (direct / sideload)
./gradlew :app:assembleMetroDirectDebug
adb install -r app/build/outputs/apk/metroDirect/debug/app-metro-direct-debug.apk

# Release builds (uses keystore.properties when present)
./gradlew :app:bundleMetroPlayRelease      # Google Play AAB (no READ_SMS)
./gradlew :app:assembleMetroDirectRelease  # GitHub sideload APK (with optional SMS OTP)
./gradlew :app:assembleChannelDirectRelease

# Unit tests (engine, bilingual, tinyfix-tr & tinyfix-en parity)
./gradlew :app:testMetroDirectDebugUnitTest

# End-to-end device test via adb
python3 tools/device_test.py --shots shots
```

Porting & benchmark notes for the Turkish engine live in [`docs/tinyfix-port.md`](docs/tinyfix-port.md).

---

## Credits

- **Typeface:** Selawik © Microsoft, SIL Open Font License 1.1 (`app/src/main/assets/fonts/OFL-Selawik.txt`).
- **Word lists:** FrequencyWords by Hermit Dave, CC BY-SA 4.0 (`app/src/main/assets/dict/LICENSE.txt`).
- **Turkish spelling (`tinyfix-tr`):** [imhalid/tinyfix-tr](https://github.com/imhalid/tinyfix-tr) (CC BY-SA 4.0; Wikipedia & OpenSubtitles/OPUS); morphology derived from Zemberek-NLP © 2018 Ahmet A. Akın, Mehmet D. Akın (Apache License 2.0, `app/src/main/assets/tinyfix/LICENSE-zemberek.txt`).
- **English spelling (`tinyfix`):** [cfahlgren1/tinyfix](https://github.com/cfahlgren1/tinyfix) by Caleb Fahlgren and [paperweight/tinyfix](https://huggingface.co/paperweight/tinyfix) model (MIT License, `app/src/main/assets/tinyfix-en/NOTICE.txt`).
