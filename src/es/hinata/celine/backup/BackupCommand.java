package es.hinata.celine.backup;

import static es.hinata.celine.backup.Words.tr;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** /backup, for administrators. What can lose something asks for the highest level. */
public final class BackupCommand {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final int SHOWN = 15;

    private BackupCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("backup").requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_ADMINS))
            .executes(BackupCommand::status)
            .then(literal("start").executes(c -> start(c, null)).then(argument("note", StringArgument.greedyString()).executes(c -> start(c, StringArgument.getString(c, "note")))))
            .then(literal("list").executes(BackupCommand::list))
            .then(literal("cancel").executes(c -> CelineBackup.cancel() ? say(c, tr("Cancelling")) : wrong(c, tr("There is nothing to cancel"))))
            .then(owners("delete").then(copy().executes(c -> {
                String wrong = CelineBackup.delete(StringArgument.getString(c, "copy"), c.getSource());
                return wrong == null ? 1 : wrong(c, wrong);
            })))
            .then(owners("restore").then(copy().executes(c -> {
                String wrong = CelineBackup.restore(StringArgument.getString(c, "copy"), c.getSource());
                return wrong == null ? say(c, CelineBackup.again() ? tr("Opening the backup. The server will restart when it is ready") : tr("Opening the backup. The server will close when it is ready")) : wrong(c, wrong);
            })))
            .then(owners("web").executes(BackupCommand::web).then(literal("off").executes(c -> {
                try {
                    return CelineBackup.webOff() ? say(c, tr("The web is off")) : wrong(c, tr("The web is already off"));
                } catch (IOException e) {
                    return wrong(c, tr("Wrong: {0}", e.getMessage()));
                }
            })))
            .then(owners("reload").executes(c -> {
                String wrong = CelineBackup.reload();
                CelineBackup.refresh();
                return wrong == null ? status(c) : wrong(c, wrong);
            }))
            .then(owners("set").then(oneOf("language", Words.LANGUAGES, (s, language) -> s.language = language)).then(oneOf("bar", Bar.FOR, (s, who) -> s.progressBar = who))
                .then(number("interval", Settings.LONGEST, (s, n) -> s.intervalMinutes = n))
                .then(number("keep", Settings.MOST, (s, n) -> s.keep = n))
                .then(number("days", Settings.MOST, (s, n) -> s.maxDays = n))
                .then(number("gb", Settings.MOST, (s, n) -> s.maxGB = n))
                .then(number("minfree", Settings.MOST, (s, n) -> s.minFreeGB = n))
                .then(literal("folder").then(argument("path", StringArgument.greedyString()).executes(c -> {
                    CelineBackup.moveTo(StringArgument.getString(c, "path"), c.getSource());
                    return 1;
                })))
                .then(literal("onlyifplayed").then(argument("yes", BooleanArgument.bool()).executes(c -> {
                    boolean yes = BooleanArgument.getBool(c, "yes");
                    return change(c, s -> s.onlyIfPlayed = yes);
                })))
                .then(literal("dimension").then(argument("yes", BooleanArgument.bool()).then(argument("dimension", StringArgument.greedyString())
                    .suggests(SuggestionProviders.serverOnly((server, c, b) -> offer(b, CelineBackup::dimensions))).executes(c -> {
                        boolean yes = BooleanArgument.getBool(c, "yes");
                        String asked = StringArgument.getString(c, "dimension").trim(), id = asked.contains(":") ? asked : "minecraft:" + asked;
                        if (!CelineBackup.dimensions().contains(id)) return wrong(c, tr("There is no dimension called {0}", id));
                        return change(c, s -> s.dimensions.put(id, yes));
                    }))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> owners(String name) {
        return literal(name).requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_OWNERS));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> oneOf(String name, List<String> all, BiConsumer<Settings, String> how) {
        LiteralArgumentBuilder<CommandSourceStack> out = literal(name);
        for (String one : all) out.then(literal(one).executes(c -> change(c, s -> how.accept(s, one))));
        return out;
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> copy() {
        return argument("copy", StringArgument.greedyString()).suggests(SuggestionProviders.serverOnly((server, c, b) -> offer(b, () -> CelineBackup.list().stream().map(Copies.Copy::name).toList())));
    }

    private static CompletableFuture<Suggestions> offer(SuggestionsBuilder b, Supplier<List<String>> all) {
        all.get().stream().filter(s -> s.startsWith(b.getRemaining())).forEach(b::suggest);
        return b.buildFuture();
    }

    private static LiteralArgumentBuilder<CommandSourceStack> number(String name, int most, BiConsumer<Settings, Integer> how) {
        return literal(name).then(argument("number", IntegerArgument.integer(0, most)).executes(c -> {
            int n = IntegerArgument.getInteger(c, "number");
            return change(c, s -> how.accept(s, n));
        }));
    }

    private static int change(CommandContext<CommandSourceStack> c, Consumer<Settings> how) {
        String wrong = CelineBackup.change(how);
        return wrong == null ? say(c, describe()) : wrong(c, wrong);
    }

    private static int say(CommandContext<CommandSourceStack> c, String text) {
        c.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int wrong(CommandContext<CommandSourceStack> c, String text) {
        c.getSource().sendFailure(Component.literal(text));
        return 0;
    }

    private static int start(CommandContext<CommandSourceStack> c, String note) {
        return CelineBackup.start(false, note, c.getSource()) ? say(c, tr("Backing up the world")) : wrong(c, tr("Something else is going on. See /backup"));
    }

    private static String describe() {
        Settings s = CelineBackup.settings();
        String limits = String.join(", ", Stream.of(s.keep > 0 ? tr("{0} backups", s.keep) : "", s.maxDays > 0 ? tr("{0} days", s.maxDays) : "", s.maxGB > 0 ? s.maxGB + " GB" : "").filter(t -> !t.isEmpty()).toList());
        List<String> out = CelineBackup.dimensions().stream().filter(d -> !s.copies(d)).toList();
        String often = s.intervalMinutes == 0 ? tr("No automatic backups") : s.onlyIfPlayed ? tr("A backup every {0} minutes if somebody plays", s.intervalMinutes) : tr("A backup every {0} minutes", s.intervalMinutes);
        return often + ". " + tr("Automatic ones kept: {0}. Left out: {1}. They are in {2}.", limits.isEmpty() ? tr("all") : limits, out.isEmpty() ? tr("nothing") : String.join(", ", out), CelineBackup.folder())
            + " " + tr("Progress bar: {0}.", switch (s.progressBar) { case "everyone" -> tr("everyone"); case "operators" -> tr("operators"); default -> tr("nobody"); });
    }

    private static int status(CommandContext<CommandSourceStack> c) {
        CelineBackup.Work w = CelineBackup.work();
        StringBuilder text = new StringBuilder(describe());
        if (w != null) text.append('\n').append(switch (w.kind()) {
            case "copying" -> tr("Backing up the world") + ": " + w.part() + "%";
            case "opening" -> tr("Opening {0}", w.name()) + ": " + w.part() + "%";
            default -> tr("The server is about to close to go back to {0}. To stop it, /backup cancel", w.name());
        });
        else if (CelineBackup.next() > 0) text.append('\n').append(tr("The next one at {0}.", TIME.format(Instant.ofEpochMilli(CelineBackup.next()))));
        if (CelineBackup.error() != null) text.append('\n').append(tr("Wrong: {0}", CelineBackup.error()));
        return say(c, text.toString());
    }

    private static int list(CommandContext<CommandSourceStack> c) {
        List<Copies.Copy> all = CelineBackup.list();
        if (all.isEmpty()) return say(c, tr("There are no backups yet"));
        // A click only writes the command: it still has to be sent.
        boolean chat = c.getSource().getEntity() != null;
        MutableComponent out = Component.literal(tr("Backups: {0}, {1}", all.size(), Copies.size(all.stream().mapToLong(Copies.Copy::size).sum())));
        all.stream().limit(SHOWN).forEach(x -> {
            out.append("\n" + x.name() + "  " + Copies.size(x.size()));
            if (chat) out.append(button(" [" + tr("Restore") + "]", "/backup restore " + x.name(), ChatFormatting.GREEN)).append(button(" [" + tr("Delete") + "]", "/backup delete " + x.name(), ChatFormatting.RED));
        });
        if (all.size() > SHOWN) out.append("\n" + tr("and {0} older", all.size() - SHOWN));
        c.getSource().sendSuccess(() -> out, false);
        return 1;
    }

    private static int web(CommandContext<CommandSourceStack> c) {
        CommandSourceStack who = c.getSource();
        CelineBackup.web(link -> who.sendSuccess(() -> who.getEntity() == null
                ? Component.literal(tr("Open this to see your backups. It works once, for 10 minutes:") + "\n" + link)
                : Component.literal("[" + tr("Open your backups") + "]").withStyle(s -> s.withColor(ChatFormatting.GREEN).withUnderlined(true).withClickEvent(new ClickEvent.OpenUrl(URI.create(link)))), false),
            wrong -> who.sendFailure(Component.literal(tr("The web does not answer: {0}", wrong))),
            address -> say(c, tr("From now on this server tells {0} which backups it has, but never sends them. To stop it, /backup web off", address)));
        return 1;
    }

    private static Component button(String text, String command, ChatFormatting color) {
        return Component.literal(text).withStyle(s -> s.withColor(color).withClickEvent(new ClickEvent.SuggestCommand(command)));
    }
}
