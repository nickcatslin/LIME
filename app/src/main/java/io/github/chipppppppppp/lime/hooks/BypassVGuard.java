package io.github.chipppppppppp.lime.hooks;

import android.app.Activity;
import android.os.Bundle;

import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.chipppppppppp.lime.LimeOptions;

/**
 * Lets LINE Pay keep working while root / an unlocked bootloader is present: LINE Pay asks the
 * V-Key (VGuard) engine for a device security status, gets the "device is not secure" bit back
 * (status 0x01000020 instead of 0x01000000) and either shows VGuardDetectionActivity or blocks the
 * pay flow. The verdict is produced inside the V-Key engine, in a process of its own (VosService),
 * and the RASP also inspects its own native library, so neither the Java-side flags nor Magisk alone
 * change it. This hook therefore works on the LINE Pay wrapper around the engine instead: it rewrites
 * the int status back to the "secure" value, drops the detection screen and reports the detections.
 *
 * What the hooks can and cannot change is worth keeping straight, because the log tells them apart:
 * the 26.20.0 status getter returns a VGSecurityStatus enum that is passed through unchanged, the
 * Block verdict comes from the tamper policy rather than from the status, and finishing the detection
 * activity only keeps the screen off. So "LINE Pay no longer blocks" is a claim about the app, not
 * something these hooks produce, and the log is limited to what they can confirm -- the detections
 * and the verdict the wrapper received.
 *
 * Every class it looks for is obfuscated by the LINE Pay build, so each one is resolved on its own
 * and a missing one only logs.
 */
public class BypassVGuard implements IHook {
    // Up to LINE Pay 26.19 the engine reported its verdict as an int: bit 0x20 was the "not secure"
    // bit and bit 0x01000000 (VKeyStatus.SAFE) was what a rooted-but-otherwise-pristine device
    // reported. Kept for the LINE Pay versions that still return an int; from 26.20.0 on the same
    // verdict is the VGSecurityStatus enum (UNDETERMINED / SAFE / UNSAFE), which carries no bits, so
    // the rewrite does not apply there and only the enum name is logged.
    private static final int NOT_SECURE_BIT = 0x20;

    @Override
    public void hook(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws Throwable {
        if (!limeOptions.bypassVGuard.checked) return;

        hookSecurityStatus(loadPackageParam);
        hookDetectionActivity(loadPackageParam);
        hookVerdictLog(limeOptions, loadPackageParam);
    }

    // The "device is not secure" screen is a dedicated activity, so letting it finish right after
    // onCreate removes the symptom without touching the verdict.
    private void hookDetectionActivity(XC_LoadPackage.LoadPackageParam loadPackageParam) throws ClassNotFoundException {
        Class<?> activityClass = loadPackageParam.classLoader.loadClass(Constants.VGUARD_DETECTION_ACTIVITY);
        XposedHelpers.findAndHookMethod(activityClass, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                ((Activity) param.thisObject).finish();
            }
        });
        log("hooked " + Constants.VGUARD_DETECTION_ACTIVITY + "#onCreate");
    }

    // The actual verdict: every call that asks the engine for the status has the "not secure" bit
    // cleared. Only the int statuses are rewritten; an enum is left alone and logged as it is.
    private void hookSecurityStatus(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        int hooked = 0;
        for (Constants.HookTarget target : Constants.VGUARD_STATUS_GETTERS) {
            try {
                Class<?> statusClass = loadPackageParam.classLoader.loadClass(target.className);
                Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(statusClass, target.methodName, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object result = param.getResult();
                        if (result instanceof Integer && ((Integer) result).intValue() != 0) {
                            int status = ((Integer) result).intValue();
                            param.setResult(status & ~NOT_SECURE_BIT);
                            log(target.methodName + ": 0x" + Integer.toHexString(status) +
                                    " -> 0x" + Integer.toHexString((Integer) param.getResult()));
                        } else {
                            log(target.methodName + " returned " + describe(result));
                        }
                    }
                });
                // hookAllMethods silently no-ops when the class exists but no longer declares the
                // method, so an empty result has to be reported as the failure it is.
                if (unhooks.isEmpty())
                    log("hooked nothing: " + target.className + "#" + target.methodName +
                            " is not declared (LINE Pay renamed it?)");
                else {
                    hooked += unhooks.size();
                    log("hooked " + unhooks.size() + " " + target.className + "#" + target.methodName);
                }
            } catch (Throwable t) {
                log(target.className + "#" + target.methodName + " not found: " + t);
            }
        }
        if (hooked == 0)
            log("no status getter hooked: the V-Key verdict cannot be rewritten");
    }

    // Observation only: the wrapper sends the detections, one record per detection, and then the
    // verdict, to the logger it holds (see Constants.VGUARD_VERDICT_LOGGER). Reading the records at
    // that boundary keeps the summary alive across LINE updates -- the method that builds them only
    // returns the Block / Init / Warning verdict object, so hooking it cannot yield the text.
    private void hookVerdictLog(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws ClassNotFoundException {
        Class<?> loggerClass = loadPackageParam.classLoader.loadClass(Constants.VGUARD_VERDICT_LOGGER.className);
        Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(loggerClass, Constants.VGUARD_VERDICT_LOGGER.methodName, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                // The sink also carries whatever the rest of the module logs, and it is one call per
                // record, so only the records of the V-Key logger are summarised.
                if (param.args.length == 2
                        && Constants.VGUARD_VERDICT_TAG.equals(param.args[0])
                        && param.args[1] instanceof String) {
                    String summary = VGuardVerdictLog.summarizeIfEnabled((String) param.args[1], limeOptions.bypassVGuardDetail.checked);
                    if (!summary.isEmpty()) log(summary);
                }
            }
        });
        if (unhooks.isEmpty())
            // The sink is a reflection wrapper around an obfuscated method, so it disappears without
            // a trace when LINE renames it; the hook has to say so instead of going quiet.
            log("hooked nothing: " + Constants.VGUARD_VERDICT_LOGGER.className + "#" + Constants.VGUARD_VERDICT_LOGGER.methodName +
                    " is not declared (LINE Pay renamed the logger?)");
        else
            log("hooked " + unhooks.size() + " " + Constants.VGUARD_VERDICT_LOGGER.className + "#" +
                    Constants.VGUARD_VERDICT_LOGGER.methodName + " to log the verdict");
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        return value.getClass().getSimpleName() + " " + value;
    }

    private static void log(String message) {
        XposedBridge.log("LIME/BypassVGuard: " + message);
    }
}
