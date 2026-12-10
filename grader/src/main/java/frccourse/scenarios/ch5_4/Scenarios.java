package frccourse.scenarios.ch5_4;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.DsScript;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.SourceTree;
import frccourse.grader.api.Xbox;
import frccourse.scenarios.ch1_2.ArmMoves;
import frccourse.scenarios.ch1_2.ArmMoves.Target;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.Yaml;

/**
 * Chapter 5.4 (Season upgrade). The upgrade is <b>data</b>: {@code tools/upgrade_kit.py make}
 * writes the season's kit into {@code chapters/ch5_4/materials/upgrade/} from two copies of the
 * course's template (before and after the course's own upgrade). Nothing here names a version.
 *
 * <ul>
 *   <li>5.4.1-versions (source): the robot project's pins against the kit's {@code to} (GradleRIO
 *       plugin and version, Java, Gradle wrapper, WPILib install year, .wpilib project year), every
 *       vendordep of the kit present as the kit's whole file (matched by uuid), and none of the
 *       kit's {@code remove} list left.
 *   <li>5.4.1-seam (source): files outside the IO seam (chapter.yml {@code seam:} globs) that
 *       import vendor hardware APIs: devices, control requests, status signals, sim state.
 *   <li>5.4.1-arm, 5.4.1-elevator, 5.4.1-shot: "the same checks pass after the upgrade": earlier
 *       chapters' metrics, unchanged, with their limits (1.3.2-sim, 1.4.4-home, 5.1.3-shot). 5.1's
 *       {@code shoot} scenario is re-registered as it is. 1.3's {@code moves} and 1.4's {@code
 *       homing} can't run unchanged on the robot after chapter 2.4: 1.2's test-angle buttons are
 *       the superstructure's now, and the interlock refuses homing while the arm is up and a stow
 *       over a low carriage. Here {@code moves} starts with 2.4's safe start (arm down, home, the
 *       superstructure's stow: carriage at 0.30 m) and then deploys and stows by the direct
 *       buttons, 1.2's other two targets; {@code homing} is 1.4's script with the arm booted down,
 *       out of the carriage's way (1.4 boots it anywhere), so the interlock lets every elevator move
 *       through and an arm that can't move doesn't fail the elevator's check.
 * </ul>
 *
 * <p>The kit's {@code to} must be the stack this grader runs on (the course's template): the
 * same-scenario checks load the world into the student's robot, so a kit past the course's own
 * stack can't be graded. The course upgrades itself first, then makes the kit.
 */
public final class Scenarios implements ChapterScenarios {
  /** Vendor hardware APIs: what a vendor library changes from season to season. */
  static final Pattern PLATFORM =
      Pattern.compile(
          "import\\s+(?:static\\s+)?com\\.ctre\\.phoenix6\\.(?:hardware|controls|sim)\\.|"
              + "import\\s+(?:static\\s+)?com\\.ctre\\.phoenix6\\.(?:Base)?StatusSignal\\b|"
              + "import\\s+com\\.ctre\\.phoenix6\\.\\*|"
              + "import\\s+(?:static\\s+)?com\\.revrobotics\\.|"
              + "import\\s+(?:static\\s+)?org\\.photonvision\\.");

  static final String KIT = "chapters/ch5_4/materials/upgrade/kit.yml";
  static final String CHAPTER_YML = "chapters/ch5_4/chapter.yml";

  @Override
  public void define(Chapter c) {
    c.contract("5.4.1-versions", Scenarios::versions);
    c.contract("5.4.1-seam", Scenarios::seam);
    moves(c);
    homing(c);
    metric(c, "ch1_3", "1.3.2-sim", "5.4.1-arm");
    metric(c, "ch1_4", "1.4.4-home", "5.4.1-elevator");
    reuse(c, "ch5_1", "shoot", "5.1.3-shot", "5.4.1-shot");
  }

  /**
   * The arm's moves after chapter 2.4 (marks {@code move:<i>:<deg>}, as 1.2's): 2.4's safe start,
   * then deploy / stow in turn, 2 s each (never long enough deployed for the auto-stow). Hidden:
   * 4-6 moves.
   */
  static void moves(Chapter c) {
    c.scenario(
        "moves",
        (s, v) -> {
          int n = v.hidden() ? 4 + v.random().nextInt(3) : 4;
          List<Target> seq = new ArrayList<>();
          for (int i = 0; i < n; i++) seq.add(i % 2 == 0 ? ArmMoves.DEPLOY : ArmMoves.STOW);
          if (v.hidden()) v.note(n + " moves, deploy and stow in turn");
          s.realtime()
              .world(w -> w.gamePieces(false))
              .script(ds -> ArmMoves.run(frccourse.scenarios.ch3_2.Scenarios.startSafe(ds).waitS(0.5), "move", seq, 2.0));
        });
  }

  /**
   * 1.4's homing script (marks home, high, settled, manual, end) with the arm booted down: on its
   * deploy stop with the carriage at 0.21 m in the public set; in the hidden set the arm anywhere
   * below the interlock's 25° and the carriage anywhere in its travel (1.4's random boot puts the
   * arm anywhere, up included). Driver A (deploy) first: 2.4's interlock goes by the arm's last
   * goal too, which is the boot goal (stowed) until an arm move is asked.
   */
  static void homing(Chapter c) {
    c.scenario(
        "homing",
        (s, v) -> {
          double arm = v.uniform(-8.0, -8.0, 20.0, "arm booted at %.0f°");
          double elev = v.uniform(0.21, 0.0, 0.60, "elevator booted at %.2f m");
          double margin = v.uniform(1.0, 0.8, 1.4, "high pressed %.1f s after the carriage bottoms out");
          s.realtime()
              .world(w -> w.gamePieces(false).armBootDeg(arm).elevatorBootM(elev))
              .script(
                  ds -> {
                    // Deploy (the arm is already down): the student's interlock remembers the
                    // arm's boot goal (stowed, "up") until an arm move is asked, and refuses homing
                    ds.enable().waitS(0.5).hold(Xbox.A).waitS(0.3).release(Xbox.A).waitS(0.2);
                    ds.mark("early");
                    op(ds, Xbox.Y).waitS(1.4).mark("home");
                    op(ds, Xbox.X)
                        .waitUntil("bottomed out", w -> w.elevator().heightM() < 0.002, 8.0)
                        .waitS(margin)
                        .mark("high");
                    op(ds, Xbox.Y)
                        .waitUntil("reached high", w -> Math.abs(w.elevator().heightM() - 0.60) < 0.005, 4.0)
                        .waitS(0.5)
                        .mark("settled")
                        .waitS(0.5)
                        .mark("manual")
                        .waitS(0.5)
                        .mark("end");
                  });
        });
  }

  static DsScript op(DsScript ds, int button) {
    return ds.hold(Xbox.OPERATOR, button).waitS(0.3).release(Xbox.OPERATOR, button);
  }

  /** An earlier chapter's metric, unchanged, under this chapter's check id. */
  static void metric(Chapter c, String folder, String checkId, String asId) {
    c.metric(asId, Objects.requireNonNull(Chapter.load(folder).metrics().get(checkId), checkId));
  }

  /** An earlier chapter's scenario and metric, unchanged, under this chapter's check id. */
  static void reuse(Chapter c, String folder, String scenario, String checkId, String asId) {
    Chapter other = Chapter.load(folder);
    if (!c.scenarios().containsKey(scenario)) c.scenario(scenario, other.scenarios().get(scenario));
    c.metric(asId, Objects.requireNonNull(other.metrics().get(checkId), checkId));
  }

  // ---- 5.4.1-versions ---------------------------------------------------------------------------

  static final Pattern GRADLERIO =
      Pattern.compile("id\\s+[\"']([\\w.]*GradleRIO)[\"']\\s+version\\s+[\"']([^\"']+)[\"']");
  static final Pattern JAVA = Pattern.compile("JavaVersion\\.VERSION_(\\d+)");
  static final Pattern GRADLE = Pattern.compile("distributionUrl=.*gradle-([\\w.\\-]+?)-(?:bin|all)\\.zip");
  static final Pattern INSTALL_YEAR = Pattern.compile("String\\s+(?:frc|wpilib)Year\\s*=\\s*['\"]([^'\"]+)['\"]");
  static final ObjectMapper JSON = new ObjectMapper();

  static Path course() {
    return Path.of(System.getProperty("course.home", "."));
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> yaml(String rel) {
    Path p = course().resolve(rel);
    try {
      return new Yaml().load(Files.readString(p, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException("can't read " + p, e);
    }
  }

  /** Every pin that isn't the kit's: one entry per pin, vendordep or leftover file. */
  @SuppressWarnings("unchecked")
  static Measurement versions(SourceTree src) {
    Map<String, Object> kit = yaml(KIT);
    Map<String, Object> to = (Map<String, Object>) kit.get("to");
    Map<String, Object> rio = (Map<String, Object>) to.get("gradlerio");
    List<String> wrong = new ArrayList<>();
    boolean handEdited = false;

    String gradle = read(src.root().resolve("build.gradle"));
    Matcher g = GRADLERIO.matcher(gradle == null ? "" : gradle);
    String plugin = g.find() ? g.group(1) + " " + g.group(2) : "none";
    pin(wrong, "GradleRIO plugin", plugin, rio.get("plugin") + " " + rio.get("version"));
    pin(wrong, "Java (build.gradle)", first(JAVA, gradle), to.get("java"));
    pin(wrong, "Gradle (gradle-wrapper.properties)",
        first(GRADLE, read(src.root().resolve("gradle/wrapper/gradle-wrapper.properties"))), to.get("gradle"));
    pin(wrong, "WPILib install year (settings.gradle)",
        first(INSTALL_YEAR, read(src.root().resolve("settings.gradle"))), to.get("wpilibYear"));
    JsonNode prefs = json(src.root().resolve(".wpilib/wpilib_preferences.json"));
    pin(wrong, ".wpilib projectYear", prefs == null ? null : prefs.path("projectYear").asText(null),
        to.get("projectYear"));

    // the student's vendordeps by uuid
    Map<String, List<String>> byUuid = new LinkedHashMap<>();
    Map<String, JsonNode> files = new LinkedHashMap<>();
    for (String f : src.files("vendordeps/*.json")) {
      JsonNode j = json(src.root().resolve(f));
      if (j == null) {
        wrong.add(f + " isn't valid JSON");
        continue;
      }
      files.put(f, j);
      byUuid.computeIfAbsent(j.path("uuid").asText(""), k -> new ArrayList<>()).add(f);
    }
    Path kitDir = course().resolve(KIT).getParent();
    for (Map<String, Object> d : (List<Map<String, Object>>) to.get("vendordeps")) {
      String uuid = String.valueOf(d.get("uuid")), name = String.valueOf(d.get("name"));
      List<String> have = byUuid.getOrDefault(uuid, List.of());
      if (have.isEmpty()) {
        wrong.add(name + ": missing (want the kit's vendordeps/" + d.get("file") + ")");
        continue;
      }
      if (have.size() > 1) wrong.add(name + ": " + have.size() + " files with its uuid " + have);
      JsonNode want = json(kitDir.resolve("vendordeps").resolve(String.valueOf(d.get("file"))));
      JsonNode got = files.get(have.get(0));
      if (!Objects.equals(want, got)) {
        String v = got.path("version").asText("?");
        boolean sameVersion = v.equals(String.valueOf(d.get("version")));
        handEdited |= sameVersion;
        wrong.add(name + ": " + have.get(0) + (sameVersion
            ? " says " + v + " but isn't the kit's file (hand-edited?)"
            : " is " + v + " (want " + d.get("version") + ")"));
      }
    }
    for (Map<String, Object> d : (List<Map<String, Object>>) kit.getOrDefault("remove", List.of())) {
      for (String f : byUuid.getOrDefault(String.valueOf(d.get("uuid")), List.of())) {
        wrong.add(d.get("name") + ": " + f + " should be removed");
      }
    }

    Measurement m = Measurement.of(wrong.size());
    if (!wrong.isEmpty()) {
      m.note("not on the kit's versions: " + String.join("; ", wrong)).pattern(handEdited ? "hand-edited" : "stale");
    }
    return m;
  }

  static void pin(List<String> wrong, String what, String have, Object want) {
    if (want == null) return; // the kit doesn't pin it
    if (!String.valueOf(want).equals(have)) wrong.add(what + " " + have + " (want " + want + ")");
  }

  static String first(Pattern p, String text) {
    Matcher m = p.matcher(text == null ? "" : text);
    return m.find() ? m.group(1) : null;
  }

  static JsonNode json(Path p) {
    String s = read(p);
    if (s == null) return null;
    try {
      return JSON.readTree(s);
    } catch (IOException e) {
      return null;
    }
  }

  // ---- 5.4.1-seam -------------------------------------------------------------------------------

  /** Files outside the seam that import vendor hardware APIs. */
  @SuppressWarnings("unchecked")
  static Measurement seam(SourceTree src) {
    List<String> globs = (List<String>) yaml(CHAPTER_YML).getOrDefault("seam", List.of());
    List<PathMatcher> seam =
        globs.stream().map(gl -> FileSystems.getDefault().getPathMatcher("glob:" + gl)).toList();
    List<String> leaks = new ArrayList<>();
    for (SourceTree.Hit h : src.find(PLATFORM.pattern(), "src/main/java/**/*.java")) {
      Path p = Path.of(h.file());
      if (seam.stream().anyMatch(mt -> mt.matches(p))) continue;
      if (leaks.stream().noneMatch(l -> l.startsWith(h.file() + ":"))) leaks.add(h.file() + ":" + h.line());
    }
    Measurement m = Measurement.of(leaks.size());
    if (!leaks.isEmpty()) m.note("vendor hardware APIs outside the IO seam: " + String.join(", ", leaks)).pattern("leak");
    return m;
  }

  static String read(Path p) {
    try {
      return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
