package forge.launcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The commits a release's changelog lists that the installed one does not. */
final class WhatsNew {
    static final String FILE = "CHANGES.txt";
    private static final Pattern TITLE = Pattern.compile("^\\*\\*(.+)\\*\\*$");
    private static final Pattern BODY = Pattern.compile("^ \\* (.*)$");
    private static final Pattern COMMIT = Pattern.compile("^\\[([0-9a-f]+)]\\(\\S+\\) .* \\*(\\d{4}-\\d{2}-\\d{2})[^*]*\\*$");
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|lt|gt|quot|amp);");

    /** @param details the commit's message under its title, or empty */
    record Change(String title, String hash, String date, String details) { }

    /** @param sinceInstalled false when the installed changelog's newest commit is not in the release's, so all are listed */
    record Result(List<Change> changes, boolean sinceInstalled) { }

    private WhatsNew() {
    }

    /** Reads the changelog the build writes: a bold title per commit, then a line with its hash and time. */
    static List<Change> parse(String changelog) {
        List<Change> changes = new ArrayList<>();
        String title = null;
        List<String> body = new ArrayList<>();
        for (String line : changelog.split("\\R")) {
            Matcher m = TITLE.matcher(line);
            if (m.matches()) {
                title = m.group(1);
                body.clear();
                continue;
            }
            m = BODY.matcher(line);
            if (m.matches() && title != null) {
                body.add(m.group(1));
                continue;
            }
            m = COMMIT.matcher(line);
            if (m.matches() && title != null) {
                changes.add(new Change(title, m.group(1), m.group(2), details(body)));
                title = null;
            }
        }
        return changes;
    }

    /** The build writes the body escaped for HTML, one line per item. */
    private static String details(List<String> body) {
        return body.stream().map(line -> unescape(line).strip()).filter(line -> !line.isEmpty()).collect(Collectors.joining("\n"));
    }

    private static String unescape(String html) {
        return ENTITY.matcher(html).replaceAll(m -> {
            String name = m.group(1);
            String text = switch (name) {
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "amp" -> "&";
                default -> Character.toString(name.startsWith("#x") ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1)));
            };
            return Matcher.quoteReplacement(text);
        });
    }

    /** A merged branch's commits can be older than the installed build's newest, so each hash is looked up. */
    static Result between(String installed, String release) {
        List<Change> all = parse(release);
        Set<String> old = installed == null ? Set.of() : parse(installed).stream().map(Change::hash).collect(Collectors.toSet());
        List<Change> added = all.stream().filter(c -> !old.contains(c.hash())).collect(Collectors.toList());
        return added.size() < all.size() ? new Result(added, true) : new Result(all, false);
    }
}
