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

  public static List<String> scan(SourceTree src) {
    List<String> out = new ArrayList<>();
    for (var e : PATTERNS.entrySet()) {
      for (SourceTree.Hit h : src.find(e.getValue(), "src/main/java/**.java")) {
        String s = e.getKey() + " (" + h.file() + ":" + h.line() + ")";
        if (!out.contains(s)) out.add(s);
      }
    }
    return out;
  }
}
