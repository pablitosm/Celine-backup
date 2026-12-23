package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Shows the copies in a web for any server, and hears what is pressed there. Off until somebody asks for it with /backup web:
 * then it makes its file, with a key that only this server has. It sends the list of the copies, never a copy.
 * It asks the web every few seconds, so no port has to be open.
 */
final class PublicWeb implements Runnable {
    record Settings(String address, String key) {}
    /** Somebody waiting for a link: who gets it, and who is told what went wrong. */
    private record Asked(Consumer<String> link, Consumer<String> wrong) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String ADDRESS = "https://celine.hinata.es/backups";
    private static PublicWeb now;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String address, key;
    private final Supplier<String> state;
    private final Consumer<String> command;
    private Asked asked;
    private boolean off, told;

    private PublicWeb(Settings s, Supplier<String> state, Consumer<String> command) {
        this.address = s.address();
        this.key = s.key();
        this.state = state;
        this.command = command;
    }

    /** Only if it was turned on before. */
    static synchronized void start(Path file, Supplier<String> state, Consumer<String> command) {
        if (!Files.exists(file)) return;
        try {
            open(file, state, command);
        } catch (Exception e) {
            CelineBackup.LOG.error("[Celine-backup] The web is off: {} is not right ({})", file, e.toString());
        }
    }

    private static void open(Path file, Supplier<String> state, Consumer<String> command) throws Exception {
        Settings s = GSON.fromJson(Files.readString(file), Settings.class);
        if (s == null || s.address() == null || s.key() == null || !s.key().matches("[0-9a-f]{64}")) throw new IOException("the address or the key is missing");
        URI uri = URI.create(s.address());
        // The key opens the copies, so it only travels encrypted or inside this machine.
        if (!"https".equals(uri.getScheme()) && !("http".equals(uri.getScheme()) && InetAddress.getByName(uri.getHost()).isLoopbackAddress())) throw new IOException("the address must start with https://");
        now = new PublicWeb(s, state, command);
        Thread thread = new Thread(now, "Celine-backup public web");
        thread.setDaemon(true);
        thread.start();
    }

    /** Asks for a link that opens the page, and turns the web on if it was off. Returns its address if so, or null. */
    static synchronized String link(Path file, Supplier<String> state, Consumer<String> command, Consumer<String> link, Consumer<String> wrong) throws Exception {
        boolean first = !Files.exists(file);
        if (first) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            Files.writeString(file, GSON.toJson(new Settings(ADDRESS, HexFormat.of().formatHex(random))));
            try {
                Files.setPosixFilePermissions(file, Set.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException windows) {}
        }
        if (now == null) open(file, state, command);
        synchronized (now) {
            // Each link replaces the one before.
            now.asked = new Asked(link, wrong);
            now.notifyAll();
        }
        return first ? now.address : null;
    }

    /** Forgets the key: whoever had the page open loses it. False if it was off. */
    static synchronized boolean off(Path file) throws IOException {
        boolean was = Files.deleteIfExists(file) || now != null;
        if (now != null) synchronized (now) {
            now.off = true;
            now.notifyAll();
        }
        now = null;
        return was;
    }

    private HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create(address + "/mod" + path)).timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + key)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public void run() {
        String sent = null;
        while (true) {
            long wait = 10;
            String wrong = null;
            try {
                String text = state.get();
                HttpResponse<String> answer = post("", text.equals(sent) ? "" : text);
                if (answer.statusCode() == 200) {
                    sent = text;
                    JsonObject said = GSON.fromJson(answer.body(), JsonObject.class);
                    wait = Math.clamp(said.get("wait").getAsLong(), 1, 60);
                    if (!told) CelineBackup.LOG.info("[Celine-backup] Connected to {}", address);
                    told = true;
                    synchronized (this) { if (off) return; }
                    for (JsonElement one : said.getAsJsonArray("commands")) command.accept(one.getAsString());
                    give();
                } else {
                    // The web was restarted and does not remember: everything again.
                    wait = answer.statusCode() == 409 && sent != null ? 1 : 30;
                    if (wait > 1) wrong = answer.statusCode() == 503 ? tr("it is full, try again later") : "HTTP " + answer.statusCode();
                    sent = null;
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException e) {
                wrong = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            Asked failed = null;
            synchronized (this) {
                if (wrong != null) {
                    failed = asked;
                    asked = null;
                    if (told) CelineBackup.LOG.info("[Celine-backup] Lost {}; trying again every few seconds", address);
                    told = false;
                }
            }
            if (failed != null) failed.wrong().accept(wrong);
            synchronized (this) {
                try { if (!off && asked == null) wait(wait * 1000); } catch (InterruptedException e) { return; }
                if (off) return;
            }
        }
    }

    private void give() throws IOException, InterruptedException {
        Asked who;
        synchronized (this) { who = asked; }
        if (who == null) return;
        HttpResponse<String> answer = post("/link", "");
        String link = answer.statusCode() == 200 ? GSON.fromJson(answer.body(), JsonObject.class).get("link").getAsString() : "";
        if (!link.matches("[0-9a-f]{64}")) throw new IOException("HTTP " + answer.statusCode());
        synchronized (this) { if (asked == who) asked = null; }
        who.link().accept(address + "#entrar=" + link);
    }
}
