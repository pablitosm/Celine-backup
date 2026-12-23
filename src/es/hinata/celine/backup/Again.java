package es.hinata.celine.backup;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starts the server again in Windows after going back to a copy. A server cannot start itself while it is closing,
 * because both would want the world and the port: a tiny Java stays behind and waits for the old one to end.
 * If a .bat in a window started it, that same .bat is opened again and the old window is closed, so that everything
 * is as if the owner had done it. It is only used by the restore, never by /stop.
 */
final class Again {
    private static final int LONGEST_WAIT = 10, SETTLES = 3, BUSY = 15;
    /** A cmd that was opened for one .bat, as a double click does: it has nothing else to do afterwards. */
    private static final Pattern BAT = Pattern.compile("(?i)\"?([^\"]*cmd(?:\\.exe)?)\"?\\s+(/c\\s.*\\.(?:bat|cmd)\\b.*)");
    private static final String OPEN = "$f=$env:CELINE_FILE;$a=$env:CELINE_ARGS;$d=$env:CELINE_DIR;$env:CELINE_FILE=$null;$env:CELINE_ARGS=$null;$env:CELINE_DIR=$null;Start-Process -FilePath $f -ArgumentList $a -WorkingDirectory $d";

    private Again() {}

    /** The parts of the command of a cmd that only runs a .bat, or null. */
    static String[] bat(String command) {
        Matcher m = BAT.matcher(command == null ? "" : command.strip());
        return m.matches() ? new String[] {m.group(1), m.group(2)} : null;
    }

    /** How this server was started, or null if it cannot be known for sure. */
    static List<String> command() {
        String java = ProcessHandle.current().info().command().orElse(null), started = System.getProperty("sun.java.command", "");
        if (java == null) return null;
        // Only the usual way: java <options> -jar <file> <words>. The name of the file may have spaces.
        for (int end = started.indexOf(".jar"); end >= 0; end = started.indexOf(".jar", end + 1)) {
            String jar = started.substring(0, end + 4), rest = started.substring(end + 4);
            if (!rest.isEmpty() && rest.charAt(0) != ' ' || !Files.isRegularFile(Path.of(jar))) continue;
            List<String> out = new ArrayList<>(List.of(java));
            out.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
            out.addAll(List.of("-jar", jar));
            if (!rest.isBlank()) out.addAll(List.of(rest.strip().split(" +")));
            return out;
        }
        return null;
    }

    private static Process powershell(String script, String... with) throws IOException {
        ProcessBuilder p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script);
        for (int i = 0; i < with.length; i += 2) p.environment().put(with[i], with[i + 1]);
        return p.redirectErrorStream(true).start();
    }

    /** What to give to the one that waits. It asks Windows, so it takes a moment. */
    static List<String> plan(Path mod, List<String> command) {
        boolean window = System.console() != null && System.console().isTerminal();
        long parent = ProcessHandle.current().parent().map(ProcessHandle::pid).orElse(0L);
        String[] bat = null;
        try {
            Process asked = powershell("[Console]::OutputEncoding=[Text.Encoding]::UTF8;(Get-CimInstance Win32_Process -Filter 'ProcessId=" + parent + "').CommandLine");
            asked.getOutputStream().close();
            bat = bat(new String(asked.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            CelineBackup.LOG.warn("[Celine-backup] Could not find out what started the server", e);
        }
        List<String> all = new ArrayList<>(List.of(command.getFirst(), "-Xmx32m", "-XX:+UseSerialGC", "-cp", mod.toString(), Again.class.getName(),
            Long.toString(ProcessHandle.current().pid()), Long.toString(bat == null ? 0 : parent), window ? "window" : "here"));
        // Without quotes of its own: they are lost on the way.
        all.add(window && bat != null ? hex(bat[0]) : "-");
        all.add(window && bat != null ? hex(bat[1]) : "-");
        all.addAll(command);
        return all;
    }

    private static String hex(String text) { return java.util.HexFormat.of().formatHex(text.getBytes(StandardCharsets.UTF_8)); }
    private static String text(String hex) { return new String(java.util.HexFormat.of().parseHex(hex), StandardCharsets.UTF_8); }

    public static void main(String[] args) throws Exception {
        var old = ProcessHandle.of(Long.parseLong(args[0]));
        if (old.isPresent()) old.get().onExit().get(LONGEST_WAIT, TimeUnit.MINUTES);
        ProcessHandle shell = ProcessHandle.of(Long.parseLong(args[1])).orElse(null);
        if (shell != null && startsItself(shell)) return;
        System.out.println("[Celine-backup] Starting the server again");
        List<String> command = List.of(args).subList(5, args.length);
        if (args[2].equals("here")) {
            new ProcessBuilder(command).inheritIO().start();
            return;
        }
        boolean bat = !args[3].equals("-");
        String file = bat ? text(args[3]) : command.getFirst(), words = bat ? text(args[4]) : quoted(command.subList(1, command.size()));
        Process open = powershell(OPEN, "CELINE_FILE", file, "CELINE_ARGS", words, "CELINE_DIR", System.getProperty("user.dir"));
        open.getOutputStream().close();
        String said = new String(open.getInputStream().readAllBytes());
        if (open.waitFor() != 0 || !said.isBlank()) System.out.println("[Celine-backup] Could not start the server again: " + said);
        // It would stay in its "press a key", with nothing left to do.
        else if (bat && shell != null && shell.isAlive()) shell.destroyForcibly();
    }

    /** Whether the .bat has a loop of its own, and so there is already another server. */
    private static boolean startsItself(ProcessHandle shell) throws InterruptedException {
        for (int i = 0; i < BUSY && shell.isAlive(); i++) {
            Thread.sleep(1_000);
            List<String> now = shell.children().map(c -> c.info().command().orElse("").toLowerCase()).filter(c -> !c.endsWith("conhost.exe")).toList();
            if (now.stream().anyMatch(c -> c.matches(".*javaw?\\.exe"))) return true;
            if (now.isEmpty() && i + 1 >= SETTLES) return false;
        }
        return false;
    }

    /** As Windows expects it in one line. */
    static String quoted(List<String> words) {
        StringBuilder out = new StringBuilder();
        for (String w : words) {
            if (!out.isEmpty()) out.append(' ');
            out.append(w.isEmpty() || w.matches(".*[\\s\"].*") ? '"' + w.replaceAll("(\\\\*)\"", "$1$1\\\\\"").replaceAll("(\\\\+)$", "$1$1") + '"' : w);
        }
        return out.toString();
    }
}
