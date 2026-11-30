package com.uuapi.freeze;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Small reflection helpers. Every lookup is optional: a missing class or member is normal on some
 * Android versions and must not abort the whole hook installation.
 */
final class Reflect {

    private Reflect() {
    }

    static Class<?> findClass(String name) {
        try {
            return Class.forName(name);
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

    static void setLongField(Object target, String fieldName, long value) {
        try {
            Field field = target.getClass().getField(fieldName);
            field.setLong(target, value);
        } catch (Throwable ignored) {
            // field does not exist on this API level
        }
    }
}
