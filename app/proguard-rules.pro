# The source is public: keep names, so problem reports stay readable. Only unused code is removed.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Libraries that look classes up by name
-keep class com.tom_roush.** { *; }
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class * extends java.security.KeyStoreSpi { *; }

-dontwarn com.gemalto.jp2.**
-dontwarn javax.naming.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
