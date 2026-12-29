package goshkow.addhead;

import goshkow.addhead.api.HeadFormat;
import goshkow.addhead.api.HeadRenderOptions;
import goshkow.addhead.api.HeadRenderTarget;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.Optional;

/**
 * PlaceholderAPI bridge for AddHeads.
 *
 * <p>Different plugins expect different syntaxes, so the expansion exposes
 * multiple explicit formats instead of one overloaded placeholder.</p>
 */
public final class HeadPlaceholderExpansion extends PlaceholderExpansion {

    private final AddHeads plugin;

    public HeadPlaceholderExpansion(AddHeads plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean canRegister() {
        return true;
    }

    @Override
    public String getIdentifier() {
        return "addhead";
    }

    @Override
    public String getName() {
        return "player_head";
    }

    @Override
    public String getAuthor() {
        return "goshkow";
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer offlinePlayer, String identifier) {
        if (offlinePlayer == null || identifier == null) {
            return null;
        }
        if (!plugin.isPlaceholderFeatureEnabled()) {
            return "";
        }

        if (identifier.equals("head")) {
            // Existing component consumers expect JSON. MiniMessage needs a
            // separate explicit export because PlaceholderAPI returns strings.
            return formatPlaceholder(offlinePlayer, "json", HeadRenderTarget.CHAT);
        }

        if (identifier.equals("minimessage")) {
            return formatPlaceholder(offlinePlayer, identifier, HeadRenderTarget.CHAT);
        }

        if (identifier.equals("tab")) {
            if (!plugin.shouldRenderTabHeadFor(offlinePlayer.getUniqueId())) {
                return "";
            }
            AddHeadsApiProvider api = plugin.getApiProvider();
            String head = api.getTabHeadMarkup(offlinePlayer.getUniqueId(), offlinePlayer.getName());
            if (head.isBlank()) {
                return "";
            }
            return head + api.getSeparatorText(api.getDefaultOptions(HeadRenderTarget.TAB));
        }

        if (identifier.equals("texture_value") || identifier.equals("texture_signature")
                || identifier.equals("texture_hash") || identifier.equals("skin_ready")) {
            return formatPlaceholder(offlinePlayer, identifier, HeadRenderTarget.CUSTOM);
        }

        if (identifier.equals("tab_visible")) {
            return plugin.shouldRenderTabHeadFor(offlinePlayer.getUniqueId()) ? "true" : "false";
        }

        if (identifier.startsWith("format_")) {
            return formatPlaceholder(offlinePlayer, identifier.substring("format_".length()), HeadRenderTarget.CUSTOM);
        }

        if (identifier.startsWith("chat_")) {
            return formatPlaceholder(offlinePlayer, identifier.substring("chat_".length()), HeadRenderTarget.CHAT);
        }

        if (identifier.startsWith("tab_")) {
            if (!plugin.shouldRenderTabHeadFor(offlinePlayer.getUniqueId())) {
                return "";
            }
            return formatPlaceholder(offlinePlayer, identifier.substring("tab_".length()), HeadRenderTarget.TAB);
        }

        return null;
    }

    private String formatPlaceholder(OfflinePlayer player, String formatKey, HeadRenderTarget target) {
        Optional<HeadFormat> format = HeadFormat.fromKey(formatKey);
        if (format.isEmpty()) {
            return null;
        }

        HeadRenderOptions options = plugin.getApiProvider().getDefaultOptions(target);
        return plugin.getApiProvider().getFormattedHead(player.getUniqueId(), player.getName(), format.get(), options);
    }
}
