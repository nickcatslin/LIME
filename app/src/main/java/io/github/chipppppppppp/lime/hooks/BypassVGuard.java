package io.github.chipppppppppp.lime.hooks;

import android.app.Activity;
import android.os.Bundle;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.chipppppppppp.lime.LimeOptions;

/**
 * Keeps the LINE Pay pay flow usable on a rooted device or with an unlocked bootloader. The V-Key
 * (VGuard) engine gets in the way twice: the pay flow can be blocked, and a detection shows the
 * VGuardDetectionActivity screen. The verdict is produced inside the V-Key engine, in a process of its
 * own (VosService), and the RASP also inspects its own native library, so neither the Java-side flags
 * nor Magisk alone changes it. This hook works on the LINE Pay wrapper around the engine instead: it
 * finishes the detection screen, rewrites the "not secure" status of the LINE Pay releases that report
 * it as an int, and logs the verdict the wrapper derives from the tamper policy -- the policy that
 * decides whether the pay flow is blocked.
 *
 * Every class it looks for is obfuscated by the LINE Pay build, so each one is resolved on its own
 * and a missing one only logs.
 */
public class BypassVGuard implements IHook {
    // Up to LINE Pay 26.19 the engine reported its verdict as an int: bit 0x20 was the "not secure"
    // bit and bit 0x01000000 (VKeyStatus.SAFE) was what a rooted-but-otherwise-pristine device
    // reported. From 26.20.0 on com.vkey.android.ge#getSecurityStatus returns the VGSecurityStatus
    // enum (UNDETERMINED / SAFE / UNSAFE) instead, which carries no bits, so the rewrite only applies
    // where the status is an int and the enum is returned as it is. Nothing in the 26.20.0 APK reads
    // that getter: the block decision comes from the tamper policy in security/c$b, so rewriting the
    // enum would change no verdict there.
    private static final int NOT_SECURE_BIT = 0x20;

    // security/c$b#invokeSuspend logs one record per detection and one result record, merging the
    // records into a single String: "[THREAT]-<detection>  [THREAT_CODE]-<code>  [PACKAGE_NAME]-
    // <packages>  [TID]-<id>  [MODEL]-<model>", then "[THREAT_BLOCK_RESULT]-<verdict>". The package
    // list is as long as the installed app list, so the default log keeps only the detection, its
    // threat code and the block result; the opt-in detail switch keeps the whole line with every
    // package list masked out.
    private static final String THREAT_PREFIX = "[THREAT]-";
    private static final String THREAT_CODE_PREFIX = "[THREAT_CODE]-";
    private static final String PACKAGE_NAME_PREFIX = "[PACKAGE_NAME]-";
    private static final String BLOCK_RESULT_PREFIX = "[THREAT_BLOCK_RESULT]-";
    // The fields of a record are separated by two spaces.
    private static final String FIELD_SEPARATOR = "  ";
    private static final String OMITTED = "omitted";
    // The tamper policy map security/c$b holds: the policy LINE Pay applies per detection, keyed by
    // the detection name (TamperSettingsGetResDto.Info.d#policyKey) or by its threat code
    // (TamperSettingsGetResDto.Info.d#code), depending on the build.
    private static final String POLICY_MAP_FIELD = "d";
    private static final String POLICY_KEY_FIELD = "policyKey";
    private static final String POLICY_CODE_FIELD = "code";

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

    // Only the int statuses are rewritten; an enum result is returned as it is (see NOT_SECURE_BIT).
    private void hookSecurityStatus(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        int hooked = 0;
        for (Constants.HookTarget target : Constants.VGUARD_STATUS_GETTERS) {
            try {
                Class<?> statusClass = loadPackageParam.classLoader.loadClass(target.className);
                Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(statusClass, target.methodName, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object result = param.getResult();
                        if (!(result instanceof Integer)) {
                            log(target.methodName + " returned " + describe(result));
                            return;
                        }
                        int status = (Integer) result;
                        if ((status & NOT_SECURE_BIT) == 0) {
                            log(target.methodName + " returned 0x" + Integer.toHexString(status));
                            return;
                        }
                        param.setResult(status & ~NOT_SECURE_BIT);
                        log(target.methodName + " 0x" + Integer.toHexString(status) +
                                " -> 0x" + Integer.toHexString((Integer) param.getResult()));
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
            log("no status getter hooked: 0x" + Integer.toHexString(NOT_SECURE_BIT) + " cannot be cleared");
    }

    // Observation only: this coroutine is where LINE Pay logs the detections and returns the verdict
    // (see VGUARD_THREAT_LOGGER in Constants), so it is the one anchor that carries both. The tamper
    // policy the verdict came from is read back from the coroutine, which holds the very map the
    // decision was taken with.
    private void hookVerdictLog(LimeOptions limeOptions, XC_LoadPackage.LoadPackageParam loadPackageParam) throws ClassNotFoundException {
        Constants.HookTarget target = Constants.VGUARD_THREAT_LOGGER;
        Class<?> loggerClass = loadPackageParam.classLoader.loadClass(target.className);
        Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(loggerClass, target.methodName, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.getResult();
                // A coroutine that suspends reports this marker instead of a verdict.
                if (result instanceof String && result.toString().contains("COROUTINE_SUSPENDED"))
                    return;
                log(summarize(limeOptions, policies(param), Objects.toString(result, "null")));
            }
        });
        if (unhooks.isEmpty())
            log("hooked nothing: " + target.className + "#" + target.methodName +
                    " is not declared (LINE Pay renamed it?)");
        else
            log("hooked " + unhooks.size() + " " + target.className + "#" + target.methodName +
                    " to log the verdict");
    }

    private static Map<?, ?> policies(XC_MethodHook.MethodHookParam param) {
        Map<?, ?> map = null;
        try {
            map = (Map<?, ?>) XposedHelpers.getObjectField(param.thisObject, POLICY_MAP_FIELD);
        } catch (Throwable t) {
            return null;
        }
        return map;
    }

    // Package private and free of Xposed, so that the unit test can feed it log lines of its own.
    static String summarize(LimeOptions limeOptions, Map<?, ?> policies, String logLine) {
        List<Threat> threats = parseThreats(logLine);
        int blockResultAt = logLine.lastIndexOf(BLOCK_RESULT_PREFIX);
        String blockResult = blockResultAt < 0 ? "" : value(logLine.substring(blockResultAt), BLOCK_RESULT_PREFIX);

        StringBuilder summary = new StringBuilder();
        for (Threat threat : threats) {
            append(summary);
            summary.append("threat=").append(threat.detection).append(" code=").append(threat.code);
            String policy = policyOf(policies, threat);
            if (policy.length() > 0)
                summary.append(" policy=").append(policy);
        }
        if (blockResult.length() > 0) {
            append(summary);
            summary.append("blockResult=").append(blockResult);
        }
        // A line whose fields cannot be read keeps only its size, so that a renamed format stays
        // visible; the opt-in detail switch keeps the whole line, package lists masked out.
        if (limeOptions.bypassVGuardDetail.checked)
            return summary.length() == 0 ? maskPackages(logLine) : summary + FIELD_SEPARATOR + maskPackages(logLine);
        return summary.length() == 0 ? unparsed(logLine) : summary.toString();
    }

    // A line whose fields cannot be read keeps only its size, so that a renamed format stays visible
    // without dumping the installed app list into the log.
    private static String unparsed(String logLine) {
        return "unparsed " + logLine.length() + " chars";
    }

    private static List<Threat> parseThreats(String logLine) {
        List<Threat> threats = new ArrayList<>();
        int from = 0;
        while (true) {
            int start = logLine.indexOf(THREAT_PREFIX, from);
            if (start < 0)
                return threats;
            String record = record(logLine, start);
            threats.add(new Threat(value(record, THREAT_PREFIX), value(record, THREAT_CODE_PREFIX)));
            from = start + record.length();
        }
    }

    // One record of the merged line, up to the start of the next record: its own fields are read back
    // out of it, so the record has to hold them. Only the next record can end this one, because
    // "[THREAT]-" is the head of no other field prefix.
    private static String record(String logLine, int start) {
        int next = logLine.indexOf(THREAT_PREFIX, start + THREAT_PREFIX.length());
        return next < 0 ? logLine.substring(start) : logLine.substring(start, next);
    }

    // Every [PACKAGE_NAME]- value of the line, one by one: LINE Pay merges the records of all
    // detections into one String, so masking the first one only leaves the rest visible.
    private static String maskPackages(String logLine) {
        StringBuilder masked = new StringBuilder(logLine);
        int from = 0;
        while (true) {
            int start = masked.indexOf(PACKAGE_NAME_PREFIX, from);
            if (start < 0)
                return masked.toString();
            int end = masked.indexOf(FIELD_SEPARATOR, start + PACKAGE_NAME_PREFIX.length());
            masked.replace(start + PACKAGE_NAME_PREFIX.length(), end < 0 ? masked.length() : end, OMITTED);
            from = start + PACKAGE_NAME_PREFIX.length() + OMITTED.length();
        }
    }

    // The policy map is keyed by the detection name or by the threat code, and its values carry the
    // policy key they were found with, so both keys are matched.
    private static String policyOf(Map<?, ?> policies, Threat threat) {
        if (policies == null)
            return "";
        for (Map.Entry<?, ?> entry : policies.entrySet()) {
            if (matches(Objects.toString(entry.getKey(), ""), threat))
                return value(entry.getValue());
            if (matches(Objects.toString(field(entry.getValue(), POLICY_KEY_FIELD), ""), threat))
                return value(entry.getValue());
            if (matches(Objects.toString(field(entry.getValue(), POLICY_CODE_FIELD), ""), threat))
                return value(entry.getValue());
        }
        return "";
    }

    private static boolean matches(String key, Threat threat) {
        return !key.isEmpty() && (key.equals(threat.detection) || key.equals(threat.code));
    }

    // The policy enum only overrides toString on some builds, so its value is preferred.
    private static String value(Object policy) {
        if (policy == null)
            return "";
        String value = Objects.toString(field(policy, "value"), "");
        return value.isEmpty() ? Objects.toString(policy, "") : value;
    }

    private static Object field(Object target, String name) {
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable t) {
            return null;
        }
    }

    // The value of one field of the merged line. The scan starts behind the prefix of the field,
    // because the prefixes share their head: "[THREAT]-" is also the start of "[THREAT_CODE]-", and
    // the tail of "[THREAT_BLOCK_RESULT]-".
    private static String value(String text, String prefix) {
        int at = text.indexOf(prefix);
        if (at < 0)
            return "";
        return field(text.substring(at + prefix.length()));
    }

    // Everything up to the next field separator.
    private static String field(String text) {
        int end = text.indexOf(FIELD_SEPARATOR);
        return (end < 0 ? text : text.substring(0, end)).trim();
    }

    private static void append(StringBuilder summary) {
        if (summary.length() > 0)
            summary.append(' ');
    }

    private static String describe(Object value) {
        if (value == null) return "null";
        return value.getClass().getSimpleName() + " " + value;
    }

    private static void log(String message) {
        XposedBridge.log("LIME/BypassVGuard: " + message);
    }

    // One "[THREAT]-" record of the merged log line.
    private static final class Threat {
        private final String detection;
        private final String code;

        private Threat(String detection, String code) {
            this.detection = detection;
            this.code = code;
        }
    }
}
