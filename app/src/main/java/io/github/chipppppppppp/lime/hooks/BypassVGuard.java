package io.github.chipppppppppp.lime.hooks;

import android.app.Activity;
import android.os.Bundle;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.chipppppppppp.lime.LimeOptions;

/**
 * Lets LINE Pay keep working while root / an unlocked bootloader is present: LINE Pay asks the
 * V-Key (VGuard) engine for a device security status and shows VGuardDetectionActivity when the
 * device is not secure. The verdict is produced inside the V-Key engine, in a process of its own
 * (VosService), and the RASP also inspects its own native library, so neither the Java-side flags
 * nor Magisk alone change it. Measured on LINE Pay 26.20.0, that screen is the only thing the
 * block comes down to: the detection activity reads a verdict computed before the pay flow starts
 * and, once the screen is dismissed, the pay flow runs. This hook therefore only drops that
 * screen and leaves the verdict alone.
 *
 * The class it looks for is not obfuscated, but it moved packages between LINE Pay releases, so
 * it is resolved on its own through the loader and a missing one only logs.
 */
public class BypassVGuard implements IHook {

    @Override
    public void hook(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws Throwable {
        if (!limeOptions.bypassVGuard.checked) return;

        Class<?> activityClass = loadPackageParam.classLoader.loadClass(Constants.VGUARD_DETECTION_ACTIVITY);
        XposedHelpers.findAndHookMethod(activityClass, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                ((Activity) param.thisObject).finish();
            }
        });
        XposedBridge.log("LIME/BypassVGuard: hooked " + Constants.VGUARD_DETECTION_ACTIVITY + "#onCreate");
    }
}
