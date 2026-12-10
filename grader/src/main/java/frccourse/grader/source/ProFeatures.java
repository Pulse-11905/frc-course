package frccourse.grader.source;

import frccourse.grader.api.SourceTree;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phoenix Pro-only features in the student's code (plan 07: core chapters use non-Pro features;
 * Phoenix's sim turns Pro on for free, so the grader flags them). Reported as
 * {@code contract.proFeatures} strings like {@code "FusedCANcoder (src/.../Arm.java:42)"}.
 *
 * <p>The optional Pro chapter's own package, {@code src/main/java/frc/robot/pro/}, is skipped: its
 * code runs only when {@code ProMode.enabled()} (the Pro chapter's scenarios turn it on), so a
 * student who took the Pro chapter isn't flagged in every core chapter after it. Pro features
 * anywhere else are flagged.
 *
 * <p>Phoenix 6 control requests default to {@code EnableFOC = true}, and the simulator grants Pro,
 * so a request that never says otherwise runs FOC in sim and quietly runs without it on an
 * unlicensed robot. Every FOC-capable request ({@link #FOC_CAPABLE}) must therefore turn it off,
 * either in the expression that builds it ({@code new VoltageOut(0).withEnableFOC(false)}) or on
 * the variable it's stored in ({@code request.EnableFOC = false}, {@code
 * request.withEnableFOC(...)} anywhere in the same file). A request left at the default is
 * reported as {@code "FOC left on by default (file:line)"}.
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

  /**
   * Phoenix 6 control requests with an {@code EnableFOC} field (default true), by simple or fully
   * qualified name. A source scan can't see the requests TalonFX's own convenience setters build;
   * chapter 1.2's {@code 1.2.2-no-foc} reads the Talon's control mode at run time for that.
   */
  static final Pattern FOC_CAPABLE =
      Pattern.compile(
          "\\bnew\\s+(?:\\w+\\s*\\.\\s*)*(VoltageOut|DutyCycleOut|PositionVoltage|PositionDutyCycle|VelocityVoltage"
              + "|VelocityDutyCycle|MotionMagicVoltage|MotionMagicDutyCycle|MotionMagicVelocityVoltage"
              + "|MotionMagicVelocityDutyCycle|MotionMagicExpoVoltage|MotionMagicExpoDutyCycle"
              + "|DynamicMotionMagicVoltage|DynamicMotionMagicDutyCycle|DynamicMotionMagicExpoVoltage"
              + "|DynamicMotionMagicExpoDutyCycle|Differential\\w*(?:Voltage|DutyCycle))\\s*\\(");

  static final String FOC_DEFAULT = "FOC left on by default";

  private static final Pattern ASSIGNED_TO = Pattern.compile("(\\w+)\\s*=\\s*$");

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
    for (String f : src.files("src/main/java/**.java")) {
      if (f.startsWith(PRO_PACKAGE_DIR)) continue;
      for (int line : focLeftOn(src.code(f))) {
        String s = FOC_DEFAULT + " (" + f + ":" + line + ")";
        if (!out.contains(s)) out.add(s);
      }
    }
    return out;
  }

  /**
   * Lines of FOC-capable requests built without turning FOC off. {@code code} has its comments
   * stripped already.
   */
  static List<Integer> focLeftOn(String code) {
    List<Integer> lines = new ArrayList<>();
    Matcher m = FOC_CAPABLE.matcher(code);
    while (m.find()) {
      int end = code.indexOf(';', m.end());
      if (end < 0) end = code.length();
      if (code.substring(m.start(), end).contains("withEnableFOC(")) continue; // explicit either way
      int stmt =
          Math.max(
              code.lastIndexOf(';', m.start()),
              Math.max(code.lastIndexOf('{', m.start()), code.lastIndexOf('}', m.start())));
      Matcher var = ASSIGNED_TO.matcher(code.substring(stmt + 1, m.start()));
      if (var.find()) {
        String v = Pattern.quote(var.group(1));
        Pattern turnedOff = Pattern.compile("\\b" + v + "\\s*\\.\\s*(EnableFOC\\s*=|withEnableFOC\\s*\\()");
        if (turnedOff.matcher(code).find()) continue;
      }
      int line = 1;
      for (int i = 0; i < m.start(); i++) if (code.charAt(i) == '\n') line++;
      lines.add(line);
    }
    return lines;
  }
}
