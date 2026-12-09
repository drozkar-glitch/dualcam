-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable,RuntimeVisibleAnnotations,AnnotationDefault
-renamesourcefileattribute SourceFile
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep,includedescriptorclasses class cz.**$$serializer { *; }
-keepclassmembers class cz.** {
    *** Companion;
}
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**
-dontwarn com.google.android.gms.**
-dontwarn sun.misc.**
-dontwarn java.lang.invoke.**
