# The gomobile bindings (com.bringyour.sdk) are called through JNI by name: keep them intact.
-keep class com.bringyour.sdk.** { *; }
-keep class dev.urvpn.tunnel.bridge.** { *; }
# JS bridge methods are looked up by name from JavaScript.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
