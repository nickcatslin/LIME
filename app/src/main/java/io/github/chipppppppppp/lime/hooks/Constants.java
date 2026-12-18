package io.github.chipppppppppp.lime.hooks;

public class Constants {
    public static final String PACKAGE_NAME = "jp.naver.line.android";
    public static final String MODULE_NAME = "io.github.chipppppppppp.lime";

    public static class HookTarget {
        public String className;
        public String methodName;

        public HookTarget(String className, String methodName) {
            this.className = className;
            this.methodName = methodName;
        }
    }

    // Hook targets for LINE 26.20.0 (versionCode 262000117).
    // Obfuscated names change on every LINE release; re-locate them with jadx when updating.

    // jj8.d#i(Context): builds the "ANDROID\t<ver>\tAndroid OS\t<os>" application string
    static final HookTarget USER_AGENT_HOOK = new HookTarget("jj8.d", "i");
    // oy2.t0: WebViewClientCompat used by the in-app browser (IabWebViewCallbackImpl)
    static final HookTarget WEBVIEW_CLIENT_HOOK = new HookTarget("oy2.t0", "onPageFinished");
    // gk8.n1#a(bh8.b metadata, ke8.g muteType): writes the mute flag into outgoing message metadata
    static final HookTarget MUTE_MESSAGE_HOOK = new HookTarget("gk8.n1", "a");
    // tn3.f$d#run(): Runnable that sends sendChatChecked for a chat (calls f.this.d(...))
    static final HookTarget MARK_AS_READ_HOOK = new HookTarget("tn3.f$d", "run");
    // MainChatDataManager$getUnarchivedChatDataListOrderedByLastMessage$2#invokeSuspend
    static final HookTarget ARCHIVE_HOOK = new HookTarget("am3.a1", "invokeSuspend");
    // hk8.d2#b(u0, ge, Continuation): receive-operation handler for NOTIFIED_READ_MESSAGE
    // (registered via `new hk8.d2(fe.NOTIFIED_READ_MESSAGE)`; extends receive-op base gk8.a)
    static final HookTarget NOTIFICATION_READ_HOOK = new HookTarget("hk8.d2", "b");
    // org.apache.thrift.n: TServiceClient; c = sendBase(name, args), b = receiveBase(name, result).
    // a() is a no-arg getter, so check these letters on every update: hooking by name does not fail
    // when they shift, it silently hooks the wrong method. The class itself keeps moving (o in
    // 26.17, m in 26.19.0, n in 26.19.2 -- the old letter becomes TUnion/an interface, which
    // hookAllMethods silently no-ops on), so confirm the class via the "out of sequence" string.
    static final HookTarget REQUEST_HOOK = new HookTarget("org.apache.thrift.n", "c");
    static final HookTarget RESPONSE_HOOK = new HookTarget("org.apache.thrift.n", "b");

    // Compose-hosted GCS home tab modules (see RemoveGcsModules). Anchors: module types implement
    // nj2.z0 with getType() returning "FLEX", "AdModel", "HomePerformanceAd"; factories extend the
    // abstract bl2.j and implement a(String, nj2.z0, ll2.m, u3.p) returning bl2.h.
    // rj2.p: bl2.j<nj2.z0.f> (FLEX, GcsFlexContents)
    static final HookTarget GCS_FLEX_MODULE_HOOK = new HookTarget("rj2.p", "a");
    // ql2.k: bl2.j wrapper around View-based modules
    static final HookTarget GCS_VIEW_MODULE_HOOK = new HookTarget("ql2.k", "a");
    // bl2.h#e: static "empty module" result (bl2.h.a.b(null, ..., 3)), the value ql2.c0 returns
    // for unknown modules. jadx renames this field; use the real dex name.
    static final HookTarget GCS_EMPTY_MODULE = new HookTarget("bl2.h", "e");

    // V-Key (VGuard) status getters of the LINE Pay wrapper. The engine class is obfuscated and its
    // name changes with every LINE release, so the candidates live here rather than in the control
    // flow. Anchor: the class declares a no-argument getSecurityStatus() returning VGSecurityStatus
    // (an enum in LINE Pay 26.20.0+, an int in 26.19.x).
    // 26.19.2: com.vkey.android.c06.a#getSecurityStatus
    static final HookTarget[] VGUARD_STATUS_GETTERS = {
            new HookTarget("com.vkey.android.ge", "getSecurityStatus")
    };

    // Logger of the LINE Pay V-Key wrapper: the one place that receives the records. The engine
    // hands the detections over one record at a time and the verdict as a second record
    // (security/c.java:288 and security/c.java:339); the method that builds them returns a Block /
    // Init / Warning verdict object, not the text. Anchor: FivuModule holds it as a Kotlin function
    // reference, so the reference name (logEvent) has no method of its own -- t84.b in 26.20.0 only
    // carries the lambda field -- and the call goes through the synthetic t84.c#invoke, which is
    // public final, has a single overload and no bridge, and hands the tag and the message on.
    // Confirm that class again on every update: hookAllMethods silently hooks nothing when the name
    // it is given is not declared, and the reference name never shows up in the dex.
    static final HookTarget VGUARD_VERDICT_LOGGER = new HookTarget("t84.c", "invoke");

    // The tag every V-Key record is sent under: security/c.java:288 and security/c.java:339 pass it
    // to the logger as the first argument, so the hook can tell those records from any other.
    static final String VGUARD_VERDICT_TAG = "VGuard";

    // Non-obfuscated classes that moved packages between releases
    static final String IN_APP_BROWSER_ACTIVITY = "com.linecorp.line.iab.browser.impl.InAppBrowserActivity";
    // LINE Pay's V-Key (VGuard) detection screen. Not obfuscated, but it moved packages between
    // LINE Pay releases, so BypassVGuard resolves it through the loader and tolerates its absence.
    static final String VGUARD_DETECTION_ACTIVITY = "com.linecorp.line.pay.base.common.security.VGuardDetectionActivity";
    static final String WELCOME_FRAGMENT = "com.linecorp.line.registration.ui.fragment.WelcomeFragment";
}
