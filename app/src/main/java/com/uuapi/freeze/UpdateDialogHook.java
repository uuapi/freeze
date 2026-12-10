package com.uuapi.freeze;

import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

/**
 * The seventh layer: dismisses a forced update dialog that the other six could not prevent.
 *
 * <p>Every earlier layer tries to make the app conclude that it is up to date. That fails in one
 * common case: the server answers "this version is no longer supported" without asking for the
 * client version, so there is no number to raise or clamp - the app simply shows a dialog and
 * refuses to continue. Nothing about the network can help there; the dialog itself has to go.
 *
 * <p>Only <em>forced</em> dialogs are touched. {@link UpdateCopy} decides, and it refuses anything
 * with an escape button ({@code 稍后再说} / {@code Later}), anything that is really release notes,
 * and anything that is not about updating at all. {@code 退出} is deliberately not an escape: it
 * kills the app, which is what the forced flow wants.
 *
 * <p>Dismissal is posted to the main looper rather than executed inside {@code show()}: dismissing a
 * dialog from within its own show call can leave the window in a half-created state and crash the
 * app this module exists to keep usable.
 */
final class UpdateDialogHook {

    /** AlertDialog's button ids; the public constants are hidden, the values are stable. */
    private static final int BUTTON_POSITIVE = -1;
    private static final int BUTTON_NEGATIVE = -2;
    private static final int BUTTON_NEUTRAL = -3;

    /**
     * AlertDialog implementations worth hooking: the framework one and the AppCompat one that most
     * apps actually use (Material's builder creates an AppCompat dialog, so it is covered by that).
     * Custom {@code Dialog}s are not touched - their text lives in an arbitrary layout, so the
     * decision rules would have nothing reliable to read.
     */
    private static final String[] CANDIDATES = {
            "android.app.AlertDialog",
            "androidx.appcompat.app.AlertDialog",
    };

    private final XposedInterface xposed;
    private final Target target;

    /**
     * One handler for every dismissal. The main looper exists by the time the hook is installed, and
     * a dialog is always shown on the main thread, so a single instance is enough and avoids
     * allocating one per dismissed dialog.
     */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private boolean logged;

    UpdateDialogHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        int hooked = 0;
        for (String className : CANDIDATES) {
            hooked += hookShow(className);
        }
        if (hooked > 0) {
            Logs.info(xposed, "update dialog dismissal ready (" + hooked + " methods)");
            LayerStatus.ready(LayerStatus.DIALOG);
        } else {
            Logs.info(xposed, "update dialog dismissal unavailable: no AlertDialog class in this package");
            LayerStatus.skipped(LayerStatus.DIALOG);
        }
    }

    private int hookShow(String className) {
        Class<?> owner = Reflect.findClass(target.classLoader, className);
        if (owner == null) {
            return 0;
        }
        Method show = Reflect.findPublicMethod(owner, "show");
        if (show == null) {
            return 0;
        }
        try {
            xposed.hook(show).intercept(chain -> {
                Object result = chain.proceed();
                if (Config.BLOCK_UPDATE_DIALOGS) {
                    dismissIfForced(chain.getThisObject());
                }
                return result;
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + className + ".show", throwable);
            return 0;
        }
    }

    // ------------------------------------------------------------------ decision

    private void dismissIfForced(Object dialog) {
        if (!(dialog instanceof Dialog)) {
            return;
        }
        Object controller = fieldValue(dialog, "mAlert");
        String title = textOf(controller, "mTitleView");
        String message = textOf(controller, "mMessageView");
        String positive = buttonText(dialog, BUTTON_POSITIVE);
        String negative = buttonText(dialog, BUTTON_NEGATIVE);
        String neutral = buttonText(dialog, BUTTON_NEUTRAL);

        if (!UpdateCopy.isForcedUpdate(title, message, positive, negative, neutral)) {
            return;
        }

        LayerStatus.hit(LayerStatus.DIALOG);
        String description = title != null && !title.isEmpty() ? title
                : message != null && message.length() > 60 ? message.substring(0, 60) : message;
        if (!logged) {
            logged = true;
            Logs.info(xposed, "dismissed forced update dialog: " + description);
        } else {
            Logs.debug(xposed, "dismissed forced update dialog: " + description);
        }

        final Dialog victim = (Dialog) dialog;
        // Posted, not called inline: dismissing inside show() leaves a half-created window.
        mainHandler.post(() -> {
            try {
                victim.dismiss();
            } catch (Throwable ignored) {
                // already gone, or the window was never attached
            }
        });
    }

    // ------------------------------------------------------------------ reflection

    /** Walks the class hierarchy, because AlertController's fields are private on every version. */
    private static Object fieldValue(Object owner, String name) {
        if (owner == null) {
            return null;
        }
        Class<?> type = owner.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (Throwable ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    private static String textOf(Object owner, String fieldName) {
        Object view = fieldValue(owner, fieldName);
        if (!(view instanceof TextView)) {
            return null;
        }
        CharSequence text = ((TextView) view).getText();
        return text == null ? null : text.toString();
    }

    private static String buttonText(Object dialog, int which) {
        try {
            Method getButton = dialog.getClass().getMethod("getButton", int.class);
            Object button = getButton.invoke(dialog, which);
            if (!(button instanceof TextView)) {
                return null;
            }
            CharSequence text = ((TextView) button).getText();
            if (text == null) {
                return null;
            }
            String label = text.toString().trim();
            return label.isEmpty() ? null : label;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
