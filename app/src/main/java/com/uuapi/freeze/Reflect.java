package com.uuapi.freeze;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Small reflection helpers. Every lookup is optional: a missing class or member is normal on some
 * Android versions and must not abort the whole hook installation.
 *
 * <p>Classes are always resolved through the <em>hooked package's</em> class loader. The module's
 * own loader only sees the boot class path, so {@code Class.forName("okhttp3.Request$Builder")}
 * called from module code finds nothing even when the app ships OkHttp - and a class resolved
 * through a different loader would not be the same {@link Class} instance the app uses, which
 * makes {@code hook()} fail silently.
 */
final class Reflect {

    private Reflect() {
    }

    /**
     * @param loader class loader of the hooked package ({@code PackageReadyParam#getClassLoader()}),
     *               or {@code null} for boot class path only lookups
     */
    static Class<?> findClass(ClassLoader loader, String name) {
        try {
            // initialize = false: loading a class early must not run the app's static initializers.
            return Class.forName(name, false, loader);
        } catch (Throwable throwable) {
            return null;
        }
    }

    static Method findMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
        try {
            return owner.getDeclaredMethod(name, parameterTypes);
        } catch (Throwable throwable) {
            return null;
        }
    }

    /**
     * Like {@link #findMethod} but also searches superclasses, which is what framework classes need:
     * {@code Activity} inherits several {@code startActivity*} overloads from {@code ContextWrapper}.
     */
    static Method findPublicMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
        try {
            return owner.getMethod(name, parameterTypes);
        } catch (Throwable throwable) {
            return findMethod(owner, name, parameterTypes);
        }
    }

    static void setLongField(Object target, String fieldName, long value) {
        try {
            Field field = target.getClass().getField(fieldName);
            field.setLong(target, value);
        } catch (Throwable ignored) {
            // field does not exist on this API level
        }
    }
}
