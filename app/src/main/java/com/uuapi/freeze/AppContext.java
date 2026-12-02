package com.uuapi.freeze;

import android.content.Context;

import java.lang.reflect.Method;

/**
 * Best-effort access to a {@link Context} from inside a hooked process, before the app's own code
 * has run.
 *
 * <p>Both accessors are hidden framework internals, so every call is defensive: a ROM that blocks
 * them simply yields {@code null} and the caller degrades instead of crashing the app it is hooked
 * into.
 */
final class AppContext {

    private AppContext() {
    }

    /**
     * The application instance, once it exists. Preferred for anything that talks to another app
     * (it carries the caller's identity), and {@code null} during early startup.
     */
    static Context application() {
        try {
            Class<?> appGlobals = Class.forName("android.app.AppGlobals");
            Method getInitialApplication = appGlobals.getDeclaredMethod("getInitialApplication");
            getInitialApplication.setAccessible(true);
            Object application = getInitialApplication.invoke(null);
            return application instanceof Context ? (Context) application : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    /**
     * The system context, which exists in every process - including the ones where the
     * {@code Application} has not been created yet, which is the case when
     * {@code onPackageReady} runs.
     */
    static Context system() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method current = activityThread.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) {
                return null;
            }
            Method getSystemContext = activityThread.getDeclaredMethod("getSystemContext");
            getSystemContext.setAccessible(true);
            Object context = getSystemContext.invoke(thread);
            return context instanceof Context ? (Context) context : null;
        } catch (Throwable throwable) {
            return null;
        }
    }

    /** Whichever context is available, preferring the application. */
    static Context any() {
        Context application = application();
        return application != null ? application : system();
    }
}
