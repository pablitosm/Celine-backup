package es.hinata.celine.backup;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Shows the copies in the Celine web, and hears what is pressed there. It needs the file that says where the web is,
 * config/celine-panel.json, but not the mod Celine: each one has its own connection. Only with a web on this same machine.
 */
final class Web implements Runnable {
    record Settings(String address, String key) {}

    private static final Gson GSON = new Gson();
    private static final long LOOK_EVERY = 1_000, BEAT_EVERY = 5_000;
    private final InetSocketAddress address;
    private final String key;
    private final Supplier<String> state;
    private final Consumer<String> command;
    private boolean told;

    private Web(InetSocketAddress address, String key, Supplier<String> state, Consumer<String> command) {
        this.address = address;
        this.key = key;
        this.state = state;
        this.command = command;
    }

    static void start(Path file, Supplier<String> state, Consumer<String> command) {
        if (!Files.exists(file)) return;
        try {
            Settings s = GSON.fromJson(Files.readString(file), Settings.class);
            int colon = s.address().lastIndexOf(':');
            InetSocketAddress address = new InetSocketAddress(s.address().substring(0, colon), Integer.parseInt(s.address().substring(colon + 1)));
            // Nothing is encrypted, so it must not leave the machine.
            if (address.isUnresolved() || !address.getAddress().isLoopbackAddress()) throw new IllegalArgumentException("the address must be of this machine, like 127.0.0.1:8092");
            if (s.key() == null || s.key().length() < 32) throw new IllegalArgumentException("the key is missing or too short");
            Thread thread = new Thread(new Web(address, s.key(), state, command), "Celine-backup web");
            thread.setDaemon(true);
            thread.start();
        } catch (Exception e) {
            CelineBackup.LOG.error("[Celine-backup] The web is off: {} is not right ({})", file, e.toString());
        }
    }

    @Override
    public void run() {
        while (true) {
            try (Socket socket = new Socket()) {
                socket.connect(address, 3_000);
                talk(socket);
            } catch (IOException e) {
                if (told) CelineBackup.LOG.info("[Celine-backup] Lost the web; trying again every few seconds");
                told = false;
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                CelineBackup.LOG.error("[Celine-backup] The web failed", e);
            }
            try { Thread.sleep(5_000); } catch (InterruptedException e) { return; }
        }
    }

    private byte[] proof(String who, String one, String other) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((who + " " + one + " " + other).getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.UTF_8);
    }

    /** As the mod Celine does, but it says that it is "backup". An empty line only means that it is still there. */
    private void talk(Socket socket) throws Exception {
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(5_000);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        Writer out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String ours = HexFormat.of().formatHex(random);
        say(out, ours);
        String line = in.readLine();
        String[] answer = line == null ? new String[0] : line.split(" ");
        if (answer.length != 2 || !MessageDigest.isEqual(answer[1].getBytes(StandardCharsets.UTF_8), proof("celine", ours, answer[0])))
            throw new IOException("whoever answers there does not have the key");
        say(out, new String(proof("backup", answer[0], ours), StandardCharsets.UTF_8));
        socket.setSoTimeout(0);

        Thread reader = new Thread(() -> {
            // Closing the socket also ends the writer.
            try (socket) {
                for (String text; (text = in.readLine()) != null; ) {
                    JsonObject said = GSON.fromJson(text, JsonObject.class);
                    if (said != null && said.has("command")) command.accept(said.get("command").getAsString());
                }
            } catch (IOException | RuntimeException ignored) {}
        }, "Celine-backup web reader");
        reader.setDaemon(true);
        reader.start();

        String sent = null;
        for (long at = 0; ; Thread.sleep(LOOK_EVERY)) {
            String now = state.get();
            boolean changed = !now.equals(sent);
            if (!changed && System.currentTimeMillis() - at < BEAT_EVERY) continue;
            say(out, changed ? now : "");
            // A web that does not know this mod closes the door after the first line.
            if (!changed && !told) {
                CelineBackup.LOG.info("[Celine-backup] Connected to the web");
                told = true;
            }
            sent = now;
            at = System.currentTimeMillis();
        }
    }

    private static void say(Writer out, String line) throws IOException {
        out.write(line + "\n");
        out.flush();
    }
}
