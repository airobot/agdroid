# R8 only shrinks (unused Compose icons, AndroidX, Tink parts); names stay readable in stack traces.
-dontobfuscate
# sshlib, Termux and Tink look classes up by name (ciphers, key types, JNI-free emulator callbacks).
-keep class com.trilead.ssh2.** { *; }
-keep class com.termux.** { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.trilead.ssh2.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
# methods the page WebViews call from JavaScript
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
# optional Tink paths agdroid never takes (key downloads, Conscrypt HPKE)
-dontwarn com.google.api.client.http.**
-dontwarn org.conscrypt.**
