# Keep the module entry class so the framework can instantiate it, and keep the
# java_init.list entry in sync if R8 ever renames the class.
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
