package com.uuapi.freeze;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * Module entry point. The framework instantiates this class for every scoped process and calls
 * {@link #onPackageReady(PackageReadyParam)} before the app's own code starts running.
 */
public class ModuleMain extends XposedModule {

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        Logs.info(this, "module loaded in " + param.getProcessName()
                + " (framework " + getFrameworkName() + " API " + getApiVersion() + ")");
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        String packageName = param.getPackageName();
        // The loader of the hooked package: the only one that can see the app's own libraries
        // (OkHttp, Gson, fastjson) and return the very Class instances the app will use.
        Target target = new Target(packageName, param.getClassLoader());
        // From here on, every INFO line is also forwarded to the module app's status screen.
        Logs.bindPackage(packageName);

        // Load the user's switches before deciding which layers to install; the compile-time
        // defaults stay in place if the module app cannot be reached.
        ConfigReader.refresh();
        ConfigReader.start();

        Logs.info(this, "preparing " + packageName);

        // Before any hook exists, so the values are genuine and available to every layer below.
        if (VersionProbe.probe(target, sourceDir(param))) {
            Logs.info(this, "installed version is " + target.versionCode() + " (" + target.versionName() + ")");
        } else {
            Logs.warn(this, "installed version unknown: the version-based layers (request, response,"
                    + " JSON) cannot decide what counts as newer until PackageManager is queried");
        }

        try {
            new PackageManagerHook(this, target).install();
        } catch (Throwable throwable) {
            Logs.warn(this, "version spoof installation failed", throwable);
        }

        if (Config.REQUEST_REWRITE) {
            try {
                new RequestVersionHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "request version rewrite installation failed", throwable);
            }
            try {
                new HttpUrlConnectionHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "http url connection rewrite installation failed", throwable);
            }
        }

        if (Config.REQUEST_BODY_REWRITE) {
            try {
                new RequestBodyHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "request body rewrite installation failed", throwable);
            }
        }

        if (Config.JSON_CLAMP) {
            try {
                new JsonVersionHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "json clamp installation failed", throwable);
            }
        }

        if (Config.RESPONSE_CLAMP) {
            try {
                new ResponseBodyHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "response clamp installation failed", throwable);
            }
        }
        if (Config.BLOCK_STORE_JUMPS) {
            try {
                new MarketJumpHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "store jump blocking installation failed", throwable);
            }
        }
    }

    /**
     * The base APK path, which lets {@link VersionProbe} read the true version straight from the
     * archive instead of through the package database this module spoofs.
     */
    private static String sourceDir(PackageReadyParam param) {
        try {
            return param.getApplicationInfo().sourceDir;
        } catch (Throwable throwable) {
            return null;
        }
    }
}
