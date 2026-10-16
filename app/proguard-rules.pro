# kotlinx.serialization：保留 @Serializable 模型（R8 裁剪 release 包必需）
-keepclassmembers class io.github.aimkiray.meowsync.** {
    @kotlinx.serialization.Serializable <methods>;
    @kotlinx.serialization.SerialName <fields>;
}
-keepclasseswithmembers class io.github.aimkiray.meowsync.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
