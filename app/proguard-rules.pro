# Add project specific ProGuard rules here.
# Keep @JavascriptInterface methods exposed to the Tuition Routine WebView.
-keepattributes JavascriptInterface
-keepclassmembers class com.example.WebAppBridge {
    @android.webkit.JavascriptInterface <methods>;
}
