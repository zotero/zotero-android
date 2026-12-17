# R8 rules for release builds (shrinking + optimization + obfuscation).
# The project is open source, so these rules are deliberately permissive: app
# code keeps its names, and libraries (the large majority of classes) get obfuscated.

# Keep line numbers in stack traces (mapping.txt is uploaded to Crashlytics / Play).
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# App class names are part of the runtime behavior: SealedClassTypeAdapter writes
# sealed subclass names into JSON (including data persisted on disk) and reads them
# back through kotlin-reflect. Do not allow them to be renamed.
-keepnames class org.zotero.android.** { *; }
-keep class kotlin.Metadata { *; }

# Gson maps JSON <-> model classes through reflection, also for classes without
# @SerializedName and for classes that are never instantiated from code.
-keepclassmembers class org.zotero.android.** {
    <fields>;
    <init>(...);
}
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
# Gson TypeToken subclasses need their generic signature.
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

# Enums are (de)serialized by name.
-keepclassmembers enum org.zotero.android.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# EventBus finds subscriber methods through reflection.
-keepattributes RuntimeVisibleAnnotations
-keepclassmembers class * {
    @org.greenrobot.eventbus.Subscribe <methods>;
}
-keep enum org.greenrobot.eventbus.ThreadMode { *; }

# Realm looks up its own internals by name (renaming them crashes the app in
# Application.onCreate), and it uses JNI, so keep the whole library.
-keep class io.realm.** { *; }
-keep class io.realm.annotations.RealmModule
-keep @io.realm.annotations.RealmModule class *
-keep class * extends io.realm.RealmObject { *; }
-keep class * implements io.realm.RealmModel { *; }
-keep class io.realm.internal.Keep
-keep @io.realm.internal.Keep class * { *; }
-dontwarn javax.**
-dontwarn io.realm.**

# Firebase / ML Kit component registrars are instantiated reflectively through
# their no-arg constructors (listed in the manifest), so those must survive.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# Parcelable CREATOR fields (kotlin-parcelize).
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Warnings from optional dependencies.
-dontwarn org.slf4j.**
-dontwarn org.joda.convert.**