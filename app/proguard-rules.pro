# PJ Browser ProGuard rules (add keep rules here if you enable minification)

# release build (R8): optional media3 / okhttp backends are not always present
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn io.antmedia.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
# settings screens are created from XML by name
-keep class com.pj.browser.** extends androidx.preference.PreferenceFragmentCompat { *; }
