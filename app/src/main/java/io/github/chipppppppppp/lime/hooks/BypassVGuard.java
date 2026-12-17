package io.github.chipppppppppp.lime.hooks;

import android.app.Activity;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
 * the returned status back to the "secure" value and drops the detection screen.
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

    // LINE Pay builds its verdict log as "[THREAT]-<detection>  [THREAT_CODE]-<code>  [PACKAGE_NAME]-
    // <packages>  [TID]-<id>  [MODEL]-<model>" and follows it with "[THREAT_BLOCK_RESULT]-<result>"
    // (see security/c.java). The package list is as long as the installed app list, so the default
    // log keeps only the verdict, the threat code and the block result; the opt-in detail switch keeps
    // the whole line with the package list masked out.
    private static final String VERDICT_PREFIX = "[THREAT]-";
    private static final String THREAT_CODE_PREFIX = "[THREAT_CODE]-";
    private static final String BLOCK_RESULT_PREFIX = "[THREAT_BLOCK_RESULT]-";
    private static final String PACKAGE_NAME_PREFIX = "[PACKAGE_NAME]-";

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
    // cleared. Only the int statuses are rewritten -- the engine also returns an enum, whose verdict
    // is already safe once VGuardDetectionActivity is gone, so it is left alone and only logged.
    private void hookSecurityStatus(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        int hooked = 0;
        for (Constants.HookTarget target : Constants.VGUARD_STATUS_GETTERS) {
            try {
                Class<?> statusClass = loadPackageParam.classLoader.loadClass(target.className);
                Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(statusClass, target.methodName, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int status = (Integer) result;
                            if ((status & NOT_SECURE_BIT) != 0)
                                param.setResult(status & ~NOT_SECURE_BIT);
                            log(target.methodName + " " + Integer.toHexString(status) + " -> " +
                                    Integer.toHexString((Integer) param.getResult()));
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

    // Observation only: the detection screen formats the verdict in a method whose name is obfuscated,
    // so the text is read from the String arguments of the declared methods it can carry one in. That
    // keeps the anchor alive across LINE updates and names the detection that caused the block.
    private void hookVerdictLog(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws ClassNotFoundException {
        Class<?> activityClass = loadPackageParam.classLoader.loadClass(Constants.VGUARD_DETECTION_ACTIVITY);
        XC_MethodHook callback = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                for (Object arg : param.args)
                    if (arg instanceof String && ((String) arg).startsWith(VERDICT_PREFIX))
                        log(describeThreat(limeOptions, (String) arg));
            }
        };
        int hooked = 0;
        for (Method method : activityClass.getDeclaredMethods()) {
            if (method.isSynthetic() || Modifier.isStatic(method.getModifiers())) continue;
            XposedBridge.hookMethod(method, callback);
            ++hooked;
        }
        log("hooked " + hooked + " " + Constants.VGUARD_DETECTION_ACTIVITY + " methods to log the verdict");
    }

    private String describeThreat(LimeOptions limeOptions, String message) {
        if (limeOptions.bypassVGuardDetail.checked)
            return maskPackages(message);

        StringBuilder codes = new StringBuilder();
        String verdict = cutBetween(message, VERDICT_PREFIX, THREAT_CODE_PREFIX);
        if (verdict.length() > 0)
            codes.append(verdict).append(' ');
        String blockResult = cutBetween(message, BLOCK_RESULT_PREFIX, null);
        if (blockResult.length() > 0)
            codes.append(codes.length() > 0 ? " " : "").append(blockResult);

        return codes.length() == 0 ? maskPackages(message) : codes.toString();
    }

    // The fields are separated by two spaces, so everything after a prefix is taken up to the next one.
    private static String cutBetween(String message, String prefix, String stopAt) {
        int start = message.indexOf(prefix);
        if (start < 0)
            return "";
        start += prefix.length();
        int end = stopAt == null ? -1 : message.indexOf(stopAt, start);
        int space = message.indexOf("  ", start);
        if (end < 0)
            return (space < 0 ? message.substring(start) : message.substring(start, space)).trim();
        if (space >= 0 && space < end)
            end = space;
        return message.substring(start, end).trim();
    }

    private static String maskPackages(String message) {
        String packages = cutBetween(message, PACKAGE_NAME_PREFIX, "[TID]-");
        if (packages.length() == 0)
            return message;
        return message.replace(PACKAGE_NAME_PREFIX + packages, PACKAGE_NAME_PREFIX + "omitted");
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        return value.getClass().getSimpleName() + " " + value;
    }

    private static void log(String message) {
        XposedBridge.log("LIME/BypassVGuard: " + message);
    }
}
