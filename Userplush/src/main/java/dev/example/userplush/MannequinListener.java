package dev.example.userplush;

import io.papermc.paper.event.player.PlayerPickEntityEvent;
import io.papermc.paper.event.player.PlayerPickItemEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class MannequinListener implements Listener {

    // 互換用に残す定数（現在のサイズ = 0.5倍）
    private static final double SCALE = 0.5;
    private static final double SEAT_Y = 0.0; // 地面にぴったり設置する

    private final Plugin plugin;
    private final MannequinItems items;

    // 抱っこ中（右クリック長押し中）の最終パーティクル時刻
    private final Map<UUID, Long> hugLastParticleMillis = new HashMap<>();
    private BukkitTask hugTask;

    public MannequinListener(Plugin plugin, MannequinItems items) {
        this.plugin = plugin;
        this.items = items;
    }

    // ---------- 配置:シフト+右クリック(ブロック) ----------
    @EventHandler
    public void onPlace(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.RIGHT_CLICK_AIR) return;

        ItemStack hand = e.getItem();
        UUID owner = items.readOwner(hand);
        if (owner == null) return;

        Player player = e.getPlayer();

        // 旧バージョンのアイテム（説明文なし等）は現在の形式に揃える
        if (items.needsNormalize(hand)) {
            hand = items.normalizeModel(hand);
            player.getInventory().setItemInMainHand(hand);
        }

        if (!player.isSneaking()) {
            // 通常の右クリックは「抱っこポーズ」(アイテム使用)に任せる。
            // 旧バージョンの頭アイテムが頭ブロックとして置かれるのだけ防ぐ。
            if (hand.getType() == Material.PLAYER_HEAD) e.setCancelled(true);
            startHug(player);
            return;
        }

        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return; // 設置はブロックへの右クリックのみ

        e.setCancelled(true);
        Block clicked = Objects.requireNonNull(e.getClickedBlock());
        Block target = clicked.getRelative(e.getBlockFace());
        if (!target.isReplaceable()) return;

        World world = target.getWorld();
        if (!world.getNearbyEntities(BoundingBox.of(target), items::isMannequin).isEmpty()) return;

        float yaw = Math.round((player.getYaw() + 180f) / 45f) * 45f; // プレイヤーの方を向く

        // 上面クリック時は、クリックしたブロックの上面にぴったり合わせる
        // （ハーフブロックや階段の上にも正しく設置できるようにする）
        double baseY = target.getLocation().getY() + SEAT_Y;
        if (e.getBlockFace() == BlockFace.UP) {
            double topY = 0;
            for (var box : clicked.getCollisionShape().getBoundingBoxes()) {
                topY = Math.max(topY, box.getMaxY());
            }
            if (topY > 0) {
                baseY = clicked.getLocation().getY() + topY;
            }
        }

        Location base = new Location(world, target.getX() + 0.5, baseY, target.getZ() + 0.5);
        base.setYaw(yaw);
        String name = items.readName(hand);
        String[] textures = items.readTextures(hand.getPersistentDataContainer());
        MannequinCommand.PlushSize size = items.readSize(hand.getPersistentDataContainer());

        ItemDisplay seat = world.spawn(base, ItemDisplay.class, d -> {
            d.getPersistentDataContainer().set(items.seatKey, PersistentDataType.BOOLEAN, true);
            d.setPersistent(true);
        });

        Mannequin m = world.spawn(base, Mannequin.class, mm -> {
            mm.setProfile(MannequinItems.profileOf(owner, name, textures[0], textures[1]));
            Objects.requireNonNull(mm.getAttribute(Attribute.SCALE)).setBaseValue(size.scale());
            mm.setImmovable(true);
            mm.setGravity(false);
            mm.setSilent(true);
            mm.setDescription(null);
            mm.setPersistent(true);
            mm.setRotation(yaw, 0f);
            mm.getPersistentDataContainer().set(items.ownerKey, PersistentDataType.STRING, owner.toString());
            mm.getPersistentDataContainer().set(items.nameKey, PersistentDataType.STRING, name);
            mm.getPersistentDataContainer().set(items.sizeKey, PersistentDataType.STRING, size.name());
            if (textures[0] != null && !textures[0].isBlank()) {
                mm.getPersistentDataContainer().set(items.texturesKey, PersistentDataType.STRING, textures[0]);
                mm.getPersistentDataContainer().set(items.texturesSigKey, PersistentDataType.STRING,
                        textures[1] != null ? textures[1] : "");
            }
        });
        seat.addPassenger(m); // 乗せると座りポーズになる

        world.playSound(base, Sound.BLOCK_WOOL_PLACE, 1f, 1f);
        if (player.getGameMode() != GameMode.CREATIVE) hand.subtract();
    }

    // ---------- 抱っこ開始（右クリック） ----------
    private void startHug(Player player) {

        long now = System.currentTimeMillis();
        Long last = hugLastParticleMillis.get(player.getUniqueId());

        // 連打・繰り返し発火の抑制
        if (last != null && now - last < 500) return;

        hugLastParticleMillis.put(player.getUniqueId(), now);
        emitHearts(player);
        player.playSound(player.getLocation(), Sound.BLOCK_WOOL_PLACE, 0.9f, 1f);
        ensureHugTask();
    }

    private void ensureHugTask() {
        if (hugTask != null && !hugTask.isCancelled()) return;
        hugTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickHug, 10L, 10L);
    }

    // 抱っこ中は3秒間隔でハートのパーティクルを出す
    private void tickHug() {

        long now = System.currentTimeMillis();

        for (UUID uuid : new ArrayList<>(hugLastParticleMillis.keySet())) {

            Player player = Bukkit.getPlayer(uuid);

            if (player == null || !player.isOnline() || !player.isHandRaised()
                    || items.readOwner(player.getInventory().getItemInMainHand()) == null) {
                hugLastParticleMillis.remove(uuid);
                continue;
            }

            long last = hugLastParticleMillis.getOrDefault(uuid, 0L);
            if (now - last >= 3000L) {
                hugLastParticleMillis.put(uuid, now);
                emitHearts(player);
            }
        }

        if (hugLastParticleMillis.isEmpty() && hugTask != null) {
            hugTask.cancel();
            hugTask = null;
        }
    }

    private void emitHearts(Player player) {
        Location loc = player.getLocation().add(0, 1.9, 0);
        player.spawnParticle(Particle.HEART, loc.getX(), loc.getY(), loc.getZ(),
                4, 0.25, 0.15, 0.25);
    }

    // ---------- 旧バージョンのアイテム表示を現在の形式に揃える ----------
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {

        Player player = e.getPlayer();
        var inventory = player.getInventory();

        for (int slot = 0; slot < 36; slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null) continue;
            ItemStack repaired = items.repairBrokenCopy(item);
            if (repaired != item) {
                inventory.setItem(slot, repaired);
            } else if (items.needsNormalize(item)) {
                inventory.setItem(slot, items.normalizeModel(item));
            }
        }

        ItemStack offHand = inventory.getItemInOffHand();
        if (offHand != null) {
            ItemStack repaired = items.repairBrokenCopy(offHand);
            if (repaired != offHand) {
                inventory.setItemInOffHand(repaired);
            } else if (items.needsNormalize(offHand)) {
                inventory.setItemInOffHand(items.normalizeModel(offHand));
            }
        }
    }

    // ---------- 持ち上げ:置いたぬいぐるみをシフト+右クリック ----------
    @EventHandler
    public void onPickUp(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof Mannequin m) || !items.isMannequin(m)) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return; // オフハンド分の二重発火を無視
        Player p = e.getPlayer();
        if (!p.isSneaking()) return;

        ItemStack item = removeAndToItem(m);
        if (p.getInventory().getItemInMainHand().isEmpty()) {
            p.getInventory().setItemInMainHand(item); // そのまま手に持つ
        } else {
            p.give(item); // 手がふさがっていればインベントリへ(満杯なら足元にドロップ)
        }
        p.playSound(p, Sound.ITEM_ARMOR_EQUIP_LEATHER, 1f, 1.2f);
    }

    // ---------- 抱っこ中に食べ終わってアイテムが消えないように ----------
    @EventHandler
    public void onConsume(PlayerItemConsumeEvent e) {
        if (items.readOwner(e.getItem()) != null) e.setCancelled(true);
    }

    // ---------- 殴ったらアイテムとしてドロップ（サバイバルのみ） ----------
    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Mannequin m) || !items.isMannequin(m)) return;
        e.setCancelled(true);

        if (e instanceof EntityDamageByEntityEvent by && by.getDamager() instanceof Player p) {
            Location loc = m.getLocation();
            ItemStack item = removeAndToItem(m);
            loc.getWorld().playSound(loc, Sound.BLOCK_WOOL_BREAK, 1f, 1f);

            // クリエイティブではドロップせず、そのまま消える（インベントリにも入らない）
            if (p.getGameMode() != GameMode.CREATIVE) {
                loc.getWorld().dropItemNaturally(loc, item);
            }
        }
    }

    /** 設置済みぬいぐるみ(と座席)を消して、同じUUIDのアイテムを返す */
    private ItemStack removeAndToItem(Mannequin m) {
        ItemStack item = itemFromEntity(m);

        Entity seat = m.getVehicle();
        m.remove();
        if (seat != null && items.isSeat(seat)) seat.remove();
        return item;
    }

    /** 設置済みマネキンのPDCから、同じ内容のぬいぐるみアイテムを作る（本体は消さない） */
    private ItemStack itemFromEntity(Mannequin m) {
        var pdc = m.getPersistentDataContainer();
        UUID owner = UUID.fromString(Objects.requireNonNull(pdc.get(items.ownerKey, PersistentDataType.STRING)));
        String name = Objects.requireNonNullElse(pdc.get(items.nameKey, PersistentDataType.STRING), "???");
        String[] textures = items.readTextures(pdc);
        return items.create(owner, name, textures[0], textures[1], items.readSize(pdc));
    }

    // ---------- クリエイティブでマネキンをCtrl+中クリックしても何もしない ----------
    @EventHandler
    public void onPickEntity(PlayerPickEntityEvent e) {
        if (!(e.getEntity() instanceof Mannequin m) || !items.isMannequin(m)) return;

        // デバッグコピーもスポーンエッグも出さず、そのまま無効化する
        e.setCancelled(true);
    }

    // ---------- ぬいぐるみアイテム自体のピック（Ctrl+中クリック）も無効化する ----------
    @EventHandler
    public void onPickItem(PlayerPickItemEvent e) {
        ItemStack item = e.getItem();
        if (item != null && items.readOwner(item) != null) {
            e.setCancelled(true);
        }
    }
}
