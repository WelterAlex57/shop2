package dev.alex.shopfinder;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SignText;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Keys: V = show best deals, N = add/remove the item on the sign you are looking at. */
public final class ShopFinder {
    private record Shop(String dimension, long pos, boolean buy, int quantity, double price, String item) {
        double each() { return price / quantity; }
    }

    private static final Map<String, Shop> SHOPS = new HashMap<>();
    private static final Set<String> WATCHED = new LinkedHashSet<>();
    private static final Path CONFIG = FabricLoader.getInstance().getConfigDir();
    private static Path shopFile;
    private static boolean heldB, heldN, dirty;
    private static int ticks;

    public static void tick(MinecraftClient client) {
        if (client.world == null || client.player == null) {
            if (dirty) save();
            shopFile = null;
            return;
        }
        ServerInfo server = client.getCurrentServerEntry();
        String id = server == null ? "singleplayer" : server.address.replaceAll("[^A-Za-z0-9.-]", "_");
        Path wanted = CONFIG.resolve("shopfinder-" + id + ".tsv");
        if (!wanted.equals(shopFile)) load(wanted);

        ticks++;
        if (ticks % 20 == 0) scan(client);
        if (dirty && ticks % 200 == 0) save();

        boolean free = client.currentScreen == null;
        boolean b = free && InputUtil.isKeyPressed(client.getWindow(), GLFW.GLFW_KEY_V);
        boolean n = free && InputUtil.isKeyPressed(client.getWindow(), GLFW.GLFW_KEY_N);
        if (b && !heldB) report(client);
        if (n && !heldN) toggle(client);
        heldB = b;
        heldN = n;
    }

    /** Reads every sign in the chunks the server has sent you. */
    private static void scan(MinecraftClient client) {
        String dimension = client.world.getRegistryKey().getValue().toString();
        int radius = client.options.getClampedViewDistance();
        int centerX = client.player.getBlockPos().getX() >> 4;
        int centerZ = client.player.getBlockPos().getZ() >> 4;
        for (int x = centerX - radius; x <= centerX + radius; x++) {
            for (int z = centerZ - radius; z <= centerZ + radius; z++) {
                if (!(client.world.getChunkManager().getChunk(x, z, ChunkStatus.FULL, false) instanceof WorldChunk chunk)) continue;
                Map<String, Shop> found = new HashMap<>();
                for (BlockEntity entity : chunk.getBlockEntities().values()) {
                    if (!(entity instanceof SignBlockEntity sign)) continue;
                    long pos = sign.getPos().asLong();
                    Shop shop = read(dimension, pos, sign.getFrontText());
                    if (shop == null) shop = read(dimension, pos, sign.getBackText());
                    if (shop != null) found.put(dimension + " " + pos, shop);
                }
                // Forget shops that used to be in this chunk and are gone now.
                int cx = x, cz = z;
                if (SHOPS.entrySet().removeIf(e -> {
                    BlockPos p = BlockPos.fromLong(e.getValue().pos());
                    return e.getValue().dimension().equals(dimension) && p.getX() >> 4 == cx && p.getZ() >> 4 == cz
                            && !found.containsKey(e.getKey());
                })) dirty = true;
                for (Map.Entry<String, Shop> e : found.entrySet()) {
                    if (!e.getValue().equals(SHOPS.put(e.getKey(), e.getValue()))) dirty = true;
                }
            }
        }
    }

    private static Shop read(String dimension, long pos, SignText text) {
        String header = line(text, 0);
        boolean buy = header.contains("[buy]");
        if (!buy && !header.contains("[sell]")) return null;
        try {
            int quantity = Integer.parseInt(line(text, 1));
            double price = Double.parseDouble(line(text, 3).replace("$", "").replace(",", ""));
            String item = line(text, 2);
            if (quantity <= 0 || item.isEmpty()) return null;
            return new Shop(dimension, pos, buy, quantity, price, item);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String line(SignText text, int i) {
        String s = Formatting.strip(text.getMessage(i, false).getString());
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static void report(MinecraftClient client) {
        scan(client);
        String dimension = client.world.getRegistryKey().getValue().toString();
        say(client, "--- Best deals (" + SHOPS.size() + " shops recorded), price each ---");
        for (String item : WATCHED) {
            say(client, item.toUpperCase(Locale.ROOT));
            list(client, dimension, item, true, true);
            list(client, dimension, item, false, true);
            list(client, dimension, item, true, false);
            list(client, dimension, item, false, false);
        }
    }

    /** [Buy] signs: you want the cheapest. [Sell] signs: you want the highest. */
    private static void list(MinecraftClient client, String dimension, String item, boolean buy, boolean stacks) {
        List<Shop> matches = new ArrayList<>();
        for (Shop s : SHOPS.values()) {
            if (s.buy() == buy && (s.quantity() > 1) == stacks && s.item().equals(item) && s.dimension().equals(dimension)) matches.add(s);
        }
        Comparator<Shop> order = Comparator.comparingDouble(Shop::each);
        matches.sort(buy ? order : order.reversed());
        String label = (stacks ? "  Stacks - " : "  Singles - ") + (buy ? "buy: " : "sell: ");
        if (matches.isEmpty()) say(client, label + "none found yet");
        for (Shop s : matches.subList(0, Math.min(3, matches.size()))) {
            BlockPos p = BlockPos.fromLong(s.pos());
            long away = Math.round(Math.sqrt(p.getSquaredDistance(client.player.getBlockPos())));
            String cost = s.quantity() == 1 ? money(s.price())
                    : s.quantity() + " for " + money(s.price()) + " (" + money(s.each()) + " each)";
            say(client, label + cost + " at " + p.toShortString() + " (" + away + " blocks)");
        }
    }

    private static String money(double v) {
        if (v >= 1e9) return "$" + trim(v / 1e9) + "B";
        if (v >= 1e6) return "$" + trim(v / 1e6) + "M";
        if (v >= 1e3) return "$" + trim(v / 1e3) + "K";
        return "$" + trim(v);
    }

    private static String trim(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("\\.?0+$", "");
    }

    private static void toggle(MinecraftClient client) {
        if (!(client.crosshairTarget instanceof BlockHitResult hit)
                || !(client.world.getBlockEntity(hit.getBlockPos()) instanceof SignBlockEntity sign)) {
            say(client, "Look at a shop sign, then press N");
            return;
        }
        Shop shop = read("", 0, sign.getFrontText());
        if (shop == null) shop = read("", 0, sign.getBackText());
        if (shop == null) return;
        boolean added = WATCHED.add(shop.item());
        if (!added) WATCHED.remove(shop.item());
        saveWatched();
        say(client, (added ? "Watching " : "Stopped watching ") + shop.item());
    }

    private static void say(MinecraftClient client, String message) {
        client.inGameHud.getChatHud().addMessage(Text.literal(message));
    }

    private static void load(Path path) {
        shopFile = path;
        SHOPS.clear();
        WATCHED.clear();
        dirty = false;
        try {
            Path watched = CONFIG.resolve("shopfinder-items.txt");
            if (Files.exists(watched)) {
                WATCHED.addAll(Files.readAllLines(watched));
            } else {
                WATCHED.addAll(List.of("diamond block", "emerald block", "gold block", "iron block",
                        "gold ore", "iron ore"));
                saveWatched();
            }
            if (!Files.exists(path)) return;
            for (String row : Files.readAllLines(path)) {
                String[] s = row.split("\t");
                Shop shop = new Shop(s[0], Long.parseLong(s[1]), Boolean.parseBoolean(s[2]),
                        Integer.parseInt(s[3]), Double.parseDouble(s[4]), s[5]);
                SHOPS.put(shop.dimension() + " " + shop.pos(), shop);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[shopfinder] could not load: " + e);
        }
    }

    private static void save() {
        List<String> rows = new ArrayList<>();
        for (Shop s : SHOPS.values()) {
            rows.add(String.join("\t", s.dimension(), "" + s.pos(), "" + s.buy(), "" + s.quantity(), "" + s.price(), s.item()));
        }
        try {
            Files.write(shopFile, rows);
            dirty = false;
        } catch (IOException e) {
            System.err.println("[shopfinder] could not save: " + e);
        }
    }

    private static void saveWatched() {
        try {
            Files.write(CONFIG.resolve("shopfinder-items.txt"), WATCHED);
        } catch (IOException e) {
            System.err.println("[shopfinder] could not save items: " + e);
        }
    }
}
