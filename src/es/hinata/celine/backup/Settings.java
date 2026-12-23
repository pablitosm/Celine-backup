package es.hinata.celine.backup;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.TreeMap;

/** config/celine-backup.json. A name that is missing there keeps the value it has here. */
final class Settings {
    /** 0: only when somebody asks. */
    int intervalMinutes = 60;
    /** No automatic copy if nobody has played since the last one. */
    boolean onlyIfPlayed = true;
    /** These three only delete automatic copies, and never the newest. 0: no limit. */
    int keep = 10, maxDays = 0, maxGB = 0;
    /** From the folder of the server, or a whole path. */
    String folder = "backups";
    /** From 0, none, to 9. The map is already compressed: more than 1 is slow and saves little. */
    int compression = 1;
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
            throw new IOException(file.getFileName() + " is not right: " + e.getMessage(), e);
        }
        if (s == null) throw new IOException(file.getFileName() + " is empty");
        if (s.dimensions == null) s.dimensions = new TreeMap<>();
        s.check(file.getFileName().toString());
        return s;
    }

    private void check(String file) throws IOException {
        String wrong = intervalMinutes != 0 && (intervalMinutes < SHORTEST || intervalMinutes > LONGEST) ? "intervalMinutes must be 0 or between " + SHORTEST + " and " + LONGEST
            : keep < 0 || maxDays < 0 || maxGB < 0 || keep > MOST || maxDays > MOST || maxGB > MOST ? "keep, maxDays and maxGB must be between 0 and " + MOST
            : compression < 0 || compression > 9 ? "compression must be between 0 and 9"
            : folder == null || folder.isBlank() ? "folder is missing"
            : null;
        if (wrong != null) throw new IOException(file + " is not right: " + wrong);
    }

    void save(Path file) throws IOException {
        check(file.getFileName().toString());
        Files.createDirectories(file.getParent());
        Path draft = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(draft, GSON.toJson(this));
        Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING);
    }

    boolean copies(String dimension) { return !Boolean.FALSE.equals(dimensions.get(dimension)); }
}
