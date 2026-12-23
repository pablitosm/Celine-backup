package es.hinata.celine.backup;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;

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
            .then(literal("cancel").executes(c -> CelineBackup.cancel() ? say(c, "Cancelling") : wrong(c, "There is nothing to cancel")))
            .then(owners("delete").then(copy().executes(c -> {
                String wrong = CelineBackup.delete(StringArgument.getString(c, "copy"), c.getSource());
                return wrong == null ? 1 : wrong(c, wrong);
            })))
            .then(owners("restore").then(copy().executes(c -> {
                String wrong = CelineBackup.restore(StringArgument.getString(c, "copy"), c.getSource());
                return wrong == null ? say(c, "Opening the copy. The server will " + (CelineBackup.again() ? "restart" : "close") + " when it is ready") : wrong(c, wrong);
            })))
            .then(owners("reload").executes(c -> {
                String wrong = CelineBackup.reload();
                CelineBackup.refresh();
                return wrong == null ? status(c) : wrong(c, wrong);
            }))
            .then(owners("set")
                .then(number("interval", Settings.LONGEST, (s, n) -> s.intervalMinutes = n))
                .then(number("keep", Settings.MOST, (s, n) -> s.keep = n))
                .then(number("days", Settings.MOST, (s, n) -> s.maxDays = n))
                .then(number("gb", Settings.MOST, (s, n) -> s.maxGB = n))
                .then(literal("onlyifplayed").then(argument("yes", BooleanArgument.bool()).executes(c -> {
                    boolean yes = BooleanArgument.getBool(c, "yes");
                    return change(c, s -> s.onlyIfPlayed = yes);
                })))
                .then(literal("dimension").then(argument("yes", BooleanArgument.bool()).then(argument("dimension", StringArgument.greedyString())
                    .suggests(SuggestionProviders.serverOnly((server, c, b) -> offer(b, CelineBackup::dimensions))).executes(c -> {
                        boolean yes = BooleanArgument.getBool(c, "yes");
                        String asked = StringArgument.getString(c, "dimension").trim(), id = asked.contains(":") ? asked : "minecraft:" + asked;
                        if (!CelineBackup.dimensions().contains(id)) return wrong(c, "There is no dimension called " + id);
                        return change(c, s -> s.dimensions.put(id, yes));
                    }))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> owners(String name) {
        return literal(name).requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_OWNERS));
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
        return CelineBackup.start(false, note, c.getSource()) ? say(c, "Copying the world") : wrong(c, "Something else is going on. See /backup");
    }

    private static String describe() {
        Settings s = CelineBackup.settings();
        String limits = String.join(", ", Stream.of(s.keep > 0 ? s.keep + " copies" : "", s.maxDays > 0 ? s.maxDays + " days" : "", s.maxGB > 0 ? s.maxGB + " GB" : "").filter(t -> !t.isEmpty()).toList());
        List<String> out = CelineBackup.dimensions().stream().filter(d -> !s.copies(d)).toList();
        return (s.intervalMinutes == 0 ? "No automatic copies" : "A copy every " + s.intervalMinutes + " minutes" + (s.onlyIfPlayed ? " if somebody plays" : ""))
            + ". Automatic ones kept: " + (limits.isEmpty() ? "all" : limits) + ". Left out: " + (out.isEmpty() ? "nothing" : String.join(", ", out)) + ".";
    }

    private static int status(CommandContext<CommandSourceStack> c) {
        CelineBackup.Work w = CelineBackup.work();
        StringBuilder text = new StringBuilder(describe());
        if (w != null) text.append('\n').append(switch (w.kind()) {
            case "copying" -> "Copying the world: " + part(w);
            case "opening" -> "Opening " + w.name() + ": " + part(w);
            default -> "About to " + (CelineBackup.again() ? "restart" : "close") + " to go back to " + w.name() + ". To stop it, /backup cancel";
        });
        else if (CelineBackup.next() > 0) text.append("\nThe next one at ").append(TIME.format(Instant.ofEpochMilli(CelineBackup.next()))).append('.');
        if (CelineBackup.error() != null) text.append("\nWrong: ").append(CelineBackup.error());
        return say(c, text.toString());
    }

    private static String part(CelineBackup.Work w) { return (w.total() == 0 ? 0 : Math.min(100, w.done() * 100 / w.total())) + "%"; }

    private static int list(CommandContext<CommandSourceStack> c) {
        List<Copies.Copy> all = CelineBackup.list();
        if (all.isEmpty()) return say(c, "There are no copies yet");
        StringBuilder out = new StringBuilder("Copies: " + all.size() + ", " + Copies.size(all.stream().mapToLong(Copies.Copy::size).sum()));
        all.stream().limit(SHOWN).forEach(x -> out.append('\n').append(x.name()).append("  ").append(Copies.size(x.size())));
        if (all.size() > SHOWN) out.append("\nand ").append(all.size() - SHOWN).append(" older");
        return say(c, out.toString());
    }
}
