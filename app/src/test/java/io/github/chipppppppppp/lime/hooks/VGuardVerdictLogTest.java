package io.github.chipppppppppp.lime.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

/**
 * Feeds {@link VGuardVerdictLog} what the logger of LINE Pay receives: the records are joined with
 * ", " and the verdict is a record of its own (security/c.java:288 and security/c.java:339). No Xposed
 * import on purpose -- the parser has none, so these tests run without the module on the classpath.
 */
public class VGuardVerdictLogTest {
    private static final String APPS = "com.linecorp.line.pay, com.naver.line.android";
    private static final String VERDICT_FIELD = "[THREAT_BLOCK_RESULT]-";

    @Test
    public void disabledDetailDoesNotLogDetectionsOrVerdicts() {
        assertEquals("", VGuardVerdictLog.summarizeIfEnabled(record("Rooted", "ROOT", APPS), false));
        assertEquals("", VGuardVerdictLog.summarizeIfEnabled(VERDICT_FIELD + "BLOCK", false));
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<2 packages masked>",
                VGuardVerdictLog.summarizeIfEnabled(record("Rooted", "ROOT", APPS), true));
    }

    @Test
    public void malformedPackageLabelDoesNotExposePackages() {
        String line = "[THREAT]-Rooted  [THREAT_CODE]-ROOT  PACKAGE_NAME-" + APPS + "  [TID]-1  [MODEL]-Pixel";
        String summary = VGuardVerdictLog.summarize(line, true);
        assertFalse(summary.contains("com.linecorp.line.pay"));
        assertFalse(summary.contains("com.naver.line.android"));
    }

    @Test
    public void malformedVerdictDoesNotExposePackages() {
        String summary = VGuardVerdictLog.summarize(VERDICT_FIELD + "BLOCK " + APPS, true);
        assertFalse(summary.contains("com.linecorp.line.pay"));
        assertFalse(summary.contains("com.naver.line.android"));
    }

    /** One detection followed by the verdict, the exact shape security/c.java builds. */
    @Test
    public void summarisesTheDetectionsAndTheVerdict() {
        assertEquals("V-Key: detection=Rooted, code=ROOT, block=BLOCK",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", APPS) + ", " + VERDICT_FIELD + "BLOCK", false));
    }

    /** Every detection of a merged line is kept, in the order the log holds them. */
    @Test
    public void summarisesEveryDetectionOfAMergedLine() {
        String line = record("Rooted", "ROOT", APPS) + ", " + record("Unlocked bootloader", "BOOTLOADER", APPS)
                + ", " + VERDICT_FIELD + "BLOCK";
        assertEquals("V-Key: detection=Rooted, code=ROOT, detection=Unlocked bootloader, code=BOOTLOADER, "
                + "block=BLOCK", VGuardVerdictLog.summarize(line, false));
    }

    /** A detection without a verdict is reported as it is, with no block field invented. */
    @Test
    public void summarisesADetectionWithoutAVerdict() {
        assertEquals("V-Key: detection=Rooted, code=ROOT",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", APPS), false));
    }

    /** The verdict record on its own holds no detection, so only the verdict is reported. */
    @Test
    public void summarisesTheVerdictOnItsOwn() {
        assertEquals("V-Key: block=BLOCK", VGuardVerdictLog.summarize(VERDICT_FIELD + "BLOCK", false));
    }

    /**
     * The detail switch reports how many packages a detection was made for and keeps the package
     * names out, because the log is read on devices other than the one it was written on.
     */
    @Test
    public void addsThePackageCountWhenTheDetailSwitchIsOn() {
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<2 packages masked>",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", APPS), true));
    }

    /** A single package is counted in its own words instead of leaving a plural count behind. */
    @Test
    public void countsASinglePackage() {
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<1 package masked>",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", "com.linecorp.line.pay"), true));
    }

    /** Two merged records report their own counts, and the package names still stay out of the log. */
    @Test
    public void countsThePackagesOfEveryRecordWithoutEchoingTheirNames() {
        String line = record("Rooted", "ROOT", APPS) + ", "
                + record("Debuggable", "DEBUGGABLE", "com.android.chrome");
        String summary = VGuardVerdictLog.summarize(line, true);
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<2 packages masked>, "
                + "detection=Debuggable, code=DEBUGGABLE, packages=<1 package masked>", summary);
        assertFalse(summary.contains("com.linecorp.line.pay"));
        assertFalse(summary.contains("com.naver.line.android"));
        assertFalse(summary.contains("com.android.chrome"));
    }

    /** An empty package field is reported as unknown rather than guessed. */
    @Test
    public void reportsUnknownPackagesWhenTheFieldIsEmpty() {
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<unknown>",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", ""), true));
    }

    /**
     * A value that is not a package list is masked: the field may have arrived with the LINE update,
     * and echoing it back would leak it into a shared log.
     */
    @Test
    public void masksAPackageListThatLostItsShape() {
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<masked>",
                VGuardVerdictLog.summarize(record("Rooted", "ROOT", "26.20.0"), true));
    }

    /** Renaming the package field leaves the detection and its code readable, and nothing else. */
    @Test
    public void keepsTheVerdictWhenAFieldIsRenamed() {
        String line = "[THREAT]-Rooted  [THREAT_CODE]-ROOT  [APPS]-" + APPS + "  [TID]-1  [MODEL]-Pixel";
        assertEquals("V-Key: detection=Rooted, code=ROOT", VGuardVerdictLog.summarize(line, false));
        assertEquals("V-Key: detection=Rooted, code=ROOT, packages=<unknown>",
                VGuardVerdictLog.summarize(line, true));
    }

    /** An incomplete format is reported by its length, so the text is never echoed back. */
    @Test
    public void reportsAnIncompleteRecordWithoutEchoingIt() {
        // No [TID] field follows the package list, so the list cannot be told from the rest and the
        // whole record stays unreadable.
        String line = "[THREAT]-Rooted  [THREAT_CODE]-ROOT  [PACKAGE_NAME]-" + APPS;
        assertEquals("<unrecognised V-Key log record, " + line.length() + " characters>",
                VGuardVerdictLog.summarize(line, false));
    }

    /** An unrecognised record stays unrecognised in detail mode too. */
    @Test
    public void reportsAnUnrecognisedRecordInDetailModeToo() {
        String line = "[RISK]-Rooted";
        assertEquals("<unrecognised V-Key log record, " + line.length() + " characters>",
                VGuardVerdictLog.summarize(line, true));
        assertFalse(VGuardVerdictLog.summarize(line, true).contains("Rooted"));
    }

    /** Nothing the logger could receive but a record is an empty summary. */
    @Test
    public void reportsNothingWhenThereIsNoRecord() {
        assertEquals("", VGuardVerdictLog.summarize(null, true));
    }

    /** Parses one detection out of a record. */
    @Test
    public void parsesASingleDetection() {
        String line = record("Rooted", "ROOT", APPS);
        assertEquals(1, VGuardVerdictLog.parseDetections(line).size());
        VGuardVerdictLog.Detection detection = VGuardVerdictLog.parseDetections(line).get(0);
        assertEquals("Rooted", detection.detection);
        assertEquals("ROOT", detection.code);
        assertEquals(APPS, detection.packages);
    }

    // "[THREAT]-<detection>  [THREAT_CODE]-<code>  [PACKAGE_NAME]-<packages>  [TID]-<id>  [MODEL]-<model>"
    private static String record(String detection, String code, String packages) {
        return "[THREAT]-" + detection + "  [THREAT_CODE]-" + code + "  [PACKAGE_NAME]-" + packages
                + "  [TID]-1  [MODEL]-Pixel";
    }
}
