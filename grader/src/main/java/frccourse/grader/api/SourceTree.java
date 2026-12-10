package frccourse.grader.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The student's source files, for contract checks ("structure, not behavior", plan 08 §1). Comments
 * are stripped before matching, so a commented-out line never counts.
 */
public final class SourceTree {
  public record Hit(String file, int line, String text) {}

  private final Path root;

  public SourceTree(Path root) {
    this.root = root;
  }

  public Path root() {
    return root;
  }

  /** Repo-relative paths (forward slashes) matching a glob like {@code src/main/java/**}{@code /*.java}. */
  public List<String> files(String glob) {
    PathMatcher m = FileSystems.getDefault().getPathMatcher("glob:" + glob);
    List<String> out = new ArrayList<>();
    try (Stream<Path> s = Files.walk(root)) {
      s.filter(Files::isRegularFile)
          .map(p -> root.relativize(p).toString().replace('\\', '/'))
          .filter(r -> !r.startsWith("build/") && !r.startsWith(".git/") && !r.startsWith(".course/"))
          .filter(r -> m.matches(Path.of(r)))
          .sorted()
          .forEach(out::add);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out;
  }

  /** The file's text with // and /* *\/ comments blanked out (line numbers kept). */
  public String code(String relPath) {
    try {
      return stripComments(Files.readString(root.resolve(relPath), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Every match of {@code regex} in files matching {@code glob}, comments ignored. */
  public List<Hit> find(String regex, String glob) {
    Pattern p = Pattern.compile(regex);
    List<Hit> hits = new ArrayList<>();
    for (String f : files(glob)) {
      String[] lines = code(f).split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        Matcher m = p.matcher(lines[i]);
        while (m.find()) hits.add(new Hit(f, i + 1, lines[i].trim()));
      }
    }
    return hits;
  }

  public int count(String regex, String glob) {
    return find(regex, glob).size();
  }

  static String stripComments(String s) {
    StringBuilder out = new StringBuilder(s.length());
    int i = 0;
    boolean str = false;
    char q = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (str) {
        out.append(c);
        if (c == '\\' && i + 1 < s.length()) {
          out.append(s.charAt(++i));
        } else if (c == q) {
          str = false;
        }
        i++;
      } else if (c == '"' || c == '\'') {
        str = true;
        q = c;
        out.append(c);
        i++;
      } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
        while (i < s.length() && s.charAt(i) != '\n') i++;
      } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
        i += 2;
        while (i < s.length() && !(s.charAt(i) == '*' && i + 1 < s.length() && s.charAt(i + 1) == '/')) {
          if (s.charAt(i) == '\n') out.append('\n');
          i++;
        }
        i += 2;
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }
}
