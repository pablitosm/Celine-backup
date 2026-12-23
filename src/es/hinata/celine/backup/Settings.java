package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;

/** config/celine-backup.json. A name that is missing there keeps the value it has here. */
final class Settings {
    /** What the mod speaks: one of Words.LANGUAGES. */
    String language = "en";
    /** 0: only when somebody asks. */
    int intervalMinutes = 60;
    /** No automatic copy if nobody has played since the last one. */
    boolean onlyIfPlayed = true;
    /** These three only delete automatic copies, and never the newest. 0: no limit. */
    int keep = 10, maxDays = 0, maxGB = 0;
    /** From the folder of the server, or a whole path. */
    String folder = "backups";
    /** No copy is made if less than this would be left in the disk. */
    int minFreeGB = 5;
    /** Files and folders of the world that are not copied, like the maps that other mods make. */
    List<String> exclude = new ArrayList<>();
    /** From 0, none, to 9. The map is already compressed: more than 1 is slow and saves little. */
    int compression = 1;
    /** Who sees how the copy goes at the top of the screen: one of Bar.FOR. */
    String progressBar = "everyone";
    /** After going back to a copy, the mod starts the server. Only in Windows: elsewhere it is for whoever runs it. */
    boolean startAgain = true;
    /** Those that are missing are copied. */
    TreeMap<String, Boolean> dimensions = new TreeMap<>();

    static final int SHORTEST = 5, LONGEST = 60 * 24 * 30, MOST = 100_000;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** What the file says, or an explanation of what is wrong with it. */
    static Settings read(Path file) throws IOException {
        if (!Files.exists(file)) return new Settings();
        Settings s;
        try {
            s = GSON.fromJson(Files.readString(file), Settings.class);
        } catch (RuntimeException e) {
            throw new IOException(tr("{0} is not right: {1}", file.getFileName(), e.getMessage()), e);
        }
        if (s == null) throw new IOException(tr("{0} is empty", file.getFileName()));
        if (s.dimensions == null) s.dimensions = new TreeMap<>();
        if (s.exclude == null) s.exclude = new ArrayList<>();
        s.check(file.getFileName().toString());
        return s;
    }

    private void check(String file) throws IOException {
        String wrong = language == null || !Words.LANGUAGES.contains(language) ? tr("{0} must be one of {1}", "language", String.join(", ", Words.LANGUAGES))
            : progressBar == null || !Bar.FOR.contains(progressBar) ? tr("{0} must be one of {1}", "progressBar", String.join(", ", Bar.FOR))
            : intervalMinutes != 0 && (intervalMinutes < SHORTEST || intervalMinutes > LONGEST) ? tr("{0} must be 0 or between {1} and {2}", "intervalMinutes", SHORTEST, LONGEST)
            : keep < 0 || maxDays < 0 || maxGB < 0 || keep > MOST || maxDays > MOST || maxGB > MOST ? tr("{0} must be between 0 and {1}", "keep, maxDays, maxGB", MOST)
            : minFreeGB < 0 || minFreeGB > MOST ? tr("{0} must be between 0 and {1}", "minFreeGB", MOST)
            : !exclude.stream().allMatch(Settings::fits) ? tr("{0} must have paths inside of the world, like {1}, and not {2}", "exclude", "\"data/map\"", "level.dat")
            : compression < 0 || compression > 9 ? tr("{0} must be between 0 and {1}", "compression", 9)
            : folder == null || folder.isBlank() ? tr("{0} is missing", "folder")
            : null;
        if (wrong != null) throw new IOException(tr("{0} is not right: {1}", file, wrong));
    }

    private static boolean fits(String path) {
        String clean = path == null ? "" : clean(path);
        return !clean.isEmpty() && !clean.equals("level.dat") && !path.contains(":") && !path.startsWith("/") && !path.startsWith("\\")
            && Stream.of(clean.split("/")).noneMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."));
    }

    private static String clean(String path) { return path.strip().replace('\\', '/').replaceAll("/+$", ""); }

    /** As they are written inside of a copy. */
    List<String> excluded() { return exclude.stream().map(Settings::clean).toList(); }

    void save(Path file) throws IOException {
        check(file.getFileName().toString());
        Files.createDirectories(file.getParent());
        Path draft = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(draft, GSON.toJson(this));
        Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING);
    }

    boolean copies(String dimension) { return !Boolean.FALSE.equals(dimensions.get(dimension)); }
}
