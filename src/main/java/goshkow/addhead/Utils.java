package goshkow.addhead;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import goshkow.addhead.api.AddHeadsAPI;
import goshkow.addhead.api.AddHeadsProvider;
import goshkow.addhead.api.SkinTexture;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared formatting and skin-resolution helpers.
 *
 * <p>Renderers use the shared cache. Only SkinService resolves remote skins.</p>
 */
public final class Utils {

    private static final Key DEFAULT_FONT = Key.key("minecraft", "default");
    private static final String HEAD_SEPARATOR = "\u200C";
    private static final Pattern PLAYER_NAME = Pattern.compile("[a-zA-Z0-9_]{1,16}");
    private static final Pattern TEXTURE_HASH = Pattern.compile("[a-fA-F0-9]{1,64}");
    private static final Pattern TEXTURE_URL_PATTERN =
            Pattern.compile("https?://textures\\.minecraft\\.net/texture/(" + TEXTURE_HASH.pattern() + ")");
    private static final boolean PLAYER_HEADS_AVAILABLE = detectPlayerHeads();

    private Utils() {
    }

    // Keep references to Adventure 4.25 classes inside NativeHead so the JVM can
    // link Utils on Paper 1.21.4–1.21.8, where those classes don't exist.
    private static boolean detectPlayerHeads() {
        try {
            Class.forName("net.kyori.adventure.text.object.PlayerHeadObjectContents", false, Component.class.getClassLoader());
            String version = Bukkit.getServer() == null ? null : Bukkit.getMinecraftVersion();
            return version == null || !version.matches("1\\.21(?:\\.[0-8])?");
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    public static boolean supportsPlayerHeads() {
        return PLAYER_HEADS_AVAILABLE;
    }

    public static Component prependHead(SkinService skinService, Component message, UUID playerId, String playerName) {
        return prependHead(skinService, message, playerId, playerName, 2, true);
    }

    public static Component prependHead(SkinService skinService, Component message, UUID playerId, String playerName, boolean appendSpace) {
        return prependHead(skinService, message, playerId, playerName, appendSpace ? 2 : 0, true);
    }

    public static Component prependHead(SkinService skinService, Component message, UUID playerId, String playerName, int separatorCount, boolean shadowEnabled) {
        Component builder = Component.empty()
                .append(createHeadComponent(skinService, playerId, playerName, shadowEnabled));
        if (separatorCount > 0) {
            builder = builder.append(headSeparator(separatorCount));
        }
        return builder.append(message);
    }

    public static Component prependTabHead(SkinService skinService, Component message, UUID playerId, String playerName, int separatorCount, boolean shadowEnabled) {
        Component builder = Component.empty()
                .append(createTabHeadComponent(skinService, playerId, playerName, shadowEnabled));
        if (separatorCount > 0) {
            builder = builder.append(tabSeparator(separatorCount));
        }
        return builder.append(message);
    }

    public static Component prependHead(Component message, UUID playerId, String playerName) {
        return prependHead(message, playerId, playerName, 2, true);
    }

    public static Component prependHead(Component message, UUID playerId, String playerName, boolean appendSpace) {
        return prependHead(message, playerId, playerName, appendSpace ? 2 : 0, true);
    }

    public static Component prependHead(Component message, UUID playerId, String playerName, int separatorCount, boolean shadowEnabled) {
        Component builder = Component.empty()
                .append(createHeadComponent(playerId, playerName, shadowEnabled));
        if (separatorCount > 0) {
            builder = builder.append(headSeparator(separatorCount));
        }
        return builder.append(message);
    }

    public static Component createHeadComponent(SkinService skinService, UUID playerId, String playerName) {
        return createHeadComponent(skinService, playerId, playerName, true);
    }

    public static Component createHeadComponent(SkinService skinService, UUID playerId, String playerName, boolean shadowEnabled) {
        String resolvedName = resolveName(playerId, playerName);
        TextureData textureData = getCurrentTextureData(skinService, playerId, resolvedName);
        return renderHead(playerId, resolvedName, textureData, shadowEnabled);
    }

    public static Component createTabHeadComponent(SkinService skinService, UUID playerId, String playerName, boolean shadowEnabled) {
        return resetTabHeadStyle(createHeadComponent(skinService, playerId, playerName, shadowEnabled));
    }

    public static Component createHeadComponent(UUID playerId, String playerName) {
        return createHeadComponent(playerId, playerName, true);
    }

    public static Component createHeadComponent(UUID playerId, String playerName, boolean shadowEnabled) {
        String resolvedName = resolveName(playerId, playerName);
        return renderHead(playerId, resolvedName, getCurrentTextureData(playerId, resolvedName), shadowEnabled);
    }

    private static Component renderHead(UUID id, String resolvedName, TextureData texture, boolean shadowEnabled) {
        String name = isPlayerName(resolvedName) ? resolvedName : null;
        if (texture == null || texture.value == null || texture.value.isBlank()) {
            texture = null;
            // Both fields without properties make a static default skin. Send a
            // single identifier so the client can resolve a dynamic profile.
            if (preferName(id, name)) {
                id = null;
            } else {
                name = null;
            }
        }
        Component head = supportsPlayerHeads()
                ? NativeHead.create(id, name, texture).hoverEvent(HoverEvent.showText(Component.text(resolvedName)))
                : LegacyHead.create(id, name, texture);
        return shadowEnabled ? head : head.shadowColor(ShadowColor.none());
    }

    public static TextureData getCurrentTextureData(SkinService skinService, UUID playerId, String playerName) {
        return skinService == null ? null : skinService.getTexture(playerId, playerName);
    }

    public static TextureData getCurrentTextureData(UUID playerId, String playerName) {
        AddHeadsProvider provider = AddHeadsAPI.provider();
        SkinTexture texture = provider == null ? null : provider.getSkinTexture(playerId, playerName);
        return texture == null ? null : new TextureData(texture.value(), texture.signature());
    }

    public static String resolveName(UUID playerId, String playerName) {
        if (playerName != null && !playerName.isBlank()) {
            return playerName;
        }
        if (playerId != null) {
            String offlineName = Bukkit.getOfflinePlayer(playerId).getName();
            if (offlineName != null && !offlineName.isBlank()) {
                return offlineName;
            }
            return playerId.toString();
        }
        return "Unknown";
    }

    public static String buildTabSignedTexture(SkinService skinService, UUID playerId, String playerName) {
        TextureData texture = getCurrentTextureData(skinService, playerId, playerName);
        if (texture == null || texture.signature == null || texture.signature.isBlank()) {
            return "";
        }
        return "<head:signed_texture:" + texture.value + ";" + texture.signature + ">";
    }

    public static String buildTabId(UUID playerId) {
        return buildTabHeadMarkup(playerId, null, null);
    }

    public static String buildTabName(String playerName) {
        return buildTabHeadMarkup(null, playerName, null);
    }

    public static String buildTabTexture(SkinService skinService, UUID playerId, String playerName) {
        String hash = buildTabTextureHash(skinService, playerId, playerName);
        return buildTabHeadMarkup(null, null, hash);
    }

    /**
     * Returns the raw Minecraft texture hash of the cached skin, or an empty
     * string when no texture is known yet.
     *
     * @param skinService shared skin cache
     * @param playerId    player id
     * @param playerName  player name
     * @return texture hash or an empty string
     */
    public static String buildTabTextureHash(SkinService skinService, UUID playerId, String playerName) {
        TextureData texture = getCurrentTextureData(skinService, playerId, playerName);
        return texture == null ? "" : texture.hash;
    }

    /**
     * Builds player-list head markup that TAB understands in both of its parsers
     * (the MiniMessage parser and TAB's own component parser):
     * {@code <head_texture:HASH>}, {@code <head:UUID>} or {@code <head:NAME>}.
     *
     * <p>Regression context for issue #6: earlier versions emitted
     * {@code <head:signed_texture:...>} / {@code <head:id:...>} / {@code <head:name:...>},
     * which TAB parses as head definitions named "signed_texture", "id" or
     * "name", and worked around that by forcing TAB's
     * {@code components.minimessage-support} to {@code false}.</p>
     *
     * @param playerId    player id, may be {@code null}
     * @param playerName  player name, may be {@code null}
     * @param textureHash cached texture hash, may be empty
     * @return TAB-compatible head markup or an empty string
     */
    public static String buildTabHeadMarkup(UUID playerId, String playerName, String textureHash) {
        if (textureHash != null && TEXTURE_HASH.matcher(textureHash).matches()) {
            return supportsPlayerHeads() ? "<head_texture:" + textureHash + ">" : LegacyHead.SYMBOL;
        }
        return buildMiniMessageHead(playerId, playerName);
    }

    /** Standard MiniMessage accepts an identity, not TAB's texture-hash extension. */
    public static String buildMiniMessageHead(UUID playerId, String playerName) {
        if (playerId == null && !isPlayerName(playerName)) {
            return "";
        }
        String identity = preferName(playerId, playerName) ? playerName : playerId.toString();
        return supportsPlayerHeads() ? "<head:" + identity + ">" : LegacyHead.SYMBOL;
    }

    private static boolean isPlayerName(String name) {
        return name != null && PLAYER_NAME.matcher(name).matches();
    }

    private static boolean preferName(UUID id, String name) {
        // Offline-mode UUIDs are not Mojang account ids. Older MiniMessage
        // versions also parse only version-4 UUIDs as UUIDs.
        return (id == null || id.version() != 4) && isPlayerName(name);
    }

    public static String buildSignedTextureValue(SkinService skinService, UUID playerId, String playerName) {
        TextureData texture = getCurrentTextureData(skinService, playerId, playerName);
        if (texture == null || texture.signature == null || texture.signature.isBlank()) {
            return "";
        }
        return texture.value + ";" + texture.signature;
    }

    private static Component resetTabHeadStyle(Component component) {
        return component
                .font(DEFAULT_FONT)
                .colorIfAbsent(NamedTextColor.WHITE)
                .decoration(TextDecoration.ITALIC, false)
                .decoration(TextDecoration.BOLD, false)
                .decoration(TextDecoration.OBFUSCATED, false)
                .decoration(TextDecoration.STRIKETHROUGH, false)
                .decoration(TextDecoration.UNDERLINED, false);
    }

    public static String buildHeadSeparatorText(int separatorCount) {
        if (separatorCount <= 0) {
            return "";
        }
        return HEAD_SEPARATOR.repeat(separatorCount);
    }

    public static String buildTabHeadSeparatorMarkup(int separatorCount) {
        if (separatorCount <= 0) {
            return "";
        }
        return "&l" + HEAD_SEPARATOR.repeat(separatorCount) + "&r";
    }

    private static Component tabSeparator(int separatorCount) {
        return headSeparator(separatorCount);
    }

    private static Component headSeparator(int separatorCount) {
        return Component.text(buildHeadSeparatorText(separatorCount))
                .font(DEFAULT_FONT)
                .color(NamedTextColor.WHITE)
                .shadowColor(ShadowColor.none())
                .decoration(TextDecoration.ITALIC, false)
                .decoration(TextDecoration.BOLD, true)
                .decoration(TextDecoration.OBFUSCATED, false)
                .decoration(TextDecoration.STRIKETHROUGH, false)
                .decoration(TextDecoration.UNDERLINED, false);
    }

    private static String extractTextureHash(String textureValue) {
        if (textureValue == null || textureValue.isBlank()) {
            return "";
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(textureValue), StandardCharsets.UTF_8);
            JsonElement current = JsonParser.parseString(decoded);
            // A profile may contain CAPE or ELYTRA before SKIN.
            for (String key : new String[]{"textures", "SKIN", "url"}) {
                if (current == null || !current.isJsonObject()) {
                    return "";
                }
                current = current.getAsJsonObject().get(key);
            }
            if (current != null && current.isJsonPrimitive() && current.getAsJsonPrimitive().isString()) {
                Matcher matcher = TEXTURE_URL_PATTERN.matcher(current.getAsString());
                if (matcher.matches()) {
                    return matcher.group(1);
                }
            }
        } catch (IllegalArgumentException | JsonParseException ignored) {
            // Malformed provider data. Fall back to the player's identity.
        }
        return "";
    }

    /**
     * The TAB relational placeholder runs once per viewer/target pair. Decode
     * the skin hash once per cached texture, not on every render.
     */
    public record TextureData(String value, String signature, String hash) {
        public TextureData(String value, String signature) {
            this(value, signature, null);
        }

        public TextureData {
            String decoded = extractTextureHash(value);
            if (hash != null && !hash.equals(decoded)) {
                throw new IllegalArgumentException("Texture hash does not match the skin property");
            }
            hash = decoded;
        }
    }
}
