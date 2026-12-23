package es.hinata.celine.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The files, without the game. */
final class CopiesTest {
    private static int failed;
    private static final long DAY = 86_400_000;

    private static void is(Object expected, Object got, String what) {
        if (expected.equals(got)) return;
        failed++;
        System.out.println("FAIL  " + what + ": expected " + expected + ", got " + got);
    }
    private interface Try { void run() throws Exception; }
    private static void fails(Try what, String why) {
        try { what.run(); } catch (Exception e) { return; }
        failed++;
        System.out.println("FAIL  it should not work: " + why);
    }
    private static void put(Path file, String text) throws IOException { Files.createDirectories(file.getParent()); Files.writeString(file, text); }
    private static String get(Path file) throws IOException { return Files.exists(file) ? Files.readString(file) : "nothing"; }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("celine-backup-test");
        try {
            again(); names(); limits(); settings(dir); copies(dir); damaged(dir); swaps(dir); busy(dir); folders(dir); words(Path.of(args[0]));
        } finally {
            Copies.deleteFolder(dir);
        }
        if (failed > 0) { System.out.println(failed + " failed"); System.exit(1); }
        System.out.println("The files are right");
    }

    private static void again() {
        for (String yes : List.of("C:\\WINDOWS\\system32\\cmd.exe /c \"\"Z:\\my server\\iniciar.bat\" \"", "\"C:\\Windows\\System32\\cmd.exe\" /C start.cmd", "cmd /c start-test.bat"))
            is(true, Again.bat(yes) != null, "a .bat: " + yes);
        is("/c \"\"Z:\\my server\\iniciar.bat\" \"", Again.bat("C:\\WINDOWS\\system32\\cmd.exe /c \"\"Z:\\my server\\iniciar.bat\" \"\r\n")[1], "its words stay the same");
        for (String no : List.of("cmd.exe", "C:\\Windows\\explorer.exe", "cmd /k start.bat", "powershell -File x.ps1", ""))
            is(true, Again.bat(no) == null, "not a .bat: " + no);
        is("-Xmx1G \"-Dx=a b\" -jar \"C:\\my server\\f.jar\" nogui", Again.quoted(List.of("-Xmx1G", "-Dx=a b", "-jar", "C:\\my server\\f.jar", "nogui")), "words with spaces");
    }

    private static void names() {
        long now = System.currentTimeMillis() / 1000 * 1000;
        String name = Copies.name(now, false, "  antes del Wíther / 2 ");
        is(true, name.endsWith("_manual_antes-del-Wíther-2.zip"), "a note in the name: " + name);
        is(new Copies.Copy(name, now, 5, false, "antes-del-Wíther-2"), Copies.parse(name, 5), "the name is read back");
        is(true, Copies.parse(Copies.name(now, true, null), 1).auto(), "automatic");
        is(true, Copies.parse(Copies.name(now, false, "../../etc"), 1) != null, "a strange note is cleaned");
        for (String bad : List.of("../2026-01-01_000000_auto.zip", "2026-01-01_000000_auto.zip.part", "2026-13-01_000000_auto.zip", "world.zip", "2026-01-01_000000_auto_a/b.zip"))
            is(true, Copies.parse(bad, 1) == null, "not ours: " + bad);
    }

    private static void limits() {
        long now = System.currentTimeMillis();
        List<Copies.Copy> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) all.add(new Copies.Copy("a" + i, now - i * DAY, 2 * Copies.GB, i != 1, null)); // a1 is by hand
        Settings s = new Settings();
        is(0, Copies.extra(all, s, now).size(), "ten fit");
        s.keep = 2;
        is("[a3, a4, a5]", Copies.extra(all, s, now).stream().map(Copies.Copy::name).toList().toString(), "two stay, and the one by hand");
        s.keep = 0; s.maxDays = 3;
        is("[a4, a5]", Copies.extra(all, s, now).stream().map(Copies.Copy::name).toList().toString(), "by age");
        s.maxDays = 0; s.maxGB = 1;
        is("[a2, a3, a4, a5]", Copies.extra(all, s, now).stream().map(Copies.Copy::name).toList().toString(), "the newest stays even if it is too big");
        s.maxGB = 0;
        is(0, Copies.extra(all, s, now).size(), "without limits");
    }

    private static void settings(Path dir) throws Exception {
        Path file = dir.resolve("config/celine-backup.json");
        is(60, Settings.read(file).intervalMinutes, "without a file");
        put(file, "{\"intervalMinutes\": 30, \"dimensions\": {\"minecraft:the_end\": false}}");
        Settings s = Settings.read(file);
        is("30 10 false true", s.intervalMinutes + " " + s.keep + " " + s.copies("minecraft:the_end") + " " + s.copies("minecraft:the_nether"), "part of a file");
        s.keep = 4;
        s.save(file);
        is("30 4", Settings.read(file).intervalMinutes + " " + Settings.read(file).keep, "saved");
        for (String bad : List.of("{", "", "{\"intervalMinutes\": 1}", "{\"keep\": -1}", "{\"compression\": 12}", "{\"folder\": \"\"}", "{\"minFreeGB\": -1}", "{\"language\": \"xx\"}", "{\"language\": null}", "{\"progressBar\": \"x\"}", "{\"progressBar\": null}", "{\"exclude\": [\"../x\"]}", "{\"exclude\": [\"C:/x\"]}", "{\"exclude\": [\"/x\"]}", "{\"exclude\": [\"level.dat\"]}", "{\"exclude\": [\"\"]}", "{\"keep\": \"many\"}")) {
            put(file, bad);
            fails(() -> Settings.read(file), "settings " + bad);
        }
    }

    private static Path world(Path at, String mark) throws IOException {
        put(at.resolve("level.dat"), mark);
        put(at.resolve("session.lock"), "x");
        put(at.resolve("players/data/a.dat"), mark);
        for (String d : List.of("overworld", "the_nether", "the_end")) put(at.resolve("dimensions/minecraft/" + d + "/region/r.0.0.mca"), mark + d);
        put(at.resolve("dimensions/minecraft/the_nether_2/region/r.0.0.mca"), mark);
        return at;
    }

    private static final String NETHER = "dimensions/minecraft/the_nether";

    private static void copies(Path dir) throws Exception {
        Path world = world(dir.resolve("copies/world"), "one "), folder = dir.resolve("copies/zips"), zip = folder.resolve(Copies.name(System.currentTimeMillis(), true, null));
        byte[] big = new byte[3_000_000];
        new Random(1).nextBytes(big);
        Files.write(world.resolve("dimensions/minecraft/overworld/region/r.1.0.mca"), big);
        Copies.make(world, List.of(NETHER), "test", zip, 1, 0, (a, b) -> {});
        is(1, Copies.list(folder).size(), "in the list");
        Path out = dir.resolve("copies/out");
        is(List.of(NETHER), Copies.open(zip, out, 0, (a, b) -> {}).skipped(), "it says what is missing");
        is("one ", get(out.resolve("players/data/a.dat")), "the players");
        is("one the_end", get(out.resolve("dimensions/minecraft/the_end/region/r.0.0.mca")), "a dimension");
        is("nothing", get(out.resolve(NETHER + "/region/r.0.0.mca")), "the one left out");
        is("one ", get(out.resolve("dimensions/minecraft/the_nether_2/region/r.0.0.mca")), "one with a similar name");
        is("nothing", get(out.resolve("session.lock")), "the lock");
        is(true, java.util.Arrays.equals(big, Files.readAllBytes(out.resolve("dimensions/minecraft/overworld/region/r.1.0.mca"))), "a big file");
        Path other = folder.resolve("2026-01-01_000000_auto.zip");
        fails(() -> Copies.make(world, List.of(), "test", other, 1, 0, (a, b) -> { if (a > 0) throw new CancellationException(); }), "cancelled");
        try (var left = Files.list(folder)) { is(1L, left.count(), "a cancelled copy leaves nothing"); }
        fails(() -> Copies.make(dir, List.of(), "test", other, 1, 0, (a, b) -> {}), "a folder that is not a world");
    }

    private static void damaged(Path dir) throws Exception {
        Path world = world(dir.resolve("damaged/world"), "a long text to damage "), zip = dir.resolve("damaged/2026-01-01_000000_auto.zip");
        Copies.make(world, List.of(), "test", zip, 0, 0, (a, b) -> {});
        byte[] all = Files.readAllBytes(zip);
        int at = new String(all, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("a long text to damage");
        all[at] ^= 1;
        Files.write(zip, all);
        fails(() -> Copies.open(zip, dir.resolve("damaged/out"), 0, (a, b) -> {}), "a damaged file");
        Path evil = dir.resolve("damaged/2026-01-02_000000_auto.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(evil))) {
            for (String[] e : new String[][] {{"celine-backup.json", "{\"format\":1,\"skipped\":[]}"}, {"world/level.dat", "x"}, {"world/../../escaped", "x"}}) {
                out.putNextEntry(new ZipEntry(e[0]));
                out.write(e[1].getBytes());
                out.closeEntry();
            }
        }
        fails(() -> Copies.open(evil, dir.resolve("damaged/out2"), 0, (a, b) -> {}), "a file outside");
        is("nothing", get(dir.resolve("escaped")) + get(dir.resolve("damaged/escaped")).replace("nothing", ""), "nothing is written outside");
    }

    /** Every text of the code is in every language, with the same gaps. */
    private static void words(Path src) throws Exception {
        java.util.Set<String> used = new java.util.TreeSet<>();
        try (var files = Files.walk(src)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                java.util.regex.Pattern.compile("\\btr\\(\"([^\"]*)\"").matcher(Files.readString(file)).results().forEach(m -> used.add(m.group(1)));
            }
        }
        is(true, used.size() > 50, "the texts are found");
        for (String language : Words.LANGUAGES) {
            if (language.equals("en")) continue;
            java.util.Map<String, String> words = Words.read(language);
            is(used.toString(), new java.util.TreeSet<>(words.keySet()).toString(), "the texts of " + language);
            words.forEach((text, said) -> is(gaps(text), gaps(said), language + ": " + text));
        }
        Words.use("es");
        is("Borrada {0} y {1}", Words.tr("Deleted {0}", "{0} y {1}"), "what is filled in is not filled again");
        Words.use("en");
        is("Deleted x", Words.tr("Deleted {0}", "x"), "English");
    }

    private static String gaps(String text) {
        return java.util.regex.Pattern.compile("\\{\\d}").matcher(text).results().map(java.util.regex.MatchResult::group).sorted().toList().toString();
    }

    private static void folders(Path dir) throws Exception {
        Path mine = Files.createDirectories(dir.resolve("folders/mine")), other = Files.createDirectories(dir.resolve("folders/other")), zips = dir.resolve("folders/zips");
        Copies.tryOut(zips);
        is(true, Copies.claim(zips, other) == null && Copies.claim(zips, other) == null, "the first server keeps the folder");
        is(other.toString(), Copies.claim(zips, mine), "another one cannot use it");
        Files.delete(other);
        is(true, Copies.claim(zips, mine) == null, "unless the first is gone");
        put(zips.resolve("2026-01-01_000000_auto.zip.part"), "x");
        put(zips.resolve("holidays.zip.part"), "x");
        Copies.clean(zips);
        is("nothing x", get(zips.resolve("2026-01-01_000000_auto.zip.part")) + " " + get(zips.resolve("holidays.zip.part")), "only our halves are deleted");
        put(dir.resolve("folders/file"), "x");
        fails(() -> Copies.tryOut(dir.resolve("folders/file")), "a file is not a folder");
        Path world = world(dir.resolve("folders/world"), "x"), zip = dir.resolve("folders/2026-01-01_000000_auto.zip"), out = dir.resolve("folders/out");
        put(world.resolve("data/map/tile.png"), "x");
        put(world.resolve("data/big.sqlite"), "x");
        put(world.resolve("data/big.sqlite2"), "x");
        Settings s = new Settings();
        s.exclude = List.of("data\\map\\", "data/big.sqlite");
        Copies.make(world, s.excluded(), "test", zip, 1, 0, (a, b) -> {});
        Copies.open(zip, out, 0, (a, b) -> {});
        is("nothing nothing x", get(out.resolve("data/map/tile.png")) + " " + get(out.resolve("data/big.sqlite")) + " " + get(out.resolve("data/big.sqlite2")), "what is excluded");
        fails(() -> Copies.make(world, List.of(), "test", dir.resolve("folders/2026-01-02_000000_auto.zip"), 1, Long.MAX_VALUE / 2, (a, b) -> {}), "without enough free space");
    }

    /** Leaves the swap cut at each step, as after a power cut, and finishes it. */
    private static void swaps(Path dir) throws Exception {
        for (int cut = 0; cut <= 3; cut++) {
            Path base = dir.resolve("swap" + cut), world = world(base.resolve("world"), "now "), fresh = world(base.resolve("world.restoring"), "then "), old = base.resolve("world-before"), file = base.resolve("order.json");
            Copies.deleteFolder(fresh.resolve(NETHER));
            new Swap("x.zip", world.toString(), fresh.toString(), old.toString(), List.of(NETHER)).order(file);
            if (cut > 0) Files.move(world, old);
            if (cut > 1) Files.move(old.resolve(NETHER), fresh.resolve(NETHER));
            if (cut > 2) Files.move(fresh, world);
            Swap.run(file);
            is("then  now ", get(world.resolve("level.dat")) + " " + get(old.resolve("level.dat")), "the worlds change places, cut " + cut);
            is("now the_nether", get(world.resolve(NETHER + "/region/r.0.0.mca")), "what the copy did not have stays, cut " + cut);
            is(false, Files.exists(file) || Files.exists(fresh), "nothing is left, cut " + cut);
            is(true, Swap.run(file) == null, "only once, cut " + cut);
        }
        Path base = dir.resolve("swapless"), world = world(base.resolve("world"), "now "), file = base.resolve("order.json");
        new Swap("x.zip", world.toString(), base.resolve("missing").toString(), base.resolve("old").toString(), List.of()).order(file);
        fails(() -> Swap.run(file), "without a restored world");
        is("now ", get(world.resolve("level.dat")), "the world stays");
        is(false, Files.exists(file), "it does not try again");
    }

    /** A map file that is written while it is copied, as the game does: first the chunk and then the header. */
    private static void busy(Path dir) throws Exception {
        Path world = world(dir.resolve("busy/world"), "x"), map = world.resolve("dimensions/minecraft/overworld/region/r.0.0.mca");
        int sector = 4096, sectors = 400;
        byte[] first = new byte[sector * sectors];
        first[3] = 2; // the chunk is in sector 2, filled with zeros, as its number says
        Files.write(map, first);
        boolean[] end = {false};
        Thread writer = new Thread(() -> {
            try (var out = new java.io.RandomAccessFile(map.toFile(), "rw")) {
                Random random = new Random(2);
                byte[] chunk = new byte[sector];
                for (int n = 1, at = 2; !end[0]; n++) {
                    int to;
                    do to = 2 + random.nextInt(sectors - 2); while (to == at);
                    java.util.Arrays.fill(chunk, (byte) n);
                    out.seek((long) to * sector);
                    out.write(chunk);
                    out.seek(0);
                    out.write(new byte[] {0, 0, (byte) (to >> 8), (byte) to, (byte) n});
                    at = to;
                    Thread.sleep(0, 200_000);
                }
            } catch (Exception e) { e.printStackTrace(); }
        });
        writer.start();
        try {
            for (int i = 0; i < 20; i++) {
                Path zip = dir.resolve("busy/zips/2026-01-01_0000" + (10 + i) + "_auto.zip"), out = dir.resolve("busy/out" + i);
                Copies.make(world, List.of(), "test", zip, 1, 0, (a, b) -> {});
                Copies.open(zip, out, 0, (a, b) -> {});
                byte[] got = Files.readAllBytes(out.resolve("dimensions/minecraft/overworld/region/r.0.0.mca"));
                int at = (got[2] & 255) << 8 | got[3] & 255;
                boolean whole = true;
                for (int k = 0; k < sector; k++) whole &= got[at * sector + k] == got[4];
                is(true, whole, "the chunk is whole, time " + i);
            }
        } finally {
            end[0] = true;
            writer.join();
        }
    }
}
