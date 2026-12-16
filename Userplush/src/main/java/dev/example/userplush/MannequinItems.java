package dev.example.userplush;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import io.papermc.paper.persistence.PersistentDataContainerView;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** アイテム生成とPDCキーの管理（リソースパック不要で動作する） */
public final class MannequinItems {

    public final NamespacedKey ownerKey;       // スキン元のUUID
    public final NamespacedKey nameKey;        // 表示用の名前
    public final NamespacedKey seatKey;        // 座席エンティティの目印
    public final NamespacedKey texturesKey;    // 固定した textures プロパティ値
    public final NamespacedKey texturesSigKey; // textures プロパティの署名
    public final NamespacedKey sizeKey;        // ぬいぐるみのサイズ（SMALL/MEDIUM/LARGE/XLARGE）

    private static final Key HEAD_MODEL = Key.key("minecraft", "player_head");

    private final Plugin plugin;

    public MannequinItems(Plugin plugin) {
        this.plugin = plugin;
        // 名前空間は旧プラグイン名で固定し、既存アイテム／設置済みマネキンとの互換を保つ
        this.ownerKey = NamespacedKey.fromString("minimannequin:owner");
        this.nameKey = NamespacedKey.fromString("minimannequin:owner_name");
        this.seatKey = NamespacedKey.fromString("minimannequin:seat");
        this.texturesKey = NamespacedKey.fromString("minimannequin:skin_textures");
        this.texturesSigKey = NamespacedKey.fromString("minimannequin:skin_textures_sig");
        this.sizeKey = NamespacedKey.fromString("minimannequin:size");
    }

    /**
     * プロファイルを作る。
     * textures プロパティが渡された場合はそのスキンに固定され、
     * 後からスキンを変更してもこのプロファイルの見た目は変わらない。
     */
    public static ResolvableProfile profileOf(UUID uuid, @Nullable String name,
                                              @Nullable String texturesValue,
                                              @Nullable String texturesSignature) {

        var builder = ResolvableProfile.resolvableProfile().uuid(uuid);
        if (name != null && !name.isBlank()) builder.name(name);

        if (texturesValue != null && !texturesValue.isBlank()) {
            if (texturesSignature != null && !texturesSignature.isBlank()) {
                builder.addProperty(new ProfileProperty("textures", texturesValue, texturesSignature));
            } else {
                builder.addProperty(new ProfileProperty("textures", texturesValue));
            }
        }

        return builder.build();
    }

    /**
     * 現在のスキンの textures プロパティを非同期で解決する。
     * 戻り値は [値, 署名]（取れなかった場合は各要素null）。
     */
    public CompletableFuture<String[]> resolveTexturesAsync(UUID uuid, @Nullable String name,
                                                            @Nullable PlayerProfile knownProfile) {

        return CompletableFuture.supplyAsync(() -> {
            try {
                return resolveTexturesBlocking(uuid, name, knownProfile);
            } catch (Exception exception) {
                plugin.getLogger().warning(
                        "スキンの取得に失敗しました: " + name + " (" + uuid + "): "
                                + exception.getMessage());
                return new String[]{null, null};
            }
        });
    }

    private String[] resolveTexturesBlocking(UUID uuid, @Nullable String name,
                                             @Nullable PlayerProfile knownProfile) {

        String value = null;
        String signature = null;

        if (knownProfile != null) {
            for (ProfileProperty property : knownProfile.getProperties()) {
                if ("textures".equals(property.getName())) {
                    value = property.getValue();
                    signature = property.getSignature();
                    break;
                }
            }
        }

        if (value == null) {
            JsonObject property = fetchSessionTextures(uuid.toString().replace("-", ""));
            if (property != null) {
                value = property.get("value").getAsString();
                signature = property.has("signature") ? property.get("signature").getAsString() : null;
            }
        }

        if (value == null && name != null && !name.isBlank()) {
            String id = uuidByName(name);
            if (id != null) {
                JsonObject property = fetchSessionTextures(id);
                if (property != null) {
                    value = property.get("value").getAsString();
                    signature = property.has("signature") ? property.get("signature").getAsString() : null;
                }
            }
        }

        return new String[]{value, signature};
    }

    private JsonObject fetchSessionTextures(String undashedId) {

        String body = httpGet(
                "https://sessionserver.mojang.com/session/minecraft/profile/" + undashedId);
        if (body == null || body.isBlank()) return null;

        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            if (!root.has("properties")) return null;
            for (var node : root.getAsJsonArray("properties")) {
                JsonObject property = node.getAsJsonObject();
                if ("textures".equals(property.has("name") ? property.get("name").getAsString() : "")) {
                    return property;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private String uuidByName(String name) {

        String body = httpGet(
                "https://api.minecraftservices.com/minecraft/profile/lookup/name/"
                        + URLEncoder.encode(name, StandardCharsets.UTF_8));
        if (body == null || body.isBlank()) return null;

        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            if (root.has("id")) return root.get("id").getAsString();
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private String httpGet(String urlText) {

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(urlText).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "Userplush/1.0");
            connection.setRequestProperty("Accept", "application/json");

            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) return null;

            try (InputStream in = connection.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException exception) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /**
     * ぬいぐるみアイテム。
     * ・ベースはブロックではないアイテム(PAPER)。
     * ・見た目は item_model=player_head + PROFILE でプレイヤーの頭になる
     *   （アイコンも手持ちも頭表示。リソースパック不要。サイズは設置時に反映される）。
     * ・CONSUMABLE(アニメーション=BOW)を付けると、右クリック長押しで
     *   弓を構えるポーズ＝抱っこポーズになる。
     * ・スキンは入手時点の textures プロパティに固定されるため、
     *   後からスキンを変更しても以前入手したものはそのまま変わらない。
     */
    public ItemStack create(UUID uuid, String name,
                            @Nullable String texturesValue,
                            @Nullable String texturesSignature) {
        return create(uuid, name, texturesValue, texturesSignature, MannequinCommand.PlushSize.SMALL);
    }

    public ItemStack create(UUID uuid, String name,
                            @Nullable String texturesValue,
                            @Nullable String texturesSignature,
                            MannequinCommand.PlushSize size) {

        ItemStack item = ItemStack.of(Material.PAPER);
        item.setData(DataComponentTypes.ITEM_MODEL, HEAD_MODEL);
        item.setData(DataComponentTypes.PROFILE,
                profileOf(uuid, name, texturesValue, texturesSignature));
        item.setData(DataComponentTypes.ITEM_NAME, Component.text(name + " のぬいぐるみ"));
        item.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        item.setData(DataComponentTypes.LORE, plushLore());
        item.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable()
                .consumeSeconds(3600f)                               // 実質食べ終わらない長さ
                .animation(ItemUseAnimation.BOW)                     // 弓を構えるポーズ
                .sound(Key.key("minecraft", "intentionally_empty"))  // を使用中の音を消す
                .hasConsumeParticles(false)
                .build());

        item.editPersistentDataContainer(pdc -> {
            pdc.set(ownerKey, PersistentDataType.STRING, uuid.toString());
            pdc.set(nameKey, PersistentDataType.STRING, name);
            pdc.set(sizeKey, PersistentDataType.STRING, size.name());
            if (texturesValue != null && !texturesValue.isBlank()) {
                pdc.set(texturesKey, PersistentDataType.STRING, texturesValue);
                pdc.set(texturesSigKey, PersistentDataType.STRING,
                        texturesSignature != null ? texturesSignature : "");
            }
        });
        return item;
    }

    public @Nullable UUID readOwner(@Nullable ItemStack item) {
        if (item == null || item.isEmpty()) return null;
        String s = item.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        return s == null ? null : UUID.fromString(s);
    }

    public String readName(ItemStack item) {
        String s = item.getPersistentDataContainer().get(nameKey, PersistentDataType.STRING);
        return s == null ? "???" : s;
    }

    /** [textures値, 署名] を返す（無ければ各要素null） */
    public String[] readTextures(PersistentDataContainerView pdc) {
        String value = pdc.get(texturesKey, PersistentDataType.STRING);
        String signature = pdc.get(texturesSigKey, PersistentDataType.STRING);
        return new String[]{value, signature};
    }

    /** アイテム／エンティティに保存されたサイズ（無ければ現在のサイズ＝SMALL） */
    public MannequinCommand.PlushSize readSize(PersistentDataContainerView pdc) {
        String value = pdc.get(sizeKey, PersistentDataType.STRING);
        return MannequinCommand.PlushSize.byName(value);
    }

    /** 表示モデルと説明文が現在の形式かどうかを確認する */
    public boolean needsNormalize(ItemStack item) {
        if (readOwner(item) == null) return false;
        return !HEAD_MODEL.equals(item.getData(DataComponentTypes.ITEM_MODEL))
                || item.getData(DataComponentTypes.LORE) == null;
    }

    public ItemStack normalizeModel(ItemStack item) {
        if (needsNormalize(item)) {
            item.setData(DataComponentTypes.ITEM_MODEL, HEAD_MODEL);
            item.setData(DataComponentTypes.LORE, plushLore());
        }
        return item;
    }

    /**
     * PDC（所有者情報）が失われたコピーらしいアイテムをぬいぐるみとして作り直す。
     * プロファイルと使用アニメーションの両方を持つアイテムを対象とし、
     * 該当しない場合は元のアイテムをそのまま返す。
     */
    public ItemStack repairBrokenCopy(@Nullable ItemStack item) {

        if (item == null || item.isEmpty() || readOwner(item) != null) return item;

        ResolvableProfile profile = item.getData(DataComponentTypes.PROFILE);
        if (profile == null || profile.uuid() == null) return item;
        if (item.getData(DataComponentTypes.CONSUMABLE) == null) return item;

        String texturesValue = null;
        String signature = null;
        for (ProfileProperty property : profile.properties()) {
            if ("textures".equals(property.getName())) {
                texturesValue = property.getValue();
                signature = property.getSignature();
                break;
            }
        }

        String name = profile.name() != null && !profile.name().isBlank()
                ? profile.name() : "???";

        Component customName = item.getData(DataComponentTypes.ITEM_NAME);
        if (customName != null) {
            String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                    .plainText().serialize(customName);
            String suffix = " のぬいぐるみ";
            if (plain.endsWith(suffix)) {
                name = plain.substring(0, plain.length() - suffix.length());
            } else if (!plain.isBlank()) {
                name = plain;
            }
        }

        ItemStack repaired = create(profile.uuid(), name, texturesValue, signature,
                readSize(item.getPersistentDataContainer()));
        repaired.setAmount(item.getAmount());
        return repaired;
    }

    private static ItemLore plushLore() {
        return ItemLore.lore(List.of(
                Component.text("Shift+右クリックで設置", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("右クリックで抱っこ", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)
        ));
    }

    public boolean isMannequin(Entity e) {
        return e.getPersistentDataContainer().has(ownerKey, PersistentDataType.STRING);
    }

    public boolean isSeat(Entity e) {
        return e.getPersistentDataContainer().has(seatKey, PersistentDataType.BOOLEAN);
    }
}
