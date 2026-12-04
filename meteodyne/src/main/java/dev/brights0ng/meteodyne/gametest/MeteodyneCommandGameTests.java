// Written by Claude (M9f).
package dev.brights0ng.meteodyne.gametest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;

import dev.brights0ng.meteodyne.Meteodyne;
import dev.brights0ng.paradynelib.gametest.GameTestStructures;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * M9f: every {@code /meteodyne} command on the server's dispatcher, with LEGACY's {@code heat} gone. The test walks the
 * {@code meteodyne} node and builds each command it can run (every node that executes, its arguments filled from
 * {@link #SAMPLES}); each must parse to a command. The read-only ones ({@link #RUN}) are also run, and must not throw
 * past the command; the rest change the world or write files (spawning weather, stepping time, recordings), so they
 * are only parsed here (the airflow recorder and stand-ins run in {@code AirflowGameTests}). An argument with no
 * sample fails the test, so a new command can't slip by. The client's {@code /meteodyne clouds} isn't on this
 * dispatcher.
 */
@GameTestHolder(Meteodyne.MODID)
@PrefixGameTestTemplate(false)
public final class MeteodyneCommandGameTests {

    /** A value for each argument, by its name. */
    private static final Map<String, String> SAMPLES = Map.ofEntries(Map.entry("n", "3"), Map.entry("name", "t"),
            Map.entry("pos", "~ ~1 ~"), Map.entry("text", "x"), Map.entry("days", "1"), Map.entry("hours", "1"),
            Map.entry("kind", "auto"), Map.entry("type", "cumulus"), Map.entry("label", "t"), Map.entry("rxz", "16"),
            Map.entry("ry", "8"), Map.entry("speed", "5"), Map.entry("direction", "90"));

    /** The commands that only read, run as well as parsed. */
    private static final Set<String> RUN = Set.of("meteodyne airflow status", "meteodyne airflow hottest 3",
            "meteodyne airflow standin", "meteodyne airflow standin list", "meteodyne airflow sample ~ ~1 ~",
            "meteodyne weather", "meteodyne weather season", "meteodyne weather systems", "meteodyne weather sky",
            "meteodyne weather clouds", "meteodyne weather clouds samples", "meteodyne weather clouds natural",
            "meteodyne weather climatology", "meteodyne weather climatology spots", "meteodyne weather forecast",
            "meteodyne weather forecast today", "meteodyne weather forecast week", "meteodyne weather forecast probe",
            "meteodyne weather forecast score", "meteodyne wind");

    /** Subcommands {@code /meteodyne} must have on a server. */
    private static final Set<String> EXPECTED = Set.of("airflow", "weather", "scan");

    @GameTest(template = GameTestStructures.EMPTY, batch = "meteodyne_commands")
    public static void everyMeteodyneCommandReachesTheDispatcher(GameTestHelper helper) {
        CommandDispatcher<CommandSourceStack> d = helper.getLevel().getServer().getCommands().getDispatcher();
        CommandSourceStack source = helper.getLevel().getServer().createCommandSourceStack()
                .withLevel(helper.getLevel()).withPosition(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(1, 2, 1))))
                .withPermission(4).withSuppressedOutput();
        CommandNode<CommandSourceStack> root = d.getRoot().getChild("meteodyne");
        helper.assertTrue(root != null, "/meteodyne is registered");
        List<String> children = root.getChildren().stream().map(CommandNode::getName).toList();
        helper.assertTrue(children.containsAll(EXPECTED), "/meteodyne has " + EXPECTED + ": " + children);
        helper.assertFalse(children.contains("heat"), "LEGACY's /meteodyne heat is gone: " + children);

        List<String> commands = new ArrayList<>();
        walk(helper, root, "meteodyne", commands);
        List<String> ran = new ArrayList<>();
        for (String text : commands) {
            ParseResults<CommandSourceStack> parse = d.parse(text, source);
            helper.assertTrue(parse.getExceptions().isEmpty() && !parse.getReader().canRead()
                    && parse.getContext().getCommand() != null, "/" + text + " parses to a command: "
                    + parse.getExceptions());
            if (RUN.contains(text)) {
                try {
                    d.execute(parse);
                } catch (CommandSyntaxException e) {
                    // The command's own failure (a player-only command, say): it ran through the dispatcher
                }
                ran.add(text);
            }
        }
        // /meteodyne wind is registered only where Sable is loaded
        int expected = children.contains("wind") ? RUN.size() : RUN.size() - 1;
        helper.assertTrue(ran.size() == expected, "every read-only command was found and run: ran " + ran);
        Meteodyne.LOGGER.info("M9f /meteodyne: {} commands parsed, {} run: {}", commands.size(), ran.size(), commands);
        helper.succeed();
    }

    /** Every command under {@code node} (whose text so far is {@code text}) that executes, into {@code out}. */
    private static void walk(GameTestHelper helper, CommandNode<CommandSourceStack> node, String text, List<String> out) {
        if (node.getCommand() != null) {
            out.add(text);
        }
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            String part = child.getName();
            if (child instanceof ArgumentCommandNode<?, ?>) {
                part = SAMPLES.get(child.getName());
                helper.assertTrue(part != null, "no sample for argument '" + child.getName() + "' of /" + text);
            }
            walk(helper, child, text + " " + part, out);
        }
    }

    private MeteodyneCommandGameTests() {
    }
}
