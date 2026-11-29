# GPLv3 section 7 additional permission for Google ML Kit (`play` flavor)

> **Exception text finalized as is by the copyright holder, risk accepted without counsel review, 2026-11-29.**
> Attribution review is still open. Written by Lens (the `:ocr` agent) on 2026-11-27 (America/New_York). Not legal
> advice. Placeholders in [brackets] are still to be filled when the text is placed in `LICENSE`. The AI-assisted
> authorship note and other non-exception items in section 3 remain open.

Decision this implements (user, relayed by the parent agent on 2026-11-27): the app is **GPL-3.0-or-later**, ships on
**Google Play and F-Droid**, the `play` flavor keeps **Google ML Kit** under a GPLv3 section 7 additional permission,
and the `free` flavor contains **no Google SDKs** (Tesseract is its full OCR path).

Model: the FSF's notice for linking GPLv3 programs with GPL-incompatible libraries
(https://www.gnu.org/licenses/gpl-faq.html#GPLIncompatibleLibs, read 2026-11-27). Following that FAQ, the braced
"Corresponding Source shall include the library source" sentence is **removed**, because Google does not publish ML
Kit's source and nobody could comply with it. The FAQ also says the notice should be put in each file the permission is
granted for; we propose the LICENSE/NOTICE file plus a one-line pointer in each source file header.

## 1. Text for the LICENSE file (append after the GPL-3.0 text, or in a `LICENSE-EXCEPTION` file referenced from it)

```
[App name]
Copyright (C) [years] [names of copyright holders, or "the [App name] contributors, see AUTHORS"]

This program is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later
version.

This program is distributed in the hope that it will be useful, but WITHOUT
ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

You should have received a copy of the GNU General Public License along with
this program. If not, see <https://www.gnu.org/licenses/>.

Additional permission under GNU GPL version 3 section 7

If you modify this Program, or any covered work, by linking or combining it
with the Google ML Kit libraries (Maven group "com.google.mlkit") or the
Google Play services, Firebase and Google Android Transport libraries that
those ML Kit libraries require at runtime (Maven groups
"com.google.android.gms", "com.google.firebase" and
"com.google.android.datatransport"), or a modified version of any of those
libraries, containing parts covered by the terms of the Google ML Kit Terms of
Service, the Google APIs Terms of Service, the Android Software Development
Kit License Agreement or other license terms set by Google LLC for those
libraries (together, the "Google ML Kit Libraries"), the licensors of this
Program grant you additional permission to convey the resulting work.

This additional permission applies only to the Google ML Kit Libraries named
above. It does not permit combining this Program with any other library that
is not compatible with the GNU General Public License, and it does not change
the license of any third-party code included in this Program. In particular it
does not, and cannot, grant any permission for code whose copyright is not
held by the licensors of this Program.

You may remove this additional permission from your copy, or from any
modified version of this Program, as allowed by section 7 of the GNU General
Public License version 3. If you do, you may not distribute builds of your
version that include the Google ML Kit Libraries.
```

Source-file header pointer (proposed, for every file whose copyright we hold):

```
// SPDX-License-Identifier: GPL-3.0-or-later WITH LicenseRef-[AppName]-MLKit-exception
// Copyright (C) [years] [holder(s)]. See LICENSE for the additional permission for Google ML Kit.
```

Drafting points recorded at finalization (accepted as-is, 2026-11-29, not changed):
1. Whether naming Maven groups is precise enough, or whether the exact artifact list should be enumerated
   (today: `com.google.mlkit:text-recognition` 16.0.1 and its script variants, plus their transitive Google
   dependencies, e.g. `play-services-base`, `play-services-basement`, `play-services-tasks`, ML Kit `common`,
   `vision-common`/`vision-interfaces`, `play-services-mlkit-text-recognition-*`; the full transitive list from a real
   Gradle `playReleaseRuntimeClasspath` was not produced, UNVERIFIED).
2. Whether a narrower wording ("solely to provide on-device text recognition") is wanted, so the permission cannot
   be used later for, e.g., Firebase Analytics or ads SDKs in the same groups. The draft above is broader because ML
   Kit pulls Play services / Firebase / Transport internals.
3. Whether the last paragraph (consequence of removing the permission) is needed; it restates GPLv3 section 7 and
   could be dropped.
4. The SPDX `LicenseRef-` name and whether to register the text in the repository's REUSE `LICENSES/` directory.

## 2. Plain-language version for the in-app "Licences / Notices" screen

> **ATTRIBUTION REVIEW still open.** The plain-language exception text below was finalized as is on 2026-11-29.

**Play Store version**

[App name] is free software under the GNU General Public License, version 3 or (at your option) any later version.
You may use, study, share and change it. The source code is at [repository URL].

This version also uses Google ML Kit to recognise text in scanned pages. ML Kit is not open source; it is provided
by Google under its own terms ([link to ML Kit terms]) and may contact Google's servers (for example to send usage
statistics). The authors of [App name] give an extra permission that allows the app to be distributed together with
ML Kit. That permission covers only our own code and only ML Kit and the Google libraries it needs.

If you want an app without any Google components, install the F-Droid version: it uses only open-source text
recognition (Tesseract).

**F-Droid version**

[App name] is free software under the GNU General Public License, version 3 or (at your option) any later version.
This version contains no Google libraries; text recognition uses Tesseract (Apache License 2.0). The source code is at
[repository URL].

(Both screens must also list every third-party component and its licence; that list is generated from LICENSES.md
and is not part of the exception text. Attribution review is still open and must check Tesseract, Leptonica, libjpeg, libpng, PDFium and its
bundled libraries, tessdata, Kotlin libraries, and ML Kit's own notices in `play`.)

## 3. Caveats

The exception text in sections 1–2 was finalized as is on 2026-11-29. The list below is not a precondition for that
text. Items that remain open are labelled as such (attribution review, AI-assisted authorship, the sole-holder
record, F-Droid's view of a LICENSE that contains this permission, and GPL-3.0-or-later as a working assumption).
The espeak lexicon risk was accepted on 2026-11-27 (section 3.3).

1. **Only copyright holders can grant it** (today: the user alone, see point 2). The FSF FAQ: "Only the copyright holders for the program can legally
   release their software under these terms ... you cannot authorize the exception for [other authors' GPL code]."
   Every person (or their employer) who has contributed copyrightable code must agree, **including past
   contributors**. Code from anyone who does not agree must be rewritten or removed from the `play` build.
2. **Future contributions: DCO, not a CLA** (decision by Jojo, 2026-11-27). The final wording is in `CONTRIBUTING.md`
   (DCO 1.1 text, `Signed-off-by:` on every commit, contributions licensed GPL-3.0-or-later **with** this additional
   permission, `scripts/check-dco.sh`). The CLA option that was drafted earlier has been removed. A DCO does not give
   anyone the right to *change* the exception later: adding another Google SDK would need the consent of every
   contributor who has signed off since the first outside contribution.
   **Current holder (record):** as reported by Jojo on 2026-11-27, the user is currently the sole copyright holder, so
   the exception is theirs to grant; not independently verified. Open item (not resolved at exception finalization):
   review of AI-assisted authorship and any third-party files in the repository.
3. **It cannot cover third-party GPL or AGPL code.** Any GPL/AGPL library written by others stays under its own terms,
   which forbid combining it with proprietary ML Kit. So no third-party GPL/AGPL code may be in the `play` flavor.
   Per-dependency check (details in LICENSES.md section E):
   * **MuPDF, Ghostscript, iText 7 (AGPL):** `free` only at most. MuPDF in `play` only with an Artifex commercial
     licence. Consequence of a flavor-specific PDF engine: **two PDF code paths to test** (MuPDF in `free`, PDFium in
     `play`). Current recommendation (docs/PDF_ENGINE_COMPARISON.md): PdfiumAndroid in both flavors, no MuPDF.
   * **DjVuLibre (GPL-2.0-or-later per libdjvu headers):** compatible with our GPL-3.0-or-later, but **`free` only**
     unless its authors grant the same kind of permission.
   * **espeak-ng-derived pronunciation lexicon (GPL-3.0-or-later data): DECISION 2026-11-27, ships in BOTH flavors,
     including `play`.** Owner decision, user's words (in Jojo's chat, verified by Lens): "I recommend using espeak if it
     is the preferred pronunciation dictionary for both android and f Droid." Scope: only the derived lexicon *data*
     file ships; the espeak-ng runtime (libespeak-ng) and `espeak-ng-data` do **not** ship in either flavor.
     **Accepted risk: MEDIUM.** The §7 permission above cannot cover this lexicon, because it is third-party GPL
     material whose copyright is held by the espeak-ng authors, not by us. Distributing `play` therefore relies on
     the argument that the lexicon is separate data loaded at runtime (an "aggregate" / input data under GPLv3 §5
     and the FSF FAQ on data vs. code), not code linked with ML Kit, so the GPL on the lexicon does not reach the
     ML Kit-linked program. That argument is not settled and must not be treated as cleared. To keep it as strong as
     possible: (a) ship the lexicon as a separate, unmodified-format data asset with its own GPL-3.0-or-later notice,
     source and derivation script; (b) never compile it into code or a generated Kotlin/C table; (c) keep the
     reader able to run without it (fallback pronunciation path); (d) offer its corresponding source alongside the
     APK. If counsel rejects the separate-data argument, the fallback is a non-GPL lexicon (e.g. CMUdict-derived,
     BSD-style) in `play`, with espeak in `free` only.
     **RISK ACCEPTED WITHOUT COUNSEL REVIEW (2026-11-27).** The project owner, who as reported by Jojo is the sole
     copyright holder of the app's own code, declined a counsel review of this item. The owner answered a question card
     in Jojo's chat, verified by Lens: "I accept the risk, no lawyer review needed." This item is therefore no longer
     flagged for counsel. The acceptance does not change the licence on the lexicon itself: the espeak-ng authors hold
     its copyright, and the steps (a) to (d) above remain required. The exception text was later finalized as is
     (2026-11-29) without counsel review; attribution review and the AI-assisted authorship note (section 3.2) remain open.
   * **Other modules (not checked by Lens, must be checked by their owners):** Piper TTS (`piper1-gpl`, GPL-3.0) and
     the espeak-ng *runtime* (GPL-3.0-or-later) (licences from general knowledge, UNVERIFIED this session) must not be
     linked into the `play` APK; libmobi (LGPL-3.0, compatible if dynamically linked and replaceable, UNVERIFIED). Any
     third-party GPL *code* linked into the `play` APK together with ML Kit still makes the `play` flavor not
     distributable as planned; the lexicon above is the only GPL item accepted for `play`, and only as separate data.
   * Apache-2.0, MIT, BSD, MPL-2.0 libraries (Tesseract4Android, Tesseract, Leptonica, PDFium, PdfiumAndroid, ONNX
     Runtime, PP-OCR weights, Kotlin libraries) are fine in both flavors; they only need attribution.
4. **Google's terms still apply on their own.** The permission handles *our* licence; ML Kit's terms (no reverse
   engineering of models, data collection disclosure, Play policies) are separate obligations.
5. **F-Droid.** The `free` flavor must not contain or download any of the Google ML Kit Libraries; F-Droid will build
   it from source. The permission text may stay in LICENSE (it is harmless when unused); F-Droid's view on a LICENSE
   with an exception for non-free libraries is UNVERIFIED.
6. **GPL-3.0-or-later is the working assumption**, not a final decision (task brief). If the project ever chose
   GPL-2.0-only, Apache-2.0 libraries would become incompatible and this text would have to be rewritten.
