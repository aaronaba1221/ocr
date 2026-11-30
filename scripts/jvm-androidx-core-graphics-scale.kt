// Minimal stub of androidx.core.graphics.Bitmap.scale for scripts/run-jvm-tests.sh
// when a real core-ktx jar is not on the class path. Signature matches
// androidx.core:core-ktx (filter defaults to true). Gradle builds use the AAR.
package androidx.core.graphics

import android.graphics.Bitmap

fun Bitmap.scale(width: Int, height: Int, filter: Boolean = true): Bitmap =
    Bitmap.createScaledBitmap(this, width, height, filter)
