# Shizuku / Sui
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.congge.musewrite.priv.IRemoteService { *; }
-keep class com.congge.musewrite.priv.IRemoteService$Stub { *; }
-keepclassmembers class * implements android.os.Parcelable { *; }
-dontwarn org.jetbrains.annotations.**
