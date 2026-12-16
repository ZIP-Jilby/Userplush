package dev.example.userplush;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/**
 * /plush [s|m|l|xl] [プレイヤー名]
 * s: 現在のサイズ（0.5倍） / m: 2倍（約2ブロック） / l: 3倍（約3ブロック） / xl: 5倍（約5ブロック）
 * サイズ省略時は s（現在のサイズ）として扱う。
 */
public final class MannequinCommand {

    public static LiteralCommandNode<CommandSourceStack> build(MannequinItems items, Plugin plugin) {
        var root = Commands.literal("plush")
                .requires(s -> s.getSender().hasPermission("minimannequin.give"))
                .executes(ctx -> {
                    if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
                    givePlush(items, plugin, p, p.getUniqueId(), p.getName(), p.getPlayerProfile(), PlushSize.SMALL);
                    return Command.SINGLE_SUCCESS;
                });

        for (PlushSize size : PlushSize.values()) {
            var node = sizeNode(items, plugin, size);
            root.then(node);
        }

        root.then(Commands.argument("target", ArgumentTypes.playerProfiles())
                .executes(ctx -> {
                    if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
                    for (PlayerProfile prof : resolveProfiles(ctx)) {
                        givePlush(items, plugin, p, prof.getId(), prof.getName(), prof, PlushSize.SMALL);
                    }
                    return Command.SINGLE_SUCCESS;
                }));

        return root.build();
    }

    private static com.mojang.brigadier.tree.LiteralCommandNode<CommandSourceStack> sizeNode(
            MannequinItems items, Plugin plugin, PlushSize size) {

        return Commands.literal(size.command())
                .executes(ctx -> {
                    if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
                    givePlush(items, plugin, p, p.getUniqueId(), p.getName(), p.getPlayerProfile(), size);
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.argument("target", ArgumentTypes.playerProfiles())
                        .executes(ctx -> {
                            if (!(ctx.getSource().getExecutor() instanceof Player p)) return 0;
                            for (PlayerProfile prof : resolveProfiles(ctx)) {
                                givePlush(items, plugin, p, prof.getId(), prof.getName(), prof, size);
                            }
                            return Command.SINGLE_SUCCESS;
                        }))
                .build();
    }

    private static java.util.List<PlayerProfile> resolveProfiles(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {

        var resolver = ctx.getArgument("target", PlayerProfileListResolver.class);
        var profiles = new java.util.ArrayList<PlayerProfile>();
        for (PlayerProfile prof : resolver.resolve(ctx.getSource())) {
            if (prof.getId() != null) profiles.add(prof);
        }
        return profiles;
    }

    /**
     * 現在のスキンを解決して（入手時点で固定）指定サイズのぬいぐるみを渡す。
     */
    private static void givePlush(MannequinItems items, Plugin plugin, Player receiver,
                                  UUID uuid, String name, PlayerProfile knownProfile,
                                  PlushSize size) {

        String targetName = name == null ? "???" : name;
        items.resolveTexturesAsync(uuid, targetName, knownProfile).thenAccept(textures ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!receiver.isOnline()) return;
                    receiver.give(items.create(uuid, targetName, textures[0], textures[1], size));
                }));
    }

    /** ぬいぐるみのサイズ（scale 属性の倍率） */
    public enum PlushSize {
        SMALL("s", 0.5),
        MEDIUM("m", 1.0),
        LARGE("l", 1.5),
        XLARGE("xl", 2.5);

        private final String command;
        private final double scale;

        PlushSize(String command, double scale) {
            this.command = command;
            this.scale = scale;
        }

        public String command() {
            return command;
        }

        public double scale() {
            return scale;
        }

        public static PlushSize of(double scale) {
            for (PlushSize size : values()) {
                if (Math.abs(size.scale - scale) < 0.001) return size;
            }
            return SMALL;
        }

        public static PlushSize byName(String value) {
            if (value == null) return SMALL;
            for (PlushSize size : values()) {
                if (size.name().equalsIgnoreCase(value)) return size;
            }
            return SMALL;
        }
    }
}
