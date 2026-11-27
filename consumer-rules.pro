# :ocr consumer rules. The ML Kit script artifacts that are not selected via ocr.mlkit.scripts are compileOnly, so R8 sees
# references to classes that are absent from the final APK. They are only touched when the matching script is enabled.
-dontwarn com.google.mlkit.vision.text.chinese.**
-dontwarn com.google.mlkit.vision.text.devanagari.**
-dontwarn com.google.mlkit.vision.text.japanese.**
-dontwarn com.google.mlkit.vision.text.korean.**
# Tesseract4Android (built from source, :tesseract4android) is a JNI library: native code looks up Java classes, fields
# (e.g. mNativeData) and methods by name. The upstream AAR ships no consumer rules, so keep them here (precaution; R8 renaming
# would break JNI lookups at runtime). Not tested on a device with minifyEnabled (UNVERIFIED).
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
# Persisted OCR pages (schema version in OcrSchema) are read back with kotlinx.serialization; keep the generated serializers.
-keepclassmembers class app.ebook.ocr.** { *** Companion; }
-keepclasseswithmembers class app.ebook.ocr.** { kotlinx.serialization.KSerializer serializer(...); }
