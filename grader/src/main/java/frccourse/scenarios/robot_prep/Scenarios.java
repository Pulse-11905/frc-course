package frccourse.scenarios.robot_prep;

import frccourse.grader.api.Chapter;
import frccourse.grader.api.ChapterScenarios;
import frccourse.grader.api.Measurement;
import frccourse.grader.api.SourceTree;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Robot prep: a reading chapter (the robot-side guide) and a multiple-choice quiz, graded as a
 * source-only contract check (plan 08 §13). No simulation.
 *
 * <p>The materials deliver {@code robot-prep/quiz.md} (English) and {@code robot-prep/quiz.he.md}
 * (Hebrew), the same questions with the same markers: every option line ends with {@code <!--
 * q<n>:<letter> -->}. The student ticks one box per question ({@code - [x]}) in either file; the
 * check reads the file with more ticks. Check {@code robot-prep.2-quiz}: questions not answered
 * right (no box, more than one box, or the wrong box); the note lists them.
 */
public final class Scenarios implements ChapterScenarios {
  /** The answer key (the course repo is public; plan 08 keeps grader secrecy out of scope). */
  static final Map<Integer, String> KEY =
      Map.of(1, "b", 2, "c", 3, "a", 4, "a", 5, "c", 6, "b", 7, "c", 8, "a", 9, "b");

  static final String[] FILES = {"robot-prep/quiz.md", "robot-prep/quiz.he.md"};

  /** An option line: "- [x] text <!-- q3:a -->" (ticked with x or X). */
  static final Pattern OPTION =
      Pattern.compile("^\\s*[-*]\\s*\\[([ xX])\\].*<!--\\s*q(\\d+)\\s*:\\s*([a-z])\\s*-->\\s*$");

  @Override
  public void define(Chapter c) {
    c.contract("robot-prep.2-quiz", Scenarios::quiz);
  }

  static Measurement quiz(SourceTree src) {
    Map<Integer, List<String>> best = null;
    int bestTicks = -1;
    for (String f : FILES) {
      Path p = src.root().resolve(f);
      if (!Files.isRegularFile(p)) continue;
      Map<Integer, List<String>> ticks;
      try {
        ticks = ticks(Files.readString(p, StandardCharsets.UTF_8));
      } catch (IOException e) {
        continue;
      }
      int n = ticks.values().stream().mapToInt(List::size).sum();
      if (n > bestTicks) {
        best = ticks;
        bestTicks = n;
      }
    }
    if (best == null) {
      return Measurement.of(KEY.size()).note("robot-prep/quiz.md is missing").pattern("unanswered");
    }
    List<Integer> none = new ArrayList<>(), several = new ArrayList<>(), wrong = new ArrayList<>();
    for (int q : new TreeMap<>(KEY).keySet()) {
      List<String> t = best.getOrDefault(q, List.of());
      if (t.isEmpty()) none.add(q);
      else if (t.size() > 1) several.add(q);
      else if (!t.get(0).equals(KEY.get(q))) wrong.add(q);
    }
    int missed = none.size() + several.size() + wrong.size();
    Measurement m = Measurement.of(missed);
    List<String> parts = new ArrayList<>();
    if (!none.isEmpty()) parts.add("no box ticked: " + none);
    if (!several.isEmpty()) parts.add("more than one box: " + several);
    if (!wrong.isEmpty()) parts.add("not right: " + wrong);
    if (!parts.isEmpty()) m.note("questions " + String.join("; ", parts));
    if (!none.isEmpty()) m.pattern("unanswered");
    else if (!several.isEmpty()) m.pattern("two-ticked");
    else if (!wrong.isEmpty()) m.pattern("wrong-answer");
    return m;
  }

  /** Question number → the letters ticked. */
  static Map<Integer, List<String>> ticks(String text) {
    Map<Integer, List<String>> out = new TreeMap<>();
    for (String line : text.split("\\R")) {
      Matcher m = OPTION.matcher(line);
      if (!m.matches()) continue;
      if (m.group(1).isBlank()) continue;
      out.computeIfAbsent(Integer.parseInt(m.group(2)), k -> new ArrayList<>()).add(m.group(3));
    }
    return out;
  }
}
