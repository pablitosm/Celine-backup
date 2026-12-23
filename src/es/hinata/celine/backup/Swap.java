package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Puts a restored world in the place of the current one, when the server starts and
 * before it opens the world. Everything is a rename in the same disk, and each step looks at
 * what is already done, so that a power cut in the middle is finished the next time.
 */
record Swap(String copy, String world, String fresh, String old, List<String> skipped) {
    private static final Gson GSON = new Gson();

    void order(Path file) throws IOException {
        Path draft = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(draft, GSON.toJson(this));
        Files.move(draft, file);
    }

    /** Null if there was nothing to do. If it cannot, the world stays as it was and it throws. */
    static Swap run(Path file) throws IOException {
        if (!Files.exists(file)) return null;
        Swap s = GSON.fromJson(Files.readString(file), Swap.class);
        try {
            s.go();
        } catch (IOException | RuntimeException e) {
            try {
                s.undo();
            } catch (IOException | RuntimeException worse) {
                // Going on would make a new world where the old one should be.
                throw new IllegalStateException("The world is in " + s.old + " and could not be put back in " + s.world + ". Rename it by hand and start again", worse);
            }
            Files.delete(file);
            throw e;
        }
        Files.delete(file);
        return s;
    }

    private void go() throws IOException {
        Path world = Path.of(this.world), fresh = Path.of(this.fresh), old = Path.of(this.old);
        if (!Files.exists(fresh)) {
            if (Files.exists(old) && Files.exists(world)) return; // it was cut just before the end
            throw new IOException(tr("the restored world is not in {0}", fresh));
        }
        if (Files.exists(world)) {
            if (Files.exists(old)) throw new IOException(tr("{0} already exists", old));
            move(world, old);
        }
        for (String folder : skipped) if (Files.exists(old.resolve(folder)) && !Files.exists(fresh.resolve(folder))) move(old.resolve(folder), fresh.resolve(folder));
        move(fresh, world);
    }

    private void undo() throws IOException {
        Path world = Path.of(this.world), fresh = Path.of(this.fresh), old = Path.of(this.old);
        if (Files.exists(world)) return;
        for (String folder : skipped) if (Files.exists(fresh.resolve(folder)) && !Files.exists(old.resolve(folder))) move(fresh.resolve(folder), old.resolve(folder));
        move(old, world);
    }

    /** An antivirus may be looking at the folder for a moment. */
    private static void move(Path from, Path to) throws IOException {
        Files.createDirectories(to.toAbsolutePath().getParent());
        for (int tries = 1; ; tries++) {
            try {
                Files.move(from, to);
                return;
            } catch (IOException e) {
                if (tries == 10) throw e;
                try { Thread.sleep(500); } catch (InterruptedException stop) { throw e; }
            }
        }
    }
}
