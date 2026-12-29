package goshkow.addhead;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.gson.GsonDataComponentValue;

import java.util.Map;
import java.util.UUID;

/** Minecraft 1.21.4–1.21.8 can show a player head as an item hover, not inline. */
final class LegacyHead {
    static final String SYMBOL = "\u263A";
    private static final Key HEAD = Key.key("minecraft", "player_head");
    private static final Key PROFILE = Key.key("minecraft", "profile");

    private LegacyHead() {
    }

    static Component create(UUID id, String name, Utils.TextureData texture) {
        JsonObject profile = new JsonObject();
        if (id != null) {
            // The profile codec expects the four signed integers of the UUID.
            JsonArray parts = new JsonArray();
            parts.add((int) (id.getMostSignificantBits() >>> 32));
            parts.add((int) id.getMostSignificantBits());
            parts.add((int) (id.getLeastSignificantBits() >>> 32));
            parts.add((int) id.getLeastSignificantBits());
            profile.add("id", parts);
        }
        if (name != null) {
            profile.addProperty("name", name);
        }
        if (texture != null) {
            JsonObject property = new JsonObject();
            property.addProperty("name", "textures");
            property.addProperty("value", texture.value());
            if (texture.signature() != null && !texture.signature().isBlank()) {
                property.addProperty("signature", texture.signature());
            }
            JsonArray properties = new JsonArray();
            properties.add(property);
            profile.add("properties", properties);
        }
        return Component.text(SYMBOL).hoverEvent(HoverEvent.showItem(
                HEAD, 1, Map.of(PROFILE, GsonDataComponentValue.gsonDataComponentValue(profile))));
    }
}
