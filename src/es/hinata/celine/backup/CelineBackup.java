package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** When to copy, and what the game has to do meanwhile. */
public final class CelineBackup implements DedicatedServerModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("Celine-backup");
    /** The tests make the minutes shorter. */
    private static final long MINUTE = Long.getLong("celine.backup.minute", 60_000), CHECK = Math.min(5_000, MINUTE / 6);
    /** How long the players have before the server closes. */
    static final long GOODBYE = Math.max(3_000, MINUTE / 2);
    private static final int MOST_IN_THE_WEB = 200;
    private static final Path GAME = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("celine-backup.json"), SWAP = FILE.resolveSibling("celine-backup.restore.json"), PUBLIC = FILE.resolveSibling("celine-backup-web.json");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final List<String> COMMAND = Again.command();
    private static final Path MOD = FabricLoader.getInstance().getModContainer("celine-backup").map(m -> m.getOrigin().getPaths().getFirst().toAbsolutePath()).orElse(null);
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    /** kind: copying, opening (a copy, to go back to it) or leaving (about to stop, at the time in done). */
    record Work(String kind, String name, long done, long total) {
        /** From 0 to 100. */
        long part() { return total == 0 ? 0 : Math.min(100, done * 100 / total); }
    }
    /** What the web shows. next: 0 if there is none. waiting: until somebody plays. */
    private record State(String version, Work work, long next, boolean waiting, String error, boolean again, String where, Settings settings, double free, List<Copies.Copy> list, int more) {}

    private static final ThreadFactory QUIET = r -> { Thread t = new Thread(r, "Celine-backup"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); return t; };
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(QUIET);
    private static final ScheduledExecutorService CLOCK = Executors.newSingleThreadScheduledExecutor(QUIET);
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static volatile MinecraftServer server;
    private static volatile Settings settings = new Settings();
    /** Why the file cannot be used. While there is something here, nothing is copied by itself. */
    private static volatile String broken;
    private static volatile String failure;
    /** The other server that uses the same folder. Then its copies are not touched. */
    private static volatile String taken;
    private static volatile Work work;
    private static volatile boolean cancelled, stopping;
    private static volatile List<Copies.Copy> list = List.of();
    private static volatile double free;
    private static volatile long started, next;
    /** Since when there is something new to copy. 0: nobody has played since the last copy. */
    private static volatile long played;
    private static volatile long retry;

    @Override
    public void onInitializeServer() {
        // First, to know in which language to speak.
        reload();
        try {
            Swap done = Swap.run(SWAP);
            if (done != null) LOG.info("[Celine-backup] The world is now the one of {}. The one before is in {}: delete it when you do not need it", done.copy(), done.old());
        } catch (IOException e) {
            LOG.error("[Celine-backup] Could not go back to the backup. The world stays as it was", e);
            failure = tr("Could not go back to the backup") + ": " + e.getMessage();
        }
    }

    /** Reads the file again. Returns what is wrong with it, or null. */
    static synchronized String reload() {
        try {
            boolean missing = !Files.exists(FILE);
            settings = Settings.read(FILE);
            Words.use(settings.language);
            if (missing) settings.save(FILE);
            broken = null;
        } catch (IOException e) {
            broken = e.getMessage();
            LOG.error("[Celine-backup] {}. Nothing is copied by itself until it is put right; then use /backup reload", broken);
        }
        return broken;
    }

    /** Changes the file, keeping what was written in it by hand. Returns what is wrong, or null. */
    static synchronized String change(Consumer<Settings> how) {
        try {
            Settings s = Settings.read(FILE);
            how.accept(s);
            s.save(FILE);
            settings = s;
            Words.use(s.language);
            broken = null;
            return null;
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    public static void running(MinecraftServer now) {
        server = now;
        started = System.currentTimeMillis();
        List<String> all = dimensions();
        if (broken == null && !settings.dimensions.keySet().containsAll(all)) change(s -> all.forEach(d -> s.dimensions.putIfAbsent(d, true)));
        CLOCK.execute(() -> {
            refresh();
            try { if (taken == null) Copies.clean(folder()); } catch (IOException e) { LOG.warn("[Celine-backup] Could not delete what was left of a backup", e); }
            // Something may have changed after the last copy and before the restart.
            played = list.isEmpty() ? 1 : list.getFirst().at();
            try { Copies.deleteFolder(fresh()); } catch (IOException e) { LOG.warn("[Celine-backup] Could not delete what was left of a restore", e); }
        });
        CLOCK.scheduleWithFixedDelay(CelineBackup::check, CHECK, CHECK, TimeUnit.MILLISECONDS);
        CLOCK.scheduleWithFixedDelay(CelineBackup::refresh, 60, 60, TimeUnit.SECONDS);
        Web.start(FILE.resolveSibling("celine-panel.json"), CelineBackup::state, CelineBackup::type);
        PublicWeb.start(PUBLIC, CelineBackup::state, CelineBackup::type);
        Settings s = settings;
        LOG.info("[Celine-backup] {}. They are kept in {}", s.intervalMinutes == 0 ? "Backups only when asked, with /backup start" : "A backup every " + s.intervalMinutes + " minutes" + (s.onlyIfPlayed ? " if somebody plays" : ""), folder());
    }

    public static void tick() { Bar.tick(server); }

    /** The game saves everything when it stops, so a copy being made would mix two moments. */
    public static void stopping() {
        stopping = cancelled = true;
        CLOCK.shutdownNow();
        WORKER.shutdown();
        try {
            if (!WORKER.awaitTermination(30, TimeUnit.SECONDS)) LOG.warn("[Celine-backup] The backup did not stop in time");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static List<String> dimensions() {
        List<String> out = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) out.add(level.dimension().identifier().toString());
        return out;
    }

    static Settings settings() { return settings; }
    static List<Copies.Copy> list() { return list; }
    static Work work() { return work; }
    static long next() { return next; }
    /** Whether the server starts by itself after going back to a copy. */
    static boolean again() { return WINDOWS && settings.startAgain && COMMAND != null && MOD != null; }
    static String error() {
        String other = taken;
        return broken != null ? broken : other != null ? tr("the folder of the backups is of another server, {0}. Choose another one", other) : failure;
    }
    static Path folder() { return GAME.resolve(settings.folder).normalize(); }

    private static Path world() throws IOException { return server.getWorldPath(LevelResource.ROOT).toRealPath(); }
    /** Next to the world, so that putting it in its place is only a rename. */
    private static Path fresh() throws IOException {
        Path world = world();
        return world.resolveSibling(world.getFileName() + ".restoring");
    }

    static void refresh() {
        try {
            Path folder = folder();
            taken = Copies.claim(folder, GAME);
            list = taken == null ? Copies.list(folder) : List.of();
            Path disk = folder;
            while (disk != null && !Files.exists(disk)) disk = disk.getParent();
            if (disk != null) free = Math.round(Files.getFileStore(disk).getUsableSpace() * 10.0 / Copies.GB) / 10.0;
        } catch (IOException | RuntimeException e) {
            LOG.warn("[Celine-backup] Could not look in the folder of the backups", e);
        }
    }

    private static void check() {
        try {
            long now = System.currentTimeMillis();
            Settings s = settings;
            if (played == 0 && server.getPlayerCount() > 0) played = now;
            if (s.intervalMinutes == 0 || broken != null || taken != null || s.onlyIfPlayed && played == 0) { next = 0; return; }
            long last = list.isEmpty() ? 0 : list.getFirst().at();
            next = Math.max(Math.max((s.onlyIfPlayed ? Math.max(last, played) : last) + s.intervalMinutes * MINUTE, started + 2 * MINUTE), retry);
            if (now >= next && !BUSY.get()) server.execute(() -> start(true, null, null));
        } catch (RuntimeException e) {
            LOG.error("[Celine-backup] The clock failed", e);
        }
    }

    /** To the console, and to the player who asked for it. */
    private static void tell(CommandSourceStack who, String text) {
        LOG.info("[Celine-backup] {}", text);
        if (who != null && who.getEntity() != null && !stopping) server.execute(() -> who.sendSuccess(() -> Component.literal(text), false));
    }

    private static void failed(CommandSourceStack who, String what, Throwable e) {
        failure = what + ": " + (e.getMessage() == null ? e.toString() : e.getMessage());
        LOG.error("[Celine-backup] {}", what, e);
        if (who != null && who.getEntity() != null && !stopping) server.execute(() -> who.sendFailure(Component.literal(failure)));
    }

    private static void outside(Path folder) throws IOException {
        if (folder.startsWith(world()) || folder.startsWith(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize())) throw new IOException(tr("the backups cannot be inside of the world"));
    }

    /** Changes where the copies are kept, if it is possible to write there. Not on the server's thread: it may be a slow disk. */
    static void moveTo(String asked, CommandSourceStack who) {
        // Windows copies the paths with quotes.
        String path = asked.strip().replaceAll("^\"(.*)\"$", "$1").strip();
        CLOCK.execute(() -> {
            try {
                Path before = folder(), to = GAME.resolve(path).normalize();
                outside(to);
                Copies.tryOut(to);
                String other = Copies.claim(to, GAME);
                if (other != null) throw new IOException(tr("that folder is of another server, {0}", other));
                String wrong = change(s -> s.folder = path);
                if (wrong != null) throw new IOException(wrong);
                failure = null;
                refresh();
                tell(who, to.equals(before) ? tr("The backups are kept in {0}", to) : tr("The backups are kept in {0}. Those that were in {1} stay there", to, before));
            } catch (IOException | RuntimeException e) {
                failed(who, tr("Could not use {0}", path), e);
            }
        });
    }

    /** On the server's thread. False if there is something else going on. */
    static boolean start(boolean auto, String note, CommandSourceStack who) {
        if (stopping || !BUSY.compareAndSet(false, true)) return false;
        cancelled = false;
        Map<ServerLevel, Boolean> before = new java.util.HashMap<>();
        try {
            long at = System.currentTimeMillis();
            Settings s = settings;
            Path world = world(), folder = folder(), zip = folder.resolve(Copies.name(at, auto, note));
            outside(folder);
            if (taken != null) throw new IOException(error());
            List<String> skipped = Stream.concat(dimensions().stream().filter(d -> !s.copies(d)).map(d -> "dimensions/" + d.replace(':', '/')), s.excluded().stream()).toList();
            work = new Work("copying", zip.getFileName().toString(), 0, 0);
            server.saveEverything(true, true, true);
            // As with /save-off: the map must not change while it is copied.
            for (ServerLevel level : server.getAllLevels()) { before.put(level, level.noSave); level.noSave = true; }
            boolean playing = server.getPlayerCount() > 0;
            LOG.info("[Celine-backup] Backing up the world. It was saved in {} ms", System.currentTimeMillis() - at);
            String version = server.getServerVersion();
            WORKER.execute(() -> {
                try {
                    Copies.make(world, skipped, version, zip, s.compression, s.minFreeGB * Copies.GB, CelineBackup::progress);
                    played = playing ? at : 0;
                    retry = 0;
                    failure = null;
                    refresh();
                    tell(who, tr("Backup made: {0}, {1} in {2} s", zip.getFileName(), Copies.size(Files.size(zip)), (System.currentTimeMillis() - at + 500) / 1000));
                    prune();
                } catch (CancellationException e) {
                    if (auto) retry = System.currentTimeMillis() + s.intervalMinutes * MINUTE;
                    tell(who, tr("The backup was cancelled"));
                } catch (Exception | OutOfMemoryError e) {
                    retry = System.currentTimeMillis() + 10 * MINUTE;
                    failed(who, tr("The backup failed"), e);
                } finally {
                    if (!stopping) server.execute(() -> resume(before));
                }
            });
            return true;
        } catch (IOException | RuntimeException e) {
            retry = System.currentTimeMillis() + 10 * MINUTE;
            failed(who, tr("The backup failed"), e);
            resume(before);
            return true;
        }
    }

    private static void resume(Map<ServerLevel, Boolean> before) {
        // When it is stopping the game has to save everything.
        if (!stopping) before.forEach((level, off) -> { if (!off) level.noSave = false; });
        work = null;
        BUSY.set(false);
    }

    private static void progress(long done, long total) {
        if (cancelled) throw new CancellationException();
        Work now = work;
        if (now != null) work = new Work(now.kind(), now.name(), done, total);
    }

    private static void prune() {
        for (Copies.Copy c : Copies.extra(list, settings, System.currentTimeMillis())) {
            try {
                Files.deleteIfExists(folder().resolve(c.name()));
                LOG.info("[Celine-backup] Deleted the old {}", c.name());
            } catch (IOException e) {
                LOG.warn("[Celine-backup] Could not delete {}", c.name(), e);
            }
        }
        refresh();
    }

    /** Only one of ours: no other file can be reached by its name. */
    private static boolean exists(String name) {
        return Copies.parse(name, 0) != null && Files.isRegularFile(folder().resolve(name));
    }

    /** Returns what is wrong, or null. */
    static String delete(String name, CommandSourceStack who) {
        if (!exists(name)) return tr("There is no backup called {0}", name);
        Work now = work;
        if (now != null && now.name().equals(name)) return tr("That backup is being used");
        CLOCK.execute(() -> {
            try {
                Files.deleteIfExists(folder().resolve(name));
                refresh();
                tell(who, tr("Deleted {0}", name));
            } catch (IOException e) {
                failed(who, tr("Could not delete {0}", name), e);
            }
        });
        return null;
    }

    /** Prepares everything with the server running, and stops it. The world changes when it starts again. */
    static String restore(String name, CommandSourceStack who) {
        if (!exists(name)) return tr("There is no backup called {0}", name);
        if (stopping || !BUSY.compareAndSet(false, true)) return tr("Something else is going on. See /backup");
        cancelled = false;
        work = new Work("opening", name, 0, 0);
        Path zip = folder().resolve(name);
        LOG.info("[Celine-backup] Opening {} to go back to it", name);
        WORKER.execute(() -> {
            Path fresh = null;
            try {
                Path world = world();
                fresh = fresh();
                Copies.deleteFolder(fresh);
                Copies.About about = Copies.open(zip, fresh, settings.minFreeGB * Copies.GB, CelineBackup::progress);
                List<String> plan = again() ? Again.plan(MOD, COMMAND) : null;
                long leave = System.currentTimeMillis() + GOODBYE;
                work = new Work("leaving", name, leave, 0);
                String text = plan != null ? tr("The server restarts in {0} seconds to go back to the backup {1}", GOODBYE / 1000, name) : tr("The server closes in {0} seconds to go back to the backup {1}", GOODBYE / 1000, name);
                LOG.info("[Celine-backup] {}. To stop it, /backup cancel", text);
                server.execute(() -> server.getPlayerList().broadcastSystemMessage(Component.literal(text), false));
                while (System.currentTimeMillis() < leave) {
                    if (cancelled) throw new CancellationException();
                    Thread.sleep(100);
                }
                Path old = world.resolveSibling(world.getFileName() + "-before-" + Copies.stamp(System.currentTimeMillis()));
                Swap swap = new Swap(name, world.toString(), fresh.toString(), old.toString(), about.skipped());
                server.execute(() -> leave(swap, plan));
            } catch (Exception e) {
                try { if (fresh != null) Copies.deleteFolder(fresh); } catch (IOException left) { LOG.warn("[Celine-backup] Could not delete {}", fresh, left); }
                if (e instanceof CancellationException || e instanceof InterruptedException) tell(who, tr("The world stays as it is"));
                else failed(who, tr("Could not open the backup"), e);
                work = null;
                BUSY.set(false);
            }
        });
        return null;
    }

    private static void leave(Swap swap, List<String> plan) {
        try {
            if (cancelled) throw new IOException(tr("it was cancelled"));
            swap.order(SWAP);
            if (plan != null) {
                // At the very end: if closing goes wrong, nothing else starts.
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try { new ProcessBuilder(plan).inheritIO().start(); } catch (IOException | RuntimeException e) { System.out.println("[Celine-backup] Could not start the server again: " + e); }
                }, "Celine-backup again"));
                LOG.info("[Celine-backup] Closing, to start again in {}", swap.copy());
            } else LOG.info("[Celine-backup] Closing. Start the server again to play in {}", swap.copy());
            server.halt(false);
        } catch (IOException e) {
            failed(null, tr("Could not go back to the backup"), e);
            work = null;
            BUSY.set(false);
        }
    }

    /** The same as writing it in the console, where it stays written. From here only this command can be used. */
    private static void type(String command) {
        if (!command.equals("backup") && !command.startsWith("backup ")) return;
        server.execute(() -> {
            LOG.info("[Celine-backup] From the web: {}", command);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
        });
    }

    /** A link to the page of the copies, for whoever asks. It arrives later. */
    static void web(Consumer<String> link, Consumer<String> wrong, Consumer<String> first) {
        try {
            String address = PublicWeb.link(PUBLIC, CelineBackup::state, CelineBackup::type, l -> server.execute(() -> link.accept(l)), w -> server.execute(() -> wrong.accept(w)));
            if (address != null) first.accept(address);
        } catch (Exception e) {
            wrong.accept(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** False if it was already off. */
    static boolean webOff() throws IOException { return PublicWeb.off(PUBLIC); }

    /** False if there was nothing to cancel. */
    static boolean cancel() {
        if (work == null) return false;
        cancelled = true;
        return true;
    }

    private static String state() {
        List<Copies.Copy> all = list;
        Settings s = settings;
        return GSON.toJson(new State(FabricLoader.getInstance().getModContainer("celine-backup").map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse(""),
            work, next, s.intervalMinutes > 0 && s.onlyIfPlayed && played == 0, error(), again(), folder().toString(), s, free, all.stream().limit(MOST_IN_THE_WEB).toList(), Math.max(0, all.size() - MOST_IN_THE_WEB)));
    }
}
