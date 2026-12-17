package io.github.chipppppppppp.lime.hooks;

import android.app.Activity;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * change it. This hook therefore works on the LINE Pay wrapper around the engine instead:
 * it rewrites the returned status back to the "secure" value and drops the detection screen.
 *
 * Every class it looks for is obfuscated by the LINE Pay build, so each one is resolved on its own
 * and a missing one only logs.
 */
public class BypassVGuard implements IHook {
    // Up to LINE Pay 26.19 the engine reported its verdict as an int: bit 0x20 was the "not secure"
    // bit and bit 0x01000000 (VKeyStatus.SAFE) was what a rooted-but-otherwise-pristine device
    // reported. From LINE Pay 26.20 the same verdict is the VGSecurityStatus enum
    // (UNDETERMINED / SAFE / UNSAFE), which carries no bits, so the rewrite below simply does not
    // apply and the enum name is logged instead.
    private static final int NOT_SECURE_BIT = 0x20;

    // The class holding getSecurityStatus is obfuscated and renamed with every LINE Pay release:
    // com.vkey.android.c06.a up to 26.19.2, com.vkey.android.ge from 26.20.0 on. The VGuard
    // interface declares the method but has no body, so hookAllMethods cannot see it there and only
    // the implementing classes are listed. Every candidate is hooked; a missing one only logs.
    private static final String[] STATUS_GETTER_CLASSES = {
            "com.vkey.android.c06.a",
            "com.vkey.android.ge"
    };
    private static final String STATUS_GETTER_METHOD = "getSecurityStatus";
    private static final Pattern THREAT_CODE = Pattern.compile("\\[(THREAT_CODE|THREAT_BLOCK_RESULT)-([^\\]]+)\\]");
    private static final String THREAT_VERDICT = "[THREAT]";
    private static final String PACKAGE_NAME_KEY = "[PACKAGE_NAME]";

    @Override
    public void hook(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws Throwable {
        if (!limeOptions.bypassVGuard.checked) return;

        hookDetectionActivity(loadPackageParam);
        hookSecurityStatus(loadPackageParam);
        hookVerdictLog(limeOptions, loadPackageParam);
    }

    // Strategy B (cheapest, no guessing): the "device is not secure" screen is a dedicated activity,
    // so letting it finish before it draws removes the symptom without touching the verdict.
    private void hookDetectionActivity(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        try {
            Class<?> activityClass = loadPackageParam.classLoader
                    .loadClass(Constants.VGUARD_DETECTION_ACTIVITY);
            XposedHelpers.findAndHookMethod(activityClass, "onCreate", Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            ((Activity) param.thisObject).finish();
                        }
                    });
            log("hooked " + Constants.VGUARD_DETECTION_ACTIVITY + "#onCreate");
        } catch (Throwable t) {
            log("VGuardDetectionActivity not found: " + t);
        }
    }

    // Strategy C (the actual verdict): every call that asks the engine for the status has the
    // "not secure" bit cleared. Only the int statuses are rewritten -- the engine also exposes an
    // enum (SAFE / UNDETERMINED / UNSAFE) whose return type is not known statically, so it is left
    // alone and only logged, which is what the log is there for.
    private void hookSecurityStatus(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        boolean hooked = false;
        for (String statusClassName : STATUS_GETTER_CLASSES) {
            try {
                Class<?> statusClass = loadPackageParam.classLoader.loadClass(statusClassName);
                Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(statusClass, STATUS_GETTER_METHOD, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int status = (Integer) result;
                            if ((status & NOT_SECURE_BIT) != 0)
                                param.setResult(status & ~NOT_SECURE_BIT);
                            log("status " + Integer.toHexString(status) + " -> "
                                    + Integer.toHexString((Integer) param.getResult()));
                        } else {
                            log(STATUS_GETTER_METHOD + " returned " + describe(result));
                        }
                    }
                });
                // hookAllMethods silently no-ops when the class exists but no longer declares the
                // method, so an empty result has to be reported as the failure it is.
                if (unhooks.isEmpty())
                    log("hooked nothing: " + statusClassName + "#" + STATUS_GETTER_METHOD
                            + " is not declared (LINE Pay renamed it?)");
                else {
                    hooked = true;
                    log("hooked " + unhooks.size() + " " + statusClassName + "#" + STATUS_GETTER_METHOD);
                }
            } catch (Throwable t) {
                log(statusClassName + "#" + STATUS_GETTER_METHOD + " not found: " + t);
            }
        }
        if (!hooked)
            log("no status getter hooked: the V-Key verdict cannot be rewritten");
    }

    // Strategy A (observation): LINE Pay turns the V-Key verdict into a
    // "[THREAT]-<enum> [THREAT_CODE]-<code> [PACKAGE_NAME]-<packages>" message plus a
    // "[THREAT_BLOCK_RESULT]-<result>" line before it decides to block or only warn. The method
    // carrying it is obfuscated, so the text is picked up from the String arguments of every method
    // declared by the detection screen itself; that keeps the anchor alive across LINE updates and
    // names the detection code that caused the block.
    private void hookVerdictLog(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) {
        try {
            Class<?> activityClass = loadPackageParam.classLoader
                    .loadClass(Constants.VGUARD_DETECTION_ACTIVITY);
            XC_MethodHook callback = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    for (Object arg : param.args)
                        if (arg instanceof String && ((String) arg).contains("[THREAT"))
                            log(describeThreat(limeOptions, (String) arg));
                }
            };
            for (Method method : activityClass.getDeclaredMethods())
                XposedBridge.hookMethod(method, callback);
        } catch (Throwable ignored) {
        }
    }

    // The verdict text ends in "[PACKAGE_NAME]-<packages>", which is as long as the installed app
    // list, so the default log keeps only the verdict, the threat code and the block result; the
    // opt-in detail switch keeps the whole line with the package list masked out.
    private String describeThreat(LimeOptions limeOptions, String message) {
        if (limeOptions.bypassVGuardDetail.checked)
            return message.replace(PACKAGE_NAME_KEY, "packages omitted");
        StringBuilder codes = new StringBuilder();
        if (message.contains(THREAT_VERDICT)) {
            String verdict = message.split("\\Q" + THREAT_VERDICT + "\\E", 2)[0].trim();
            if (verdict.length() > 0) codes.append(verdict).append(' ');
        }
        Matcher matcher = THREAT_CODE.matcher(message);
        while (matcher.find()) {
            if (codes.length() > 0) codes.append(' ');
            codes.append(matcher.group(1)).append('=').append(matcher.group(2));
        }
        return codes.length() == 0 ? message.replace(PACKAGE_NAME_KEY, "packages omitted") : codes.toString();
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        StringBuilder result = new StringBuilder(value.getClass().getName());
        if (value instanceof Map) result.append(value);
        else if (value.getClass().isArray()) result.append(Arrays.deepToString((Object[]) value));
        else result.append(value);
        return result.toString();
    }

    private static void log(String message) {
        XposedBridge.log("LIME/BypassVGuard: " + message);
    }
}

