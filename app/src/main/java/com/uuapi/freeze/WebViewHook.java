package com.uuapi.freeze;

import android.webkit.WebView;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/**
 * Extends the request layer to the URL a WebView is pointed at.
 *
 * <p>Some apps do not run their update check through their own HTTP client at all: they open an H5
 * page and let it decide, and that page is told the client version in the URL
 * ({@code https://host/update?version=1.2.0}) or in the extra headers passed to {@code loadUrl}.
 * Those two strings are the last thing the app hands over before the WebView takes control, so they
 * are the only place the version can still be raised without injecting scripts into a page this
 * module cannot see.
 *
 * <p>Nothing else about the page is touched: no JavaScript is injected, no resource is intercepted,
 * and the URL keeps its scheme, host, path and fragment byte for byte. See
 * {@link RewriteRules#rewriteUrlQuery} for the conservative value rule.
 */
final class WebViewHook {

    private final XposedInterface xposed;
    private final Target target;
    private boolean logged;

    WebViewHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        Class<?> webView = Reflect.findClass(target.classLoader, "android.webkit.WebView");
        if (webView == null) {
            Logs.info(xposed, "webview url rewrite inactive: WebView is not part of this package");
            return;
        }
        int hooked = hookLoadUrl(webView) + hookLoadUrlWithHeaders(webView);
        if (hooked > 0) {
            Logs.info(xposed, "webview url rewrite ready (" + hooked + " methods)");
            LayerStatus.ready(LayerStatus.REQUEST);
        } else {
            Logs.warn(xposed, "webview url rewrite unavailable: WebView.loadUrl not found");
        }
    }

    private int hookLoadUrl(Class<?> webView) {
        Method method = Reflect.findPublicMethod(webView, "loadUrl", String.class);
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object url = chain.getArg(0);
                if (!(url instanceof String) || !Config.REQUEST_REWRITE) {
                    return chain.proceed();
                }
                String replaced = rewrite((String) url);
                if (replaced == null) {
                    return chain.proceed();
                }
                logOnce(replaced);
                return chain.proceed(new Object[]{replaced});
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook WebView.loadUrl", throwable);
            return 0;
        }
    }

    /**
     * {@code loadUrl(url, additionalHttpHeaders)} carries the version in a header map instead of the
     * query string. The map is replaced only when at least one header is actually rewritten, and only
     * when every entry is a plain string - an unexpected map is left untouched.
     */
    private int hookLoadUrlWithHeaders(Class<?> webView) {
        Method method = Reflect.findPublicMethod(webView, "loadUrl", String.class, Map.class);
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object url = chain.getArg(0);
                Object headers = chain.getArg(1);
                if (!(url instanceof String) || !(headers instanceof Map) || !Config.REQUEST_REWRITE) {
                    return chain.proceed();
                }
                String replacedUrl = rewrite((String) url);
                Map<String, String> replacedHeaders = rewriteHeaders((Map<?, ?>) headers);
                if (replacedUrl == null && replacedHeaders == null) {
                    return chain.proceed();
                }
                if (replacedUrl != null) {
                    logOnce(replacedUrl);
                }
                return chain.proceed(new Object[]{
                        replacedUrl != null ? replacedUrl : url,
                        replacedHeaders != null ? replacedHeaders : headers});
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook WebView.loadUrl(url, headers)", throwable);
            return 0;
        }
    }

    /** @return a copy with rewritten values, or {@code null} when nothing changed */
    private Map<String, String> rewriteHeaders(Map<?, ?> headers) {
        Map<String, String> copy = new LinkedHashMap<>();
        boolean changed = false;
        try {
            for (Map.Entry<?, ?> entry : headers.entrySet()) {
                Object name = entry.getKey();
                Object value = entry.getValue();
                if (!(name instanceof String) || !(value instanceof String)) {
                    // Not the shape loadUrl documents; leave the whole map alone.
                    return null;
                }
                String replaced = rewrite((String) name, (String) value);
                if (replaced != null) {
                    copy.put((String) name, replaced);
                    changed = true;
                } else {
                    copy.put((String) name, (String) value);
                }
            }
        } catch (Throwable throwable) {
            return null;
        }
        return changed ? copy : null;
    }

    private String rewrite(String url) {
        return RewriteRules.rewriteUrlQuery(
                url,
                target.versionName(),
                target.versionCode(),
                Config.SPOOF_VERSION_NAME,
                String.valueOf(target.spoofedVersionCode()));
    }

    private String rewrite(String name, String value) {
        return RewriteRules.rewriteHeader(
                name,
                value,
                target.versionName(),
                target.versionCode(),
                Config.SPOOF_VERSION_NAME,
                String.valueOf(target.spoofedVersionCode()));
    }

    private void logOnce(String url) {
        LayerStatus.hit(LayerStatus.REQUEST);
        if (!logged) {
            logged = true;
            Logs.info(xposed, "webview url version rewritten");
        } else {
            Logs.debug(xposed, "webview url version rewritten: " + url);
        }
    }
}
