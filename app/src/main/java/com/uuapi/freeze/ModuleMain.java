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
        Target target = new Target(packageName);
        Logs.info(this, "preparing " + packageName);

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
        }

        if (Config.JSON_CLAMP) {
            try {
                new JsonVersionHook(this, target).install();
            } catch (Throwable throwable) {
                Logs.warn(this, "json clamp installation failed", throwable);
            }
        }
    }
}
