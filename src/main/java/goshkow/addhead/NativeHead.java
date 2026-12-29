package goshkow.addhead;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.object.ObjectContents;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;

import java.util.UUID;

/** Loaded only when the server supports Adventure player-head components. */
final class NativeHead {

    private NativeHead() {
    }

    static Component create(UUID id, String name, Utils.TextureData texture) {
        PlayerHeadObjectContents.Builder builder = ObjectContents.playerHead().hat(true);
        if (id != null) {
            builder.id(id);
        }
        if (name != null) {
            builder.name(name);
        }
        if (texture != null) {
            String signature = texture.signature();
            builder.profileProperty(signature == null || signature.isBlank()
                    ? PlayerHeadObjectContents.property("textures", texture.value())
                    : PlayerHeadObjectContents.property("textures", texture.value(), signature));
        }
        return Component.object(builder.build());
    }
}
