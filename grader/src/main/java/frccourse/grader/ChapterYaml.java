package frccourse.grader;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** chapters/order.yml and chapters/&lt;folder&gt;/chapter.yml, as the grader needs them (DESIGN §2-3). */
public final class ChapterYaml {
  public static final List<Long> DEFAULT_HIDDEN_SEEDS = List.of(1001L, 1002L, 1003L, 1004L, 1005L);

  /** One check from chapter.yml. The limit lives here so calibration can change it. */
  public record Check(
      String id,
      Object task,
      String kind,
      String scenario,
      String title,
      String unit,
      String comparator,
      Object limit,
      Object robotLimit,
      boolean hidden,
      List<String> patterns) {}

  public record OrderEntry(String id, String folder, boolean milestone) {}

  private final Path courseRoot;
  private final List<OrderEntry> order = new ArrayList<>();

  public ChapterYaml(Path courseRoot) throws IOException {
    this.courseRoot = courseRoot;
    Map<String, Object> o = load(courseRoot.resolve("chapters/order.yml"));
    for (Object e : list(o.get("chapters"))) {
      Map<?, ?> m = (Map<?, ?>) e;
      order.add(new OrderEntry(String.valueOf(m.get("id")), String.valueOf(m.get("folder")),
          Boolean.TRUE.equals(m.get("milestone"))));
    }
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> load(Path p) throws IOException {
    try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
      Object o = new Yaml(new SafeConstructor(new LoaderOptions())).load(r);
      return o == null ? Map.of() : (Map<String, Object>) o;
    }
  }

  static List<?> list(Object o) {
    return o instanceof List<?> l ? l : List.of();
  }

  /** The same normalization as courseauto.chapters.normalize_id. */
  public static String normalizeId(String id) {
    String s = id.trim();
    String low = s.toLowerCase();
    if (low.equals("pro") || low.equals("robot-prep")) return low;
    if (low.startsWith("m") && low.length() > 1 && low.substring(1).chars().allMatch(Character::isDigit)) {
      return "M" + low.substring(1);
    }
    return s;
  }

  public OrderEntry entry(String id) {
    String n = normalizeId(id);
    return order.stream().filter(e -> e.id().equals(n)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("unknown chapter " + id + " (not in chapters/order.yml)"));
  }

  /** The latest milestone before {@code id} in the course order whose chapter.yml exists, or null. */
  public OrderEntry latestMilestoneBefore(String id) {
    OrderEntry target = entry(id);
    OrderEntry best = null;
    for (OrderEntry e : order) {
      if (e.equals(target)) break;
      if (e.milestone() && Files.exists(chapterFile(e.folder()))) best = e;
    }
    return best;
  }

  public Path chapterFile(String folder) {
    return courseRoot.resolve("chapters").resolve(folder).resolve("chapter.yml");
  }

  /** A loaded chapter.yml. */
  public final class ChapterFile {
    public final OrderEntry entry;
    public final Map<String, Object> data;
    public final List<Check> checks = new ArrayList<>();

    ChapterFile(OrderEntry entry) throws IOException {
      this.entry = entry;
      Path p = chapterFile(entry.folder());
      if (!Files.exists(p)) throw new IOException("chapter " + entry.id() + " isn't written: no " + p);
      data = load(p);
      for (Object o : list(data.get("checks"))) {
        Map<?, ?> c = (Map<?, ?>) o;
        Object title = c.get("title");
        String en = title instanceof Map<?, ?> t ? String.valueOf(t.get("en")) : String.valueOf(title);
        List<String> pats = new ArrayList<>();
        if (c.get("patterns") instanceof Map<?, ?> pm) pm.keySet().forEach(k -> pats.add(String.valueOf(k)));
        checks.add(new Check(
            String.valueOf(c.get("id")), c.get("task"), String.valueOf(c.get("kind")),
            c.get("scenario") == null ? null : String.valueOf(c.get("scenario")), en,
            c.get("unit") == null ? null : String.valueOf(c.get("unit")),
            String.valueOf(c.get("comparator")), c.get("limit"), c.get("robotLimit"),
            Boolean.TRUE.equals(c.get("hidden")), pats));
      }
    }

    public boolean baselineGraphs() {
      return Boolean.TRUE.equals(data.get("baselineGraphs"));
    }

    public List<Long> hiddenSeeds() {
      Object cal = data.get("calibration");
      if (cal instanceof Map<?, ?> m && m.get("seeds") instanceof List<?> l && !l.isEmpty()) {
        return l.stream().map(x -> ((Number) x).longValue()).toList();
      }
      return DEFAULT_HIDDEN_SEEDS;
    }
  }

  public ChapterFile chapter(String id) throws IOException {
    return new ChapterFile(entry(id));
  }

  /** value [comparator] limit. {@code in} takes [lo, hi] or a list of allowed values. */
  public static boolean compare(double value, String comparator, Object limit) {
    if (Double.isNaN(value)) return false;
    switch (comparator) {
      case "<=": return value <= num(limit);
      case ">=": return value >= num(limit);
      case "<": return value < num(limit);
      case ">": return value > num(limit);
      case "==": return Math.abs(value - num(limit)) < 1e-9;
      case "in": {
        List<?> l = list(limit);
        if (l.size() == 2 && l.get(0) instanceof Number && l.get(1) instanceof Number) {
          return value >= num(l.get(0)) && value <= num(l.get(1));
        }
        return l.stream().anyMatch(x -> x instanceof Number n && Math.abs(n.doubleValue() - value) < 1e-9);
      }
      default: throw new IllegalArgumentException("unknown comparator " + comparator);
    }
  }

  static double num(Object o) {
    if (o instanceof Number n) return n.doubleValue();
    throw new IllegalArgumentException("limit " + o + " is not a number");
  }
}
