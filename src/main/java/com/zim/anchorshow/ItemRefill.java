package com.zim.anchorshow;

import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Авто-реплениш хотбара — только в своём мире.
 *
 * Считаются ТОЛЬКО 9 слотов хотбара (шоу берёт предметы оттуда).
 * Проверка каждый тик: как только в хотбаре осталось меньше половины нормы,
 * в слот кладётся полный стак командой:
 *   item replace entity @s hotbar.<слот> with <предмет> <сколько>
 * Поэтому шоу не успевает остаться без светокамня.
 *
 * Конфиг: config/anchorshow-refill.txt
 *   on                        <- первая строка: on / off
 *   minecraft:glowstone 64    <- предмет и сколько должно быть в хотбаре
 *   minecraft:obsidian 64 give @s obsidian %need%   <- можно свою команду
 *                               (%need% — сколько не хватает, %item% — предмет, %slot% — слот хотбара)
 *
 * Диагностика: config/anchorshow-world.txt и config/anchorshow-debug.txt
 */
public final class ItemRefill {

    private static final String[] WORLD_NAMES = {"PVP Prctice", "PvP Practice"};

    private static final int MAX_MISSES = 3;
    private static final int CHECK_TICKS = 4;
    private static final int TOLERANCE = 20;
    private static final int HOTBAR = 9;
    private static final int DEBUG_MAX_LINES = 400;

    private record Target(String id, Item item, int want, String command) {
    }

    private static final String DEFAULT_CONFIG = """
            # Первая строка: on / off
            # Дальше: <предмет> <сколько в хотбаре> [своя команда]
            # %need% - сколько не хватает, %item% - предмет, %slot% - слот хотбара
            on
            minecraft:respawn_anchor 64
            minecraft:glowstone 64
            minecraft:end_crystal 64
            """;

    private static final List<Target> targets = new ArrayList<>();

    private static boolean enabled = true;
    private static boolean configLoaded = false;

    private static boolean active = false;
    private static boolean noPermission = false;
    private static boolean noSlot = false;
    private static String announcedWorld = null;
    private static String lastSignature = null;

    private static int pendingIndex = -1;
    private static int pendingWant = 0;
    private static int pendingTicks = 0;
    private static int misses = 0;

    private ItemRefill() {
    }

    public static void registerCommand() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommandManager.literal("refill")
                        .executes(ctx -> toggle())
                        .then(ClientCommandManager.literal("on").executes(ctx -> setOn(true)))
                        .then(ClientCommandManager.literal("off").executes(ctx -> setOn(false)))
                        .then(ClientCommandManager.literal("status").executes(ctx -> status()))
                        .then(ClientCommandManager.literal("test").executes(ctx -> test()))
                        .then(ClientCommandManager.literal("reload").executes(ctx -> reload()))
        ));
    }

    public static void tick(MinecraftClient client) {
        try {
            tickInner(client);
        } catch (Exception e) {
            debug("EXCEPTION " + e);
        }
    }

    private static void tickInner(MinecraftClient client) {
        loadConfig();

        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || player.networkHandler == null) {
            resetState();
            return;
        }

        writeDebugWorld(client);

        if (!isTargetWorld(client)) {
            active = false;
            announcedWorld = null;
            pendingIndex = -1;
            return;
        }

        if (!active) {
            active = true;
            noPermission = false;
            noSlot = false;
            misses = 0;
            pendingIndex = -1;
            debug("активен в мире " + detectedName(client) + ", предметов в конфиге: " + targets.size());
            debug("хотбар: " + countsSummary(player.getInventory()));
        }

        String world = detectedName(client);
        if (announcedWorld == null || !announcedWorld.equalsIgnoreCase(world == null ? "" : world)) {
            announcedWorld = world;
            chat(player, toggleLine(world));
        }

        if (!enabled || noPermission) return;

        PlayerInventory inv = player.getInventory();

        // Проверка, сработала ли прошлая команда (запас на то, что шоу успело съесть пару штук)
        if (pendingIndex >= 0 && pendingIndex < targets.size()) {
            Target t = targets.get(pendingIndex);
            int now = hotbarCount(inv, t.item());
            if (now >= pendingWant - TOLERANCE) {
                misses = 0;
                pendingIndex = -1;
            } else if (++pendingTicks > CHECK_TICKS) {
                pendingIndex = -1;
                debug("команда не дала предмета: " + t.id() + " сейчас " + now);
                if (++misses >= MAX_MISSES) {
                    noPermission = true;
                    chat(player, Text.literal("§8[§bРеф§8] §cкоманды не срабатывают — читы/оп включены?"));
                }
            }
        }

        for (int i = 0; i < targets.size(); i++) {
            Target t = targets.get(i);
            int have = hotbarCount(inv, t.item());
            if (have > t.want() / 2) continue; // половина ещё есть — не трогаем

            int slot = slotFor(inv, t.item());
            if (slot < 0) {
                if (!noSlot) {
                    noSlot = true;
                    debug("нет свободного слота в хотбаре под " + t.id());
                }
                continue;
            }
            noSlot = false;

            String command = t.command() == null
                    ? "item replace entity @s hotbar." + slot + " with " + t.id() + " " + t.want()
                    : t.command()
                    .replace("%need%", String.valueOf(t.want() - have))
                    .replace("%item%", t.id())
                    .replace("%slot%", String.valueOf(slot));

            debug("send: /" + command + "  (было " + have + ")");
            player.networkHandler.sendChatCommand(command);
            pendingIndex = i;
            pendingWant = t.want();
            pendingTicks = 0;
            return; // одна команда за тик
        }
    }

    // ---------- HUD ----------

    /** Маленькая плашка сверху: только пока идёт шоу. */
    public static List<Text> hudLines(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null) return List.of();
        if (!isTargetWorld(client)) return List.of();
        if (!AnchorShowClient.isRunning()) return List.of();

        MutableText badge;
        if (!enabled) {
            badge = Text.literal("§8реф §cвыкл");
        } else if (noPermission) {
            badge = Text.literal("§8реф §c§lнет прав");
        } else if (noSlot) {
            badge = Text.literal("§8реф §e§lнет слота");
        } else {
            badge = Text.literal("§8реф §a§lвкл");
        }
        return List.of(badge);
    }

    // ---------- фильтр чата ----------

    /** Служебный спам от наших команд — в чат не пускаем. */
    public static boolean isCommandNoise(Text message) {
        String s = message.getString();
        return s.startsWith("Replaced a slot on")
                || s.startsWith("Gave ");
    }

    // ---------- команды ----------

    public static int toggle() {
        return setOn(!enabled);
    }

    public static int setOn(boolean value) {
        enabled = value;
        noSlot = false;
        saveConfig();
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        if (player != null) chat(player, toggleLine(detectedName(MinecraftClient.getInstance())));
        return 1;
    }

    public static int reload() {
        configLoaded = false;
        loadConfig();
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        if (player != null) {
            chat(player, Text.literal("§8[§bРеф§8] §7конфиг перечитан, предметов: §f" + targets.size()));
        }
        return 1;
    }

    public static int test() {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        if (player == null) return 0;
        String command = "give @s minecraft:glowstone 1";
        debug("TEST send: /" + command);
        player.networkHandler.sendChatCommand(command);
        chat(player, Text.literal("§8[§bРеф§8] §7отправил тест: §f/" + command));
        return 1;
    }

    public static int status() {
        MinecraftClient mc = MinecraftClient.getInstance();
        ClientPlayerEntity player = mc.player;
        if (player == null) return 0;

        chat(player, Text.literal("§8[§bРеф§8] §7название: §f" + safe(levelName(mc))));
        chat(player, Text.literal("§8[§bРеф§8] §7папка: §f" + safe(folderName(mc))
                + " §8| §7сервер: §f" + safe(serverEntryName(mc))));
        chat(player, Text.literal("§8[§bРеф§8] §7совпало с миром: "
                + (isTargetWorld(mc) ? "§aда" : "§cнет")));
        chat(player, toggleLine(detectedName(mc)));

        if (isTargetWorld(mc)) {
            PlayerInventory inv = player.getInventory();
            for (Target t : targets) {
                chat(player, Text.literal("  §8• §f" + t.id() + " §7" + hotbarCount(inv, t.item()) + "§8/§7" + t.want()));
            }
        }
        return 1;
    }

    private static MutableText toggleLine(String world) {
        MutableText text = Text.literal("§8[§bРеф§8] §7авто-реплениш §8(§f" + safe(world) + "§8): ");
        text.append(enabled ? Text.literal("§a§lВКЛ") : Text.literal("§c§lВЫКЛ"));
        text.append(Text.literal("  "));
        text.append(enabled
                ? button("§8[§cвыключить§8]", "/refill off", "§7Выключить авто-реплениш")
                : button("§8[§aвключить§8]", "/refill on", "§7Включить авто-реплениш"));
        text.append(Text.literal(" "));
        text.append(button("§8[§7статус§8]", "/refill status", "§7Мир, тумблер и количество предметов"));
        return text;
    }

    private static MutableText button(String label, String command, String hint) {
        return VersionCompat.clickable(Text.literal(label), command, hint);
    }

    // ---------- определение мира ----------

    public static boolean isTargetWorld(MinecraftClient client) {
        return matches(levelName(client)) || matches(folderName(client)) || matches(serverEntryName(client));
    }

    private static boolean matches(String name) {
        if (name == null || name.isBlank()) return false;
        String norm = normalize(name);
        for (String candidate : WORLD_NAMES) {
            if (norm.equals(normalize(candidate))) return true;
        }
        return norm.contains("pvp")
                && (norm.contains("prctice") || norm.contains("practice") || norm.contains("practise"));
    }

    private static String levelName(MinecraftClient client) {
        try {
            if (client.getServer() != null) {
                return client.getServer().getSaveProperties().getLevelName();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String folderName(MinecraftClient client) {
        try {
            if (client.getServer() != null) {
                return client.getServer().getSavePath(WorldSavePath.ROOT).getFileName().toString();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String serverEntryName(MinecraftClient client) {
        ServerInfo info = client.getCurrentServerEntry();
        return info != null ? info.name : null;
    }

    public static String detectedName(MinecraftClient client) {
        String name = levelName(client);
        if (name != null && !name.isBlank()) return name;
        name = folderName(client);
        if (name != null && !name.isBlank()) return name;
        return serverEntryName(client);
    }

    private static String normalize(String value) {
        StringBuilder sb = new StringBuilder();
        for (char c : value.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static String shortId(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    // ---------- конфиг ----------

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("anchorshow-refill.txt");
    }

    private static void loadConfig() {
        if (configLoaded) return;
        configLoaded = true;

        Path path = configPath();
        try {
            if (!Files.exists(path)) {
                Files.writeString(path, DEFAULT_CONFIG);
            }
            List<String> lines = Files.readAllLines(path);
            targets.clear();
            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.equalsIgnoreCase("on")) { enabled = true; continue; }
                if (line.equalsIgnoreCase("off")) { enabled = false; continue; }

                String[] parts = line.split("\\s+");
                if (parts.length < 2) continue;

                String id = parts[0].contains(":") ? parts[0] : "minecraft:" + parts[0];
                int want;
                try {
                    want = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
                String command = parts.length > 2 ? String.join(" ", Arrays.copyOfRange(parts, 2, parts.length)) : null;

                Item item = Registries.ITEM.getOptionalValue(Identifier.of(id)).orElse(Items.AIR);
                if (item == Items.AIR) {
                    debug("неизвестный предмет в конфиге: " + id);
                    continue;
                }
                targets.add(new Target(id, item, want, command));
            }
        } catch (Exception e) {
            debug("config error: " + e);
        }

        if (targets.isEmpty()) {
            targets.add(new Target("minecraft:respawn_anchor", Items.RESPAWN_ANCHOR, 64, null));
            targets.add(new Target("minecraft:glowstone", Items.GLOWSTONE, 64, null));
            targets.add(new Target("minecraft:end_crystal", Items.END_CRYSTAL, 64, null));
        }
    }

    private static void saveConfig() {
        try {
            Path path = configPath();
            List<String> lines = Files.exists(path) ? new ArrayList<>(Files.readAllLines(path)) : new ArrayList<>();
            String value = enabled ? "on" : "off";
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.equalsIgnoreCase("on") || line.equalsIgnoreCase("off")) {
                    lines.set(i, value);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) lines.add(0, value);
            Files.write(path, lines);
        } catch (Exception e) {
            debug("saveConfig error: " + e);
        }
    }

    // ---------- диагностика ----------

    private static void writeDebugWorld(MinecraftClient client) {
        String signature = safe(levelName(client)) + " | " + safe(folderName(client)) + " | " + safe(serverEntryName(client));
        if (signature.equals(lastSignature)) return;
        lastSignature = signature;
        try {
            Files.writeString(FabricLoader.getInstance().getConfigDir().resolve("anchorshow-world.txt"),
                    "levelName = " + safe(levelName(client)) + System.lineSeparator()
                            + "folder    = " + safe(folderName(client)) + System.lineSeparator()
                            + "server    = " + safe(serverEntryName(client)) + System.lineSeparator()
                            + "match     = " + isTargetWorld(client) + System.lineSeparator());
        } catch (Exception ignored) {
        }
    }

    private static void debug(String message) {
        try {
            Path path = FabricLoader.getInstance().getConfigDir().resolve("anchorshow-debug.txt");
            String line = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + message;
            List<String> lines = Files.exists(path) ? new ArrayList<>(Files.readAllLines(path)) : new ArrayList<>();
            lines.add(line);
            while (lines.size() > DEBUG_MAX_LINES) lines.remove(0);
            Files.write(path, lines);
        } catch (Exception ignored) {
        }
    }

    // ---------- инвентарь ----------

    private static int hotbarCount(PlayerInventory inv, Item item) {
        int total = 0;
        for (int i = 0; i < HOTBAR; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.isOf(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    /** Слот хотбара: где уже лежит этот предмет, иначе первый пустой, иначе -1. */
    private static int slotFor(PlayerInventory inv, Item item) {
        for (int i = 0; i < HOTBAR; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.isOf(item)) return i;
        }
        for (int i = 0; i < HOTBAR; i++) {
            if (inv.getStack(i).isEmpty()) return i;
        }
        return -1;
    }

    private static String countsSummary(PlayerInventory inv) {
        StringBuilder sb = new StringBuilder();
        for (Target t : targets) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(shortId(t.id())).append('=').append(hotbarCount(inv, t.item())).append('/').append(t.want());
        }
        return sb.toString();
    }

    private static void resetState() {
        active = false;
        noPermission = false;
        noSlot = false;
        announcedWorld = null;
        lastSignature = null;
        pendingIndex = -1;
        pendingWant = 0;
        pendingTicks = 0;
        misses = 0;
    }

    private static void chat(ClientPlayerEntity player, Text message) {
        player.sendMessage(message, false);
    }
}
