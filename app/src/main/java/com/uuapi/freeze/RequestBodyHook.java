package com.uuapi.freeze;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Rewrites the app's own version inside JSON <em>request bodies</em>, the outbound counterpart of
 * {@link ResponseBodyHook}.
 *
 * <p>{@link RequestVersionHook} can only reach headers and URL parameters. A growing share of apps
 * post the version in the body instead - {@code {"versionCode":1200,"channel":"beta"}} or
 * {@code version=1.2.0} as a form field - and those requests told the server the real version, so
 * the server answered "update available" no matter what the headers said.
 *
 * <p>Three entry points are covered: the {@code RequestBody.create(MediaType, String)} factory (JSON
 * text, and OkHttp 4's {@code String.toRequestBody()}), {@code FormBody.Builder.add} (urlencoded
 * forms) and {@code MultipartBody.Builder.addFormDataPart} (multipart forms). All three carry the
 * value as a plain string, so they share one conservative rule.
 *
 * <p>Only the installed version is raised, never an arbitrary number, so a body field such as
 * {@code {"version":2}} that means an API revision keeps its meaning. See {@link JsonClamp#raise}.
 */
final class RequestBodyHook {

    /** Bodies larger than this are left alone; a version-carrying request is far smaller. */
    private static final int MAX_BODY_CHARS = 64 * 1024;

    private final XposedInterface xposed;
    private final Target target;

    private final Set<String> logged = ConcurrentHashMap.newKeySet();

    RequestBodyHook(XposedInterface xposed, Target target) {
        this.xposed = xposed;
        this.target = target;
    }

    void install() {
        Class<?> body = Reflect.findClass(target.classLoader, "okhttp3.RequestBody");
        if (body == null) {
            Logs.info(xposed, "request body rewrite inactive: okhttp3 is not part of this package");
            LayerStatus.skipped(LayerStatus.BODY);
            return;
        }
        int hooked = hookStringFactory(body);
        hooked += hookFormField();
        hooked += hookMultipartField();
        if (hooked > 0) {
            Logs.info(xposed, "request body rewrite ready (" + hooked + " entry points)");
            LayerStatus.ready(LayerStatus.BODY);
        } else {
            Logs.warn(xposed, "request body rewrite unavailable: RequestBody has no known factory");
            LayerStatus.failed(LayerStatus.BODY);
        }
    }

    /**
     * {@code FormBody} is how OkHttp 3 posts {@code application/x-www-form-urlencoded} data, and a
     * growing number of update checks send {@code version=1.2.0} as a form field instead of a header
     * or JSON key. The builder receives the raw value, so the same conservative rule as the header
     * layer applies: only a value that is exactly the installed version is raised.
     */
    private int hookFormField() {
        Class<?> builder = Reflect.findClass(target.classLoader, "okhttp3.FormBody$Builder");
        if (builder == null) {
            return 0;
        }
        Method add = Reflect.findPublicMethod(builder, "add", String.class, String.class);
        return hookField(builder, add, "form");
    }

    /** {@code addFormDataPart(name, value)} carries the same raw value for multipart uploads. */
    private int hookMultipartField() {
        Class<?> builder = Reflect.findClass(target.classLoader, "okhttp3.MultipartBody$Builder");
        if (builder == null) {
            return 0;
        }
        Method add = Reflect.findPublicMethod(builder, "addFormDataPart", String.class, String.class);
        return hookField(builder, add, "multipart");
    }

    private int hookField(Class<?> owner, Method method, String label) {
        if (method == null) {
            return 0;
        }
        try {
            xposed.hook(method).intercept(chain -> {
                Object name = chain.getArg(0);
                Object value = chain.getArg(1);
                if (!(name instanceof String) || !(value instanceof String)
                        || !Config.REQUEST_BODY_REWRITE) {
                    return chain.proceed();
                }
                String replaced = rewriteField((String) name, (String) value);
                if (replaced == null) {
                    return chain.proceed();
                }
                logField(label, (String) name, (String) value, replaced);
                LayerStatus.hit(LayerStatus.BODY);
                return chain.proceed(new Object[]{name, replaced});
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook " + owner.getSimpleName() + "." + method.getName(), throwable);
            return 0;
        }
    }

    /**
     * @return the replacement value, or {@code null} when the field must stay as it is
     */
    private String rewriteField(String name, String value) {
        return RewriteRules.rewriteRequest(
                name,
                value,
                target.versionName(),
                target.versionCode(),
                Config.SPOOF_VERSION_NAME,
                String.valueOf(target.spoofedVersionCode()));
    }

    private void logField(String label, String name, String from, String to) {
        String message = "request body " + label + " field " + name + ": " + from + " -> " + to;
        if (logged.size() < 8 && logged.add(label + ':' + name)) {
            Logs.info(xposed, message);
        } else {
            Logs.debug(xposed, message);
        }
    }

    /**
     * OkHttp 3 and 4 both expose {@code create(MediaType, String)}; OkHttp 4 additionally has the
     * {@code String.toRequestBody()} extension, which routes through the same factory.
     */
    private int hookStringFactory(Class<?> body) {
        Method method = Reflect.findPublicMethod(body, "create", Object.class, String.class);
        if (method == null) {
            // OkHttp 3 declares the first parameter as okhttp3.MediaType, OkHttp 4 as Object.
            method = findCreateWithMediaType(body);
        }
        if (method == null) {
            return 0;
        }
        Method factory = method;
        try {
            xposed.hook(factory).intercept(chain -> {
                Object text = chain.getArg(1);
                if (!(text instanceof String) || !Config.REQUEST_BODY_REWRITE) {
                    return chain.proceed();
                }
                String original = (String) text;
                String raised = raise(original);
                if (raised == original) {
                    return chain.proceed();
                }
                Object[] args = chain.getArgs().toArray();
                args[1] = raised;
                return chain.proceed(args);
            });
            return 1;
        } catch (Throwable throwable) {
            Logs.warn(xposed, "cannot hook RequestBody.create", throwable);
            return 0;
        }
    }

    private Method findCreateWithMediaType(Class<?> body) {
        for (Method method : body.getMethods()) {
            if (!"create".equals(method.getName())) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length == 2 && parameters[1] == String.class
                    && "okhttp3.MediaType".equals(parameters[0].getName())) {
                return method;
            }
        }
        return null;
    }

    private String raise(String text) {
        if (text.isEmpty() || text.length() > MAX_BODY_CHARS) {
            return text;
        }
        String raised = JsonClamp.raise(
                text,
                target.versionCode(),
                target.versionName(),
                String.valueOf(target.spoofedVersionCode()),
                Config.SPOOF_VERSION_NAME);
        if (raised == null || raised == text) {
            return text;
        }
        LayerStatus.hit(LayerStatus.BODY);
        if (logged.size() < 8 && logged.add("body")) {
            Logs.info(xposed, "request body version raised");
        } else {
            Logs.debug(xposed, "request body version raised");
        }
        return raised;
    }
}
