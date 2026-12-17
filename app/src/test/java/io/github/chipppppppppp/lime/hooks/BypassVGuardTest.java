package io.github.chipppppppppp.lime.hooks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import io.github.chipppppppppp.lime.LimeOptions;

/**
 * Covers how a merged V-Key verdict line is turned into the log message. The production line comes
 * from security/c$b#invokeSuspend, so it is reproduced here field by field.
 */
public class BypassVGuardTest {
    private static final String THREAT = "[THREAT]-";
    private static final String CODE = "[THREAT_CODE]-";
    private static final String PACKAGES = "[PACKAGE_NAME]-";
    private static final String BLOCK_RESULT = "[THREAT_BLOCK_RESULT]-";
    private static final String GAP = "  ";
    private static final String OMITTED = "omitted";

    private final LimeOptions limeOptions = new LimeOptions();

    private String record(String detection, String code, String packages, String tid, String model) {
        return THREAT + detection + GAP + CODE + code + GAP + PACKAGES + packages + GAP + "[TID]-" +
                tid + GAP + "[MODEL]-" + model;
    }

    private String line(String... records) {
        return String.join(GAP, records) + GAP + BLOCK_RESULT + "BLOCKED";
    }

    @Test
    public void keepsTheDetectionAndItsThreatCode() {
        String summary = BypassVGuard.summarize(limeOptions, null,
                line(record("EMULATOR", "E001", "com.linecorp.line", "T1", "Pixel")));

        assertEquals("threat=EMULATOR code=E001 blockResult=BLOCKED", summary);
    }

    @Test
    public void keepsEveryDetectionOfAMergedLine() {
        String summary = BypassVGuard.summarize(limeOptions, null, line(
                record("EMULATOR", "E001", "com.linecorp.line", "T1", "Pixel"),
                record("ROOT", "R007", "com.example.root", "T2", "Pixel")));

        assertEquals("threat=EMULATOR code=E001 threat=ROOT code=R007 blockResult=BLOCKED", summary);
    }

    @Test
    public void masksEveryPackageListOfAMergedLine() {
        limeOptions.bypassVGuardDetail.checked = true;
        String logLine = line(
                record("EMULATOR", "E001", "com.linecorp.line", "T1", "Pixel"),
                record("ROOT", "R007", "com.example.root", "T2", "Pixel"));

        String summary = BypassVGuard.summarize(limeOptions, null, logLine);

        assertEquals(2, count(summary, OMITTED));
        assertFalse(summary.contains("com.linecorp.line"));
        assertFalse(summary.contains("com.example.root"));
    }

    @Test
    public void keepsTheCompactSummaryWhenDetailIsOff() {
        String logLine = line(record("ROOT", "R007", "com.example.root", "T2", "Pixel"));

        assertEquals("threat=ROOT code=R007 blockResult=BLOCKED", BypassVGuard.summarize(limeOptions, null, logLine));
    }

    @Test
    public void keepsTheOtherFieldsWhenDetailIsOn() {
        limeOptions.bypassVGuardDetail.checked = true;
        String record = record("EMULATOR", "E001", "com.linecorp.line", "T1", "Pixel");

        String summary = BypassVGuard.summarize(limeOptions, null, record);

        assertTrue(summary.contains("[TID]-T1"));
        assertTrue(summary.contains("[MODEL]-Pixel"));
        assertTrue(summary.contains(CODE + "E001"));
    }

    @Test
    public void keepsTheThreatWhenItsThreatCodeIsMissing() {
        String summary = BypassVGuard.summarize(limeOptions, null,
                line(THREAT + "EMULATOR" + GAP + "[TID]-T1"));

        assertEquals("threat=EMULATOR code= blockResult=BLOCKED", summary);
    }

    @Test
    public void reportsALineWithOnlyABlockResult() {
        assertEquals("blockResult=NOT_BLOCKED", BypassVGuard.summarize(limeOptions, null, BLOCK_RESULT + "NOT_BLOCKED"));
    }

    @Test
    public void reportsAnUnreadableLineWithoutDumpingIt() {
        String unparsed = BypassVGuard.summarize(limeOptions, null, "[VERDICT]-Warning  [TID]-T1");

        assertEquals("unparsed " + "[VERDICT]-Warning  [TID]-T1".length() + " chars", unparsed);
    }

    @Test
    public void reportsAnUnreadableLineWithTheFullTextWhenDetailIsOn() {
        limeOptions.bypassVGuardDetail.checked = true;

        assertEquals("[VERDICT]-Warning  [TID]-T1",
                BypassVGuard.summarize(limeOptions, null, "[VERDICT]-Warning  [TID]-T1"));
    }

    private static int count(String text, String needle) {
        int hits = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length()))
            hits++;
        return hits;
    }
}
