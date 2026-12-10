package com.uuapi.freeze;

import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * The seventh layer: dismisses a forced update dialog that the other six could not prevent.
 *
 * <p>Every earlier layer tries to make the app conclude that it is up to date. That fails in one
 * common case: the server answers "this version is no longer supported" without asking for the
 * client version, so there is no number to raise or clamp - the app simply shows a dialog and
 * refuses to continue. Nothing about the network can help there; the dialog itself has to go.
 *
 * <p>Two paths, because dialogs come in two flavours:
 * <ul>
 *   <li>{@code AlertDialog} (framework and AppCompat): title, body and the three buttons are read
 *       directly, so {@link UpdateCopy#isForcedUpdate} can tell which text is a button - precise;</li>
 *   <li>a custom {@code Dialog} with its own layout: nothing but a flat list of {@code TextView}
 *       texts can be read, so {@link UpdateCopy#isForcedUpdateFromTexts} applies a stricter rule in
 *       which an escape word anywhere in the dialog vetoes it.</li>
 * </ul>
 *
 * <p>Only <em>forced</em> dialogs are touched: anything offering {@code 稍后再说} / {@code Later} is
 * left to the user, and {@code 退出} does not count as a way out (it kills the app, which is what the
 * forced flow wants).
 *
 * <p>Dismissal is posted to the main looper rather than executed inside {@code show()}: dismissing a
 * dialog from within its own show call can leave the window in a half-created state and crash the
 * app this module exists to keep usable. The custom-dialog path reads the view tree in that same
 * posted frame, because its layout does not exist yet when {@code show()} returns.
 */
final class UpdateDialogHook {

    /** AlertDialog's button ids; the public constants are hidden, the values are stable. */
    private static final int BUTTON_POSITIVE = -1;
    private static final int BUTTON_NEGATIVE = -2;
    private static final int BUTTON_NEUTRAL = -3;

    /**
     * AlertDialog implementations read precisely: the framework one and the AppCompat one that most
     * apps actually use (Material's builder creates an AppCompat dialog, so it is covered by that).
     */
    private static final String[] ALERT_CANDIDATES = {
            "android.app.AlertDialog",
            "androidx.appcompat.app.AlertDialog",
    };

    private static final String DIALOG = "android.app.Dialog";

    /** Bounds for a custom dialog's view walk, so a huge layout cannot turn this into real work. */
    private static final int MAX_TEXTS = 12;
    private static final int MAX_DEPTH = 20;
    private static final int MAX_TEXT_CHARS = 300;

    private final XposedInterface xposed;
    private final Target target;

    /**
     * One handler for every dismissal. The main looper exists by the time the hook is installed, and
     * a dialog is always shown on the main thread, so a single instance is enough and avoids
     * allocating one per dismissed dialog.
     */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** AlertDialog classes, used to keep the generic path from handling the same dialog twice. */
    private final List<Class<?>> alertClasses = new ArrayList<>();

    private boolean logged;

    UpdateDialogHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        int hooked = 0;
        for (String className : ALERT_CANDIDATES) {
            Class<?> owner = Reflect.findClass(target.classLoader, className);
            if (owner == null) {
                continue;
            }
            alertClasses.add(owner);
            hooked += hookShow(owner, true);
        }
        // The generic path catches custom layouts; every app has android.app.Dialog.
        Class<?> dialog = Reflect.findClass(target.classLoader, DIALOG);
        if (dialog != null) {
            hooked += hookShow(dialog, false);
        }

        if (hooked > 0) {
            Logs.info(xposed, "update dialog dismissal ready (" + hooked + " methods)");
            LayerStatus.ready(LayerStatus.DIALOG);
        } else {
            Logs.info(xposed, "update dialog dismissal unavailable: Dialog.show not found");
            LayerStatus.skipped(LayerStatus.DIALOG);
        }
    }

    /**
     * @param alert {@code true} for an AlertDialog class, {@code false} for {@code Dialog} itself
     */
    private int hookShow(Class<?> owner, boolean alert) {
        Method show = Reflect.findPublicMethod(owner, "show");
        if (show == null) {
            return 0;
        }
        try {
            xposed.hook(show).intercept(chain -> {
                Object result = chain.proceed();
                if (!Config.BLOCK_UPDATE_DIALOGS) {
                    return result;
                }
                Object dialog = chain.getThisObject();
                if (!(dialog instanceof Dialog)) {
                    return result;
                }
                if (alert) {
                    dismissIfForced(dialog);
                } else if (!isAlertDialog(dialog)) {
                    // AlertDialog.show() calls super.show(), so skip the ones handled above.
                    inspectLater((Dialog) dialog);
                }
                return result;
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getName() + ".show", throwable);
            return 0;
        }
    }

    private boolean isAlertDialog(Object dialog) {
        for (Class<?> alert : alertClasses) {
            if (alert.isInstance(dialog)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ AlertDialog path

    private void dismissIfForced(Object dialog) {
        Object controller = fieldValue(dialog, "mAlert");
        String title = textOf(controller, "mTitleView");
        String message = textOf(controller, "mMessageView");
        String positive = buttonText(dialog, BUTTON_POSITIVE);
        String negative = buttonText(dialog, BUTTON_NEGATIVE);
        String neutral = buttonText(dialog, BUTTON_NEUTRAL);

        if (!UpdateCopy.isForcedUpdate(title, message, positive, negative, neutral)) {
            return;
        }
        String description = title != null && !title.isEmpty() ? title
                : message != null && message.length() > 60 ? message.substring(0, 60) : message;
        report(description);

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

    // ------------------------------------------------------------------ custom dialog path

    /**
     * A custom dialog's layout only exists once the window is laid out, so its text is collected one
     * frame after {@code show()} returns - and the dialog is dismissed right there, still off the
     * show stack.
     */
    private void inspectLater(Dialog dialog) {
        mainHandler.post(() -> {
            try {
                List<String> texts = collectTexts(dialog);
                if (!UpdateCopy.isForcedUpdateFromTexts(texts)) {
                    return;
                }
                report(describe(texts));
                dialog.dismiss();
            } catch (Throwable ignored) {
                // A dialog we cannot read must be left alone.
            }
        });
    }

    private static String describe(List<String> texts) {
        StringBuilder builder = new StringBuilder();
        for (String text : texts) {
            if (builder.length() > 0) {
                builder.append(" | ");
            }
            builder.append(text);
            if (builder.length() > 80) {
                break;
            }
        }
        return builder.length() > 80 ? builder.substring(0, 80) : builder.toString();
    }

    private static List<String> collectTexts(Dialog dialog) {
        List<String> texts = new ArrayList<>();
        Window window = dialog.getWindow();
        if (window == null) {
            return texts;
        }
        collect(window.peekDecorView(), texts, 0);
        return texts;
    }

    private static void collect(View view, List<String> texts, int depth) {
        if (view == null || depth > MAX_DEPTH || texts.size() >= MAX_TEXTS) {
            return;
        }
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0 && text.length() <= MAX_TEXT_CHARS) {
                texts.add(text.toString());
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int count = group.getChildCount();
            for (int i = 0; i < count; i++) {
                collect(group.getChildAt(i), texts, depth + 1);
            }
        }
    }

    // ------------------------------------------------------------------ shared

    private void report(String description) {
        LayerStatus.hit(LayerStatus.DIALOG);
        if (!logged) {
            logged = true;
            Logs.info(xposed, "dismissed forced update dialog: " + description);
        } else {
            Logs.debug(xposed, "dismissed forced update dialog: " + description);
        }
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
