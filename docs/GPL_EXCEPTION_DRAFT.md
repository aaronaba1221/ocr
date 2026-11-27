# GPLv3 section 7 additional permission for Google ML Kit (`play` flavor)

> **DRAFT, NEEDS LEGAL REVIEW AND ATTRIBUTION REVIEW.**
> Written by Lens (the `:ocr` agent) on 2026-11-27 (America/New_York). Not legal advice. Not in force until every
> copyright holder has agreed (see section 3) and a lawyer has reviewed it. Placeholders are in [brackets].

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

Open drafting points for the lawyer:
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

> **DRAFT, NEEDS LEGAL REVIEW AND ATTRIBUTION REVIEW.**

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
and is not part of this draft. Attribution review must check Tesseract, Leptonica, libjpeg, libpng, PDFium and its
bundled libraries, tessdata, Kotlin libraries, and ML Kit's own notices in `play`.)

## 3. Caveats (must be resolved before this text is used)

1. **Only copyright holders can grant it.** The FSF FAQ: "Only the copyright holders for the program can legally
   release their software under these terms ... you cannot authorize the exception for [other authors' GPL code]."
   Every person (or their employer) who has contributed copyrightable code must agree, **including past
   contributors**. Code from anyone who does not agree must be rewritten or removed from the `play` build.
2. **Future contributions.** Add one of these to CONTRIBUTING.md (choose one; wording is a draft):
   * *DCO + inbound=outbound with the exception (lighter):*
     "By submitting a contribution you certify the Developer Certificate of Origin 1.1 (https://developercertificate.org/)
     and agree that your contribution is licensed under GPL-3.0-or-later **together with the additional permission for
     the Google ML Kit Libraries in LICENSE**. Add a `Signed-off-by:` line to each commit (`git commit -s`)."
   * *CLA (heavier):* a contributor licence agreement granting the project the right to license contributions under
     GPL-3.0-or-later with the ML Kit additional permission (and to adjust that permission). Needs a legal entity to
     hold it; more friction for contributors.
   The DCO route keeps the permission fixed; changing it later (e.g. adding another Google SDK) would again need every
   contributor's consent.
3. **It cannot cover third-party GPL or AGPL code.** Any GPL/AGPL library written by others stays under its own terms,
   which forbid combining it with proprietary ML Kit. So no third-party GPL/AGPL code may be in the `play` flavor.
   Per-dependency check (details in LICENSES.md section E):
   * **MuPDF, Ghostscript, iText 7 (AGPL):** `free` only at most. MuPDF in `play` only with an Artifex commercial
     licence. Consequence of a flavor-specific PDF engine: **two PDF code paths to test** (MuPDF in `free`, PDFium in
     `play`). Current recommendation (docs/PDF_ENGINE_COMPARISON.md): PdfiumAndroid in both flavors, no MuPDF.
   * **DjVuLibre (GPL-2.0-or-later per libdjvu headers):** compatible with our GPL-3.0-or-later, but **`free` only**
     unless its authors grant the same kind of permission.
   * **Other modules (not checked by Lens, must be checked by their owners):** e.g. Piper TTS (`piper1-gpl`, GPL-3.0) and
     **espeak-ng (GPL-3.0-or-later)** (both licences from general knowledge, UNVERIFIED this session), which Piper, Kokoro and sherpa-onnx voice pipelines commonly use for
     phonemisation; libmobi (LGPL-3.0, compatible if dynamically linked and replaceable, UNVERIFIED). If any GPL TTS
     component is in the `play` APK together with ML Kit, the `play` flavor is not distributable as planned.
   * Apache-2.0, MIT, BSD, MPL-2.0 libraries (Tesseract4Android, Tesseract, Leptonica, PDFium, PdfiumAndroid, ONNX
     Runtime, PP-OCR weights, Kotlin libraries) are fine in both flavors; they only need attribution.
4. **Google's terms still apply on their own.** The permission handles *our* licence; ML Kit's terms (no reverse
   engineering of models, data collection disclosure, Play policies) are separate obligations.
5. **F-Droid.** The `free` flavor must not contain or download any of the Google ML Kit Libraries; F-Droid will build
   it from source. The permission text may stay in LICENSE (it is harmless when unused); F-Droid's view on a LICENSE
   with an exception for non-free libraries is UNVERIFIED.
6. **GPL-3.0-or-later is the working assumption**, not a final decision (task brief). If the project ever chose
   GPL-2.0-only, Apache-2.0 libraries would become incompatible and this text would have to be rewritten.
