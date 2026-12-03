# kotlinx.serialization: keep generated serializers for the API models.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class io.github.johnfawkes.mediaservarrsync.data.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class io.github.johnfawkes.mediaservarrsync.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# Retrofit interfaces are used via reflection.
-keep,allowobfuscation interface io.github.johnfawkes.mediaservarrsync.data.ServarrApi
# The same for the GitHub release models and API behind Settings → App updates.
-keepclassmembers class io.github.johnfawkes.mediaservarrsync.update.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class io.github.johnfawkes.mediaservarrsync.update.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,allowobfuscation interface io.github.johnfawkes.mediaservarrsync.update.GitHubApi
