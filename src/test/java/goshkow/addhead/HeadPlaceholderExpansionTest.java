package goshkow.addhead;

import com.google.gson.JsonObject;
import goshkow.addhead.api.AddHeadsAPI;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.gson.GsonDataComponentValue;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HeadPlaceholderExpansionTest {
    private static final UUID ID = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final String SKIN = "f2".repeat(32);
    private static final String TEXTURE = Base64.getEncoder().encodeToString(("""
            {"textures":{"CAPE":{"url":"https://textures.minecraft.net/texture/abc"},
            "SKIN":{"url":"http://textures.minecraft.net/texture/%s"}}}
            """).formatted(SKIN).getBytes(StandardCharsets.UTF_8));

    private final AddHeads plugin = mock(AddHeads.class);
    private final OfflinePlayer player = mock(OfflinePlayer.class);
    private final SkinService skins = mock(SkinService.class);
    private final AddHeadsApiProvider api = new AddHeadsApiProvider(plugin);
    private final HeadPlaceholderExpansion placeholders = new HeadPlaceholderExpansion(plugin);

    @BeforeEach
    void setUp() {
        when(player.getUniqueId()).thenReturn(ID);
        when(player.getName()).thenReturn("Notch");
        when(plugin.getApiProvider()).thenReturn(api);
        when(plugin.getSkinService()).thenReturn(skins);
        when(plugin.isPlaceholderFeatureEnabled()).thenReturn(true);
        when(plugin.shouldRenderTabHeadFor(ID)).thenReturn(true);
        when(plugin.getTabHeadSpacing()).thenReturn(2);
    }

    @Test
    void miniMessageParsesAsAnActualHeadAndJsonAliasesStillProduceComponents() {
        String tag = placeholders.onRequest(player, "minimessage");
        assertEquals("<head:" + ID + ">", tag);
        assertEquals(tag, placeholders.onRequest(player, "chat_minimessage"));
        assertEquals(tag, placeholders.onRequest(player, "format_minimessage"));
        assertEquals(ID, head(MiniMessage.miniMessage().deserialize(tag)).id());

        String json = placeholders.onRequest(player, "head");
        assertEquals(json, placeholders.onRequest(player, "chat_json"));
        PlayerHeadObjectContents cold = head(GsonComponentSerializer.gson().deserialize(json));
        assertEquals(ID, cold.id());
        assertNull(cold.name(), "Sending both name and id locks a cold profile to the default skin");
        assertTrue(cold.profileProperties().isEmpty());
    }

    @Test
    void offlineUuidUsesOnlyTheNameWhileTheCacheWarmsUp() {
        UUID offlineId = UUID.nameUUIDFromBytes("OfflinePlayer:Notch".getBytes(StandardCharsets.UTF_8));
        when(player.getUniqueId()).thenReturn(offlineId);
        assertEquals("<head:Notch>", placeholders.onRequest(player, "minimessage"));
        PlayerHeadObjectContents cold = head(api.getHeadComponent(offlineId, "Notch", null));
        assertEquals("Notch", cold.name());
        assertNull(cold.id());
        assertEquals("", Utils.buildMiniMessageHead(null, "Bob><red>"));
    }

    @Test
    void tabUsesTheSkinHashEvenWithAnUnsignedTextureAndACapeListedFirst() {
        when(skins.getTexture(ID, "Notch")).thenReturn(new Utils.TextureData(TEXTURE, null));
        String tag = "<head_texture:" + SKIN + ">";
        assertEquals(tag + Utils.buildHeadSeparatorText(2), placeholders.onRequest(player, "tab"));
        assertEquals(tag, placeholders.onRequest(player, "tab_signed_tag"));
        assertEquals(tag, placeholders.onRequest(player, "tab_texture_tag"));
        assertEquals(SKIN, placeholders.onRequest(player, "texture_hash"));
        assertEquals(TEXTURE, placeholders.onRequest(player, "texture_value"));
        assertEquals("", placeholders.onRequest(player, "texture_signature"));
        assertEquals("true", placeholders.onRequest(player, "skin_ready"));
        assertEquals("<head:" + ID + ">", placeholders.onRequest(player, "tab_id_tag"));
        assertEquals("<head:Notch>", placeholders.onRequest(player, "tab_name_tag"));
        assertEquals(TEXTURE, head(api.getHeadComponent(ID, "Notch", null)).profileProperties().getFirst().value());
    }

    @Test
    void cachedHashIsAlwaysDerivedFromTheSkinUrl() {
        assertEquals(new Utils.TextureData(TEXTURE, null), new Utils.TextureData(TEXTURE, null, SKIN));
        assertThrows(IllegalArgumentException.class, () -> new Utils.TextureData(TEXTURE, null, "abc"));
        assertEquals("", new Utils.TextureData(null, null).hash());
        String capeOnly = Base64.getEncoder().encodeToString("""
                {"textures":{"CAPE":{"url":"https://textures.minecraft.net/texture/abc"}}}
                """.getBytes(StandardCharsets.UTF_8));
        assertEquals("", new Utils.TextureData(capeOnly, null).hash());
    }

    @Test
    void tabFallsBackToIdentityOnAMissOrBadSkinDataAndHonorsVisibility() {
        String fallback = "<head:" + ID + ">" + Utils.buildHeadSeparatorText(2);
        assertEquals(fallback, placeholders.onRequest(player, "tab"));
        when(skins.getTexture(ID, "Notch")).thenReturn(new Utils.TextureData("not base64", null));
        assertEquals(fallback, placeholders.onRequest(player, "tab"));
        assertEquals("", placeholders.onRequest(player, "texture_hash"));
        when(plugin.shouldRenderTabHeadFor(ID)).thenReturn(false);
        assertEquals("", placeholders.onRequest(player, "tab"));
        assertEquals("", placeholders.onRequest(player, "tab_minimessage"));
        assertEquals("", placeholders.onRequest(player, "tab_signed_tag"));
        assertNull(placeholders.onRequest(player, "unknown"));
        when(plugin.isPlaceholderFeatureEnabled()).thenReturn(false);
        assertEquals("", placeholders.onRequest(player, "head"));
        assertEquals("", placeholders.onRequest(player, "minimessage"));
    }

    @Test
    void oldHelperUsesTheSameCacheAndPreservesTheSignature() {
        when(skins.getTexture(ID, "Notch")).thenReturn(new Utils.TextureData(TEXTURE, "signature"));
        try (var services = mockStatic(AddHeadsAPI.class)) {
            services.when(AddHeadsAPI::provider).thenReturn(api);
            PlayerHeadObjectContents profile = head(Utils.createHeadComponent(ID, "Notch"));
            assertEquals(TEXTURE, profile.profileProperties().getFirst().value());
            assertEquals("signature", profile.profileProperties().getFirst().signature());
            verify(skins).getTexture(ID, "Notch");
        }
    }

    @Test
    void legacyHoverContainsAnItemProfileWithoutAnObjectComponent() {
        Component marker = LegacyHead.create(ID, "Notch", new Utils.TextureData(TEXTURE, "signature"));
        assertEquals(LegacyHead.SYMBOL, assertInstanceOf(TextComponent.class, marker).content());
        var hover = assertInstanceOf(HoverEvent.ShowItem.class, marker.hoverEvent().value());
        assertEquals(Key.key("minecraft:player_head"), hover.item());
        JsonObject profile = assertInstanceOf(GsonDataComponentValue.class,
                hover.dataComponents().get(Key.key("minecraft:profile"))).element().getAsJsonObject();
        assertEquals("Notch", profile.get("name").getAsString());
        assertEquals(4, profile.getAsJsonArray("id").size());
        JsonObject property = profile.getAsJsonArray("properties").get(0).getAsJsonObject();
        assertEquals(TEXTURE, property.get("value").getAsString());
        assertEquals("signature", property.get("signature").getAsString());
    }

    @Test
    void prependingTheHeadPreservesExistingItemHoversAndClicks() {
        Component item = Component.text("[diamond]")
                .hoverEvent(HoverEvent.showItem(Key.key("minecraft:diamond"), 2))
                .clickEvent(ClickEvent.suggestCommand("/showitem"));
        Component decorated = Utils.prependHead(skins, item, ID, "Notch");
        assertEquals(item, decorated.children().getLast());
        assertEquals(ID, head(decorated.children().getFirst()).id());
    }

    private static PlayerHeadObjectContents head(Component component) {
        ObjectComponent object = assertInstanceOf(ObjectComponent.class, component);
        return assertInstanceOf(PlayerHeadObjectContents.class, object.contents());
    }
}
