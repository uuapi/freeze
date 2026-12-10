package com.uuapi.freeze;

import android.content.Intent;
import android.os.Bundle;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

/**
 * Blocks the "jump to my store page" flavour of forced update.
 *
 * <p>A large share of forced updates never compare versions locally: they simply launch
 * {@code market://details?id=<own package>} and the user is pushed to the store. Those jumps are
 * invisible to the version, request and JSON layers, so the intent is dropped here instead.
 *
 * <p>Silently doing nothing is deliberate: the caller treats the jump as started, the dialog can
 * close, and no exception propagates into the app's update flow. Only intents that resolve to this
 * app's <em>own</em> store page are dropped - see {@link RewriteRules#isOwnStoreJump}.
 */
final class MarketJumpHook {

    private final XposedInterface xposed;
    private final Target target;

    private boolean logged;

    MarketJumpHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        ClassLoader loader = target.classLoader;
        int hooked = 0;
        // Activity covers the common case; ContextWrapper covers Application / Service contexts,
        // such as an update check that runs in a background service. Both the plain and the
        // Bundle (options) overloads are needed: startActivity(intent, options) does not route
        // through startActivity(intent).
        hooked += hook(loader, "android.app.Activity", "startActivity", Intent.class);
        hooked += hook(loader, "android.app.Activity", "startActivity", Intent.class, Bundle.class);
        hooked += hook(loader, "android.app.Activity", "startActivityForResult", Intent.class, int.class);
        hooked += hook(loader, "android.app.Activity", "startActivityForResult",
                Intent.class, int.class, Bundle.class);
        hooked += hook(loader, "android.content.ContextWrapper", "startActivity", Intent.class);
        hooked += hook(loader, "android.content.ContextWrapper", "startActivity",
                Intent.class, Bundle.class);
        hooked += hook(loader, "android.content.ContextWrapper", "startActivityForResult",
                Intent.class, int.class);
        hooked += hook(loader, "android.content.ContextWrapper", "startActivityForResult",
                Intent.class, int.class, Bundle.class);

        if (hooked > 0) {
            Logs.info(xposed, "store jump blocking ready (" + hooked + " methods)");
            LayerStatus.ready(LayerStatus.JUMP);
        } else {
            Logs.warn(xposed, "store jump blocking unavailable, forced update jumps are not blocked");
            LayerStatus.failed(LayerStatus.JUMP);
        }
    }

    private int hook(ClassLoader loader, String className, String methodName, Class<?>... signature) {
        Class<?> owner = Reflect.findClass(loader, className);
        if (owner == null) {
            return 0;
        }
        Method method = Reflect.findPublicMethod(owner, methodName, signature);
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                if (isBlocked(chain.getArg(0))) {
                    return null;
                }
                return chain.proceed();
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + className + "." + methodName, throwable);
            return 0;
        }
    }

    private boolean isBlocked(Object argument) {
        if (!(argument instanceof Intent) || !Config.BLOCK_STORE_JUMPS) {
            return false;
        }
        Intent intent = (Intent) argument;
        String action = intent.getAction();
        String data = intent.getData() == null ? null : intent.getData().toString();
        if (!RewriteRules.isOwnStoreJump(action, data, target.packageName)) {
            return false;
        }
        LayerStatus.hit(LayerStatus.JUMP);
        if (!logged) {
            logged = true;
            Logs.info(xposed, "blocked forced update jump: " + data);
        } else {
            Logs.debug(xposed, "blocked forced update jump: " + data);
        }
        return true;
    }
}
