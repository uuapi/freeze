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
 * post a JSON body instead - {@code {"versionCode":1200,"channel":"beta"}} - and those requests told
 * the server the real version, so the server answered "update available" no matter what the headers
 * said.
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
        if (hooked > 0) {
            Logs.info(xposed, "request body rewrite ready");
            LayerStatus.ready(LayerStatus.BODY);
        } else {
            Logs.warn(xposed, "request body rewrite unavailable: RequestBody has no known factory");
            LayerStatus.failed(LayerStatus.BODY);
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
