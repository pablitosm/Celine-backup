package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import com.google.gson.Gson;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** The zip files: making them, finding them and opening them. It knows nothing of the game. */
final class Copies {
    /** at: when it was made. note: what somebody wrote about it, or null. */
    record Copy(String name, long at, long size, boolean auto, String note) {}
    /** Goes inside each zip. skipped: files and folders of the world that were left out, with /. */
    record About(int format, String version, List<String> skipped) {}
    /** Hears how many bytes are done. Throws CancellationException to stop. */
    interface Progress { void at(long done, long total); }

    static final long GB = 1L << 30;
    private static final String ABOUT = "celine-backup.json", INSIDE = "world/", OWNER = ".celine-backup";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss");
    private static final Pattern NAME = Pattern.compile("(\\d{4}-\\d\\d-\\d\\d_\\d{6})_(auto|manual)(?:_([\\p{L}\\p{N}-]{1,40}))?\\.zip");
    private static final int HEADER = 8192, BLOCK = 1 << 16, TRIES = 50;
    /** Files up to this size are read whole, to see that they did not change meanwhile. */
    private static final long WHOLE = 256L << 20;
    private static final Gson GSON = new Gson();

    private Copies() {}

    static String stamp(long at) { return TIME.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())); }

    static String name(long at, boolean auto, String note) {
        String clean = note == null ? "" : note.strip().replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", "");
        if (clean.length() > 40) clean = clean.substring(0, 40);
        return stamp(at) + (auto ? "_auto" : "_manual") + (clean.isEmpty() ? "" : "_" + clean) + ".zip";
    }

    /** Null if a file with that name is not one of ours. */
    static Copy parse(String name, long size) {
        Matcher m = NAME.matcher(name);
        if (!m.matches()) return null;
        try {
            long at = LocalDateTime.parse(m.group(1), TIME).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            return new Copy(name, at, size, m.group(2).equals("auto"), m.group(3));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** The newest first. */
    static List<Copy> list(Path folder) throws IOException {
        List<Copy> found = new ArrayList<>();
        if (!Files.isDirectory(folder)) return found;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                try {
                    Copy copy = parse(file.getFileName().toString(), Files.size(file));
                    if (copy != null) found.add(copy);
                } catch (NoSuchFileException ignored) {} // deleted meanwhile
            }
        }
        found.sort(Comparator.comparingLong(Copy::at).thenComparing(Copy::name).reversed());
        return found;
    }

    /** The automatic ones that are too many. The newest always stays, and so do those made by hand. */
    static List<Copy> extra(List<Copy> newestFirst, Settings s, long now) {
        List<Copy> out = new ArrayList<>();
        long size = 0;
        int n = 0;
        for (Copy c : newestFirst) {
            if (!c.auto()) continue;
            n++;
            size += c.size();
            boolean old = s.maxDays > 0 && now - c.at() > s.maxDays * 86_400_000L;
            if (n > 1 && (s.keep > 0 && n > s.keep || old || s.maxGB > 0 && size > s.maxGB * GB)) out.add(c);
        }
        return out;
    }

    private record Item(Path file, String name, long size) {}

    private static boolean under(String name, List<String> folders) {
        return folders.stream().anyMatch(f -> name.equals(f) || name.startsWith(f + "/"));
    }

    /** Copies a world to a zip that only takes its name when it is whole. */
    static void make(Path world, List<String> skipped, String version, Path zip, int compression, long spare, Progress progress) throws IOException {
        List<Item> items = new ArrayList<>();
        Files.walkFileTree(world, new SimpleFileVisitor<>() {
            private String name(Path p) { return world.relativize(p).toString().replace('\\', '/'); }
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                return !dir.equals(world) && under(name(dir), skipped) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (a.isRegularFile() && !name(file).equals("session.lock") && !under(name(file), skipped)) items.add(new Item(file, name(file), a.size()));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                if (e instanceof NoSuchFileException) return FileVisitResult.CONTINUE; // the game replaces some files
                throw e;
            }
        });
        if (items.stream().noneMatch(i -> i.name().equals("level.dat"))) throw new IOException(tr("there is no level.dat in {0}", world));
        long total = items.stream().mapToLong(Item::size).sum(), done = 0;
        Files.createDirectories(zip.getParent());
        room(zip.getParent(), total, spare);
        if (Files.exists(zip)) throw new IOException(tr("{0} already exists", zip.getFileName()));
        Path draft = zip.resolveSibling(zip.getFileName() + ".part");
        try {
            int entries = 1;
            try (FileChannel file = FileChannel.open(draft, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                 ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Channels.newOutputStream(file), BLOCK))) {
                out.setLevel(compression);
                out.putNextEntry(new ZipEntry(ABOUT));
                out.write(GSON.toJson(new About(1, version, skipped)).getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
                for (Item item : items) {
                    progress.at(done, total);
                    // A file may have grown since it was listed: what is said never goes back.
                    long end = done + item.size();
                    if (add(item, out, done, total, (d, t) -> progress.at(Math.min(d, end), t))) entries++;
                    done = end;
                }
                out.finish();
                out.flush();
                file.force(true);
            }
            try (ZipFile made = new ZipFile(draft.toFile())) {
                if (made.size() != entries) throw new IOException(tr("the backup has {0} files instead of {1}", made.size(), entries));
            }
            Files.move(draft, zip);
        } finally {
            Files.deleteIfExists(draft);
        }
    }

    /** False if the file is no longer there. */
    private static boolean add(Item item, ZipOutputStream out, long done, long total, Progress progress) throws IOException {
        for (int tries = 1; ; tries++) {
            try (FileChannel in = FileChannel.open(item.file(), StandardOpenOption.READ)) {
                // The open file knows its real size. Windows lists an old one while the game has it open.
                long size = in.size();
                if (size > WHOLE) {
                    out.putNextEntry(entry(item));
                    pour(Channels.newInputStream(in), out, done, total, progress);
                    out.closeEntry();
                    return true;
                }
                byte[] all = steady(in, (int) size, item.name().endsWith(".mca"));
                if (all != null) {
                    out.putNextEntry(entry(item));
                    pour(new java.io.ByteArrayInputStream(all), out, done, total, progress);
                    out.closeEntry();
                    return true;
                }
                if (tries >= TRIES) throw new IOException(tr("{0} does not stop changing", item.name()));
            } catch (NoSuchFileException e) {
                if (item.name().equals("level.dat") && tries < TRIES) { nap(); continue; } // it is being replaced
                return false;
            } catch (java.nio.file.AccessDeniedException e) {
                if (tries >= TRIES) throw e;
            }
            progress.at(done, total);
            nap();
        }
    }

    private static ZipEntry entry(Item item) throws IOException {
        ZipEntry entry = new ZipEntry(INSIDE + item.name());
        entry.setLastModifiedTime(Files.getLastModifiedTime(item.file()));
        return entry;
    }

    /**
     * The whole file, or null if it changed while it was read. The game writes each chunk of a map file in a
     * free place and only then points to it in the header: with the same header, what it points to is whole.
     */
    private static byte[] steady(FileChannel in, int size, boolean map) throws IOException {
        byte[] all = new byte[size];
        ByteBuffer into = ByteBuffer.wrap(all);
        while (into.hasRemaining()) if (in.read(into, into.position()) < 0) return null;
        byte[] again = new byte[map ? Math.min(size, HEADER) : size];
        into = ByteBuffer.wrap(again);
        while (into.hasRemaining()) if (in.read(into, into.position()) < 0) return null;
        boolean same = Arrays.equals(all, 0, again.length, again, 0, again.length);
        return same && (map || in.size() == size) ? all : null;
    }

    private static void nap() {
        try { Thread.sleep(100); } catch (InterruptedException e) { throw new CancellationException(); }
    }

    private static void pour(InputStream in, OutputStream out, long done, long total, Progress progress) throws IOException {
        byte[] block = new byte[BLOCK];
        for (int n; (n = in.read(block)) > 0; ) {
            out.write(block, 0, n);
            progress.at(done += n, total);
        }
    }

    private static void room(Path folder, long needed, long spare) throws IOException {
        long free = Files.getFileStore(folder).getUsableSpace();
        if (free < needed + spare) throw new IOException(tr("not enough space in {0}: it may need {1}, leaving {2} free, and there are {3}", folder, size(needed), size(spare), size(free)));
    }

    static String size(long bytes) {
        return bytes >= GB ? String.format(java.util.Locale.ROOT, "%.1f GB", bytes / (double) GB) : String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (double) (1 << 20));
    }

    /** Opens a copy in a new folder, checking every file. */
    static About open(Path zip, Path folder, long spare, Progress progress) throws IOException {
        try (ZipFile in = new ZipFile(zip.toFile())) {
            ZipEntry about = in.getEntry(ABOUT);
            if (about == null || in.getEntry(INSIDE + "level.dat") == null) throw new IOException(tr("{0} is not a backup of a world", zip.getFileName()));
            About said;
            try (InputStream text = in.getInputStream(about)) {
                said = GSON.fromJson(new String(text.readAllBytes(), StandardCharsets.UTF_8), About.class);
            } catch (RuntimeException e) {
                throw new IOException(tr("{0} is damaged", ABOUT), e);
            }
            if (said == null || said.format() != 1 || said.skipped() == null) throw new IOException(tr("the backup is from a newer version of Celine-backup"));
            for (String skipped : said.skipped()) inside(folder, skipped);
            List<? extends ZipEntry> entries = in.stream().filter(e -> !e.isDirectory() && e.getName().startsWith(INSIDE)).toList();
            long total = entries.stream().mapToLong(ZipEntry::getSize).sum(), done = 0;
            Files.createDirectories(folder);
            room(folder, total, spare);
            for (ZipEntry entry : entries) {
                Path to = inside(folder, entry.getName().substring(INSIDE.length()));
                Files.createDirectories(to.getParent());
                CRC32 sum = new CRC32();
                try (InputStream from = new CheckedInputStream(new BufferedInputStream(in.getInputStream(entry), BLOCK), sum); OutputStream out = Files.newOutputStream(to, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    pour(from, out, done, total, progress);
                }
                if (sum.getValue() != entry.getCrc()) throw new IOException(tr("{0} is damaged", entry.getName()));
                Files.setLastModifiedTime(to, entry.getLastModifiedTime());
                done += entry.getSize();
            }
            return said;
        }
    }

    private static Path inside(Path folder, String name) throws IOException {
        Path to = folder.resolve(name).normalize();
        if (!to.startsWith(folder.normalize()) || to.equals(folder.normalize())) throw new IOException(tr("the backup has a file outside of the world: {0}", name));
        return to;
    }

    /**
     * Writes in the folder whose it is, because two servers in the same one would delete each other's copies.
     * Returns the other server, if it is of another that still exists.
     */
    static String claim(Path folder, Path server) throws IOException {
        if (!Files.isDirectory(folder)) return null;
        Path mark = folder.resolve(OWNER);
        String of = Files.exists(mark) ? Files.readString(mark).strip() : "";
        if (of.equals(server.toString())) return null;
        try {
            // One that was moved finds its old place empty.
            if (!of.isEmpty() && Files.isDirectory(Path.of(of))) return of;
        } catch (java.nio.file.InvalidPathException ignored) {} // from another system
        Files.writeString(mark, server.toString());
        return null;
    }

    /** Checks that copies can be kept there. */
    static void tryOut(Path folder) throws IOException {
        Files.createDirectories(folder);
        Files.delete(Files.createTempFile(folder, "celine-backup", ".try"));
    }

    /** What was left by a server that was cut in the middle of a copy. */
    static void clean(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return;
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString();
                if (name.endsWith(".part") && parse(name.substring(0, name.length() - 5), 0) != null) Files.deleteIfExists(file);
            }
        }
    }

    static void deleteFolder(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException { Files.delete(file); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) throw e;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
