package frccourse.grader.source;

import frccourse.grader.api.SourceTree;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phoenix Pro-only features in the student's code (plan 07: core chapters use non-Pro features;
 * Phoenix's sim turns Pro on for free, so the grader flags them). Reported as
 * {@code contract.proFeatures} strings like {@code "FusedCANcoder (src/.../Arm.java:42)"}.
 *
 * <p>The optional Pro chapter's own package, {@code src/main/java/frc/robot/pro/}, is skipped: its
 * code runs only when {@code ProMode.enabled()} (the Pro chapter's scenarios turn it on), so a
 * student who took the Pro chapter isn't flagged in every core chapter after it. Pro features
 * anywhere else are flagged.
 */
public final class ProFeatures {
  private ProFeatures() {}

  static final Map<String, String> PATTERNS = new LinkedHashMap<>();

  static {
    PATTERNS.put("FusedCANcoder", "\\bFusedCANcoder\\b");
    PATTERNS.put("SyncCANcoder", "\\bSyncCANcoder\\b");
    PATTERNS.put("FOC control request", "\\b\\w*TorqueCurrentFOC\\w*\\b");
    PATTERNS.put("FOC enable flag", "\\bEnableFOC\\s*=\\s*true\\b|\\.withEnableFOC\\(\\s*true\\s*\\)");
    PATTERNS.put("FOC differential request", "\\bDifferential\\w*FOC\\b");
  }

  /** The Pro chapter's package, never flagged. */
  public static final String PRO_PACKAGE_DIR = "src/main/java/frc/robot/pro/";

  public static List<String> scan(SourceTree src) {
    List<String> out = new ArrayList<>();
    for (var e : PATTERNS.entrySet()) {
      for (SourceTree.Hit h : src.find(e.getValue(), "src/main/java/**.java")) {
        if (h.file().startsWith(PRO_PACKAGE_DIR)) continue;
        String s = e.getKey() + " (" + h.file() + ":" + h.line() + ")";
        if (!out.contains(s)) out.add(s);
      }
    }
    return out;
  }
}
