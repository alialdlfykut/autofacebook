-keepattributes Signature, InnerClasses, EnclosingMethod
-keep class com.autofb.app.core.api.** { *; }
-keep class com.autofb.app.core.storage.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn org.json.**
