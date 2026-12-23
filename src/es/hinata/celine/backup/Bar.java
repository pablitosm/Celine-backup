package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;

import java.util.List;
import java.util.UUID;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent.BossBarColor;
import net.minecraft.world.BossEvent.BossBarOverlay;

/** How the copy goes, at the top of the screen, like the bar of a boss. Only on the server's thread. */
final class Bar {
    static final List<String> FOR = List.of("everyone", "operators", "nobody");
    private static final int TICKS = 5;
    private static ServerBossEvent bar;
    private static int ticks;

    private Bar() {}

    static void tick(MinecraftServer server) {
        CelineBackup.Work w = CelineBackup.work();
        String who = CelineBackup.settings().progressBar;
        if (w == null || who.equals("nobody")) {
            if (bar != null) bar.removeAllPlayers();
            bar = null;
            return;
        }
        if (bar != null && ++ticks % TICKS != 0) return;
        boolean leaving = w.kind().equals("leaving");
        long left = leaving ? Math.max(0, w.done() - System.currentTimeMillis()) : 0;
        // In hundredths, so that nothing is sent while the number is the same.
        long part = leaving ? left * 100 / CelineBackup.GOODBYE : w.part();
        Component name = Component.literal(switch (w.kind()) {
            case "copying" -> tr("Backing up the world") + ": " + part + "%";
            case "opening" -> tr("Opening the backup") + ": " + part + "%";
            default -> CelineBackup.again() ? tr("The server restarts in {0} s", (left + 999) / 1000) : tr("The server closes in {0} s", (left + 999) / 1000);
        });
        if (bar == null) bar = new ServerBossEvent(UUID.randomUUID(), name, BossBarColor.GREEN, BossBarOverlay.PROGRESS);
        bar.setName(name);
        bar.setColor(leaving ? BossBarColor.RED : BossBarColor.GREEN);
        bar.setProgress(Math.clamp(part / 100f, 0, 1));
        List<ServerPlayer> see = server.getPlayerList().getPlayers().stream().filter(p -> who.equals("everyone") || operator(p)).toList();
        // First those who go: one who dies comes back as another player with the same connection.
        for (ServerPlayer p : List.copyOf(bar.getPlayers())) if (!see.contains(p)) bar.removePlayer(p);
        see.forEach(bar::addPlayer);
    }

    private static boolean operator(ServerPlayer p) {
        return Commands.hasPermission(CommandPermissionLevels.LEVEL_ADMINS).test(p.createCommandSourceStack());
    }
}
