# ProGuard / R8 rules for Bible Notes

# Keep kotlinx.serialization runtime and generated serializers intact
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class it.lgdb.biblenotes.model.**$$serializer { *; }
-keepclassmembers class it.lgdb.biblenotes.model.** {
    *** Companion;
}
-keep class it.lgdb.biblenotes.model.** { *; }

-keep,includedescriptorclasses class it.lgdb.biblenotes.domain.BackupPayload$$serializer { *; }
-keepclassmembers class it.lgdb.biblenotes.domain.BackupPayload {
    *** Companion;
}
-keep class it.lgdb.biblenotes.domain.BackupPayload { *; }

# Keep Home Screen widget provider invoked via AppWidgetManager / manifest
-keep public class it.lgdb.biblenotes.widget.PinnedNotesWidgetProvider { *; }
