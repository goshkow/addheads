package goshkow.addhead;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Caches skin texture data so placeholders and chat decoration do not need to
 * resolve the same values repeatedly on hot paths.
 *
 * <p>The service refreshes online players on a configurable interval and can be
 * invalidated manually through the reload command or player lifecycle events.</p>
 */
public final class SkinService {

    private final AddHeads plugin;
    private final ConcurrentMap<UUID, Utils.TextureData> cache = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, CompletableFuture<Utils.TextureData>> pendingMojangLookups = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshCycleRunning = new AtomicBoolean(false);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5L))
            .build();
    private Schedulers.Handle refreshTask = Schedulers.Handle.NONE;
    private final Set<Schedulers.Handle> pendingAsync = ConcurrentHashMap.newKeySet();

    public SkinService(AddHeads plugin) {
        this.plugin = plugin;
    }

    public void start(long refreshTicks) {
        stop();
        if (refreshTicks > 0L) {
            // Skin resolution blocks on SkinsRestorer/Mojang HTTPS lookups, so
            // the refresh cycle must run off the ticking threads. Global work
            // (tab list names) is dispatched back inside refreshOnlinePlayers().
            refreshTask = Schedulers.runAsyncTimer(plugin, this::refreshOnlinePlayers, refreshTicks, refreshTicks);
        }
        scheduleAsync(this::refreshOnlinePlayers, 0L);
    }

    public void stop() {
        refreshTask.cancel();
        refreshTask = Schedulers.Handle.NONE;
        // One-shot async lookups queued before shutdown must not outlive the
        // plugin, or Paper nags about tasks still owned by a disabled plugin.
        for (Schedulers.Handle handle : pendingAsync) {
            handle.cancel();
        }
        pendingAsync.clear();
    }

    /**
     * Schedules a fire-and-forget async task and remembers its handle so
     * {@link #stop()} can cancel it while it is still queued. The handle is
     * dropped from the set as soon as the task starts running.
     */
    private Schedulers.Handle scheduleAsync(Runnable task, long delayTicks) {
        Schedulers.Handle[] holder = new Schedulers.Handle[1];
        Runnable tracked = () -> {
            pendingAsync.remove(holder[0]);
            task.run();
        };
        holder[0] = delayTicks > 0L
                ? Schedulers.runAsyncLater(plugin, tracked, delayTicks)
                : Schedulers.runAsync(plugin, tracked);
        if (holder[0] != Schedulers.Handle.NONE) {
            pendingAsync.add(holder[0]);
        }
        return holder[0];
    }

    public void clear() {
        cache.clear();
    }

    public void invalidate(UUID playerId) {
        if (playerId != null) {
            cache.remove(playerId);
        }
    }

    public void refresh(UUID playerId, String playerName) {
        if (playerId == null) {
            return;
        }

        // Resolution blocks on SkinsRestorer/Mojang HTTPS lookups, so the
        // public entry point always defers the work to an async thread. On
        // Paper that is the async pool, on Folia the async scheduler.
        scheduleAsync(() -> refreshNow(playerId, playerName), 0L);
    }

    private void refreshNow(UUID playerId, String playerName) {
        Utils.TextureData data = resolveTexture(playerId, playerName);
        if (data == null) {
            if (cache.remove(playerId) != null) {
                notifyTabProfileUpdated(playerId);
            }
            triggerPaperProfileLookup(playerId, playerName);
            triggerMojangLookup(playerId, playerName);
        } else {
            Utils.TextureData existing = cache.put(playerId, data);
            if (!Objects.equals(existing, data)) {
                notifySkinResolved(playerId, playerName, data);
                notifyTabProfileUpdated(playerId);
            }
        }
    }

    public void refreshLater(UUID playerId, String playerName, long delayTicks) {
        if (playerId == null) {
            return;
        }
        scheduleAsync(() -> refreshNow(playerId, playerName), delayTicks);
    }

    public void refreshOnlinePlayers() {
        // Guard against overlapping cycles while a previous run is still
        // resolving skins (e.g. during a slow Mojang lookup).
        if (!refreshCycleRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            for (Player player : Bukkit.getOnlinePlayers()) {
                // Already async: resolve inline instead of queueing another task.
                refreshNow(player.getUniqueId(), player.getName());
            }
        } finally {
            refreshCycleRunning.set(false);
        }
        Schedulers.runGlobal(plugin, plugin::refreshAllTabListNames);
    }

    public Utils.TextureData getTexture(UUID playerId, String playerName) {
        if (playerId == null) {
            return null;
        }
        Utils.TextureData cached = cache.get(playerId);
        if (cached != null) {
            return cached;
        }

        // Cold cache: resolving here would block the calling ticking thread
        // (the server thread on Paper, a region thread on Folia) on
        // SkinsRestorer/Mojang HTTPS lookups. Renderers fall back to a
        // name-based lookup while the cache is warmed asynchronously.
        scheduleAsync(() -> refreshNow(playerId, playerName), 0L);
        return null;
    }

    private Utils.TextureData resolveTexture(UUID playerId, String playerName) {
        String resolvedName = Utils.resolveName(playerId, playerName);
        List<ResolvedProperty> skinsRestorerProperties = getSkinsRestorerProperties(playerId, resolvedName);
        if (!skinsRestorerProperties.isEmpty()) {
            return toTextureData(skinsRestorerProperties);
        }

        List<ResolvedProperty> liveProfileProperties = getOnlinePlayerProperties(playerId);
        if (!liveProfileProperties.isEmpty()) {
            return toTextureData(liveProfileProperties);
        }

        return null;
    }

    private void triggerMojangLookup(UUID playerId, String playerName) {
        if (playerId == null || playerName == null || playerName.isBlank()) {
            return;
        }
        pendingMojangLookups.computeIfAbsent(playerId, ignored -> CompletableFuture
                .supplyAsync(() -> fetchMojangTexture(playerName))
                .whenComplete((textureData, throwable) -> {
                    pendingMojangLookups.remove(playerId);
                    if (throwable != null || textureData == null || textureData.value() == null || textureData.value().isBlank()) {
                        return;
                    }
                    Utils.TextureData existing = cache.put(playerId, textureData);
                    if (!Objects.equals(existing, textureData)) {
                        notifySkinResolved(playerId, playerName, textureData);
                    }
                    notifyTabProfileUpdated(playerId);
                }));
    }

    private void triggerPaperProfileLookup(UUID playerId, String playerName) {
        if (playerId == null || playerName == null || playerName.isBlank()) {
            return;
        }

        Schedulers.runAsync(plugin, () -> {
            try {
                PlayerProfile profile = Bukkit.createProfileExact(playerId, playerName);
                profile.update().whenComplete((updatedProfile, throwable) -> {
                    if (throwable != null || updatedProfile == null) {
                        return;
                    }

                    Utils.TextureData textureData = toTextureDataFromPaperProfile(updatedProfile.getProperties());
                    if (textureData == null || textureData.value() == null || textureData.value().isBlank()) {
                        return;
                    }

                    Utils.TextureData existing = cache.put(playerId, textureData);
                    if (!Objects.equals(existing, textureData)) {
                        notifySkinResolved(playerId, playerName, textureData);
                    }
                    notifyTabProfileUpdated(playerId);
                });
            } catch (RuntimeException exception) {
                plugin.getLogger().fine("Paper profile lookup failed for " + playerName + ": " + exception.getMessage());
            }
        });
    }

    private Utils.TextureData fetchMojangTexture(String playerName) {
        try {
            String encodedName = URLEncoder.encode(playerName, StandardCharsets.UTF_8);
            HttpRequest profileRequest = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + encodedName))
                    .GET()
                    .timeout(Duration.ofSeconds(10L))
                    .header("User-Agent", "AddHeads/" + plugin.getDescription().getVersion())
                    .build();

            HttpResponse<String> profileResponse = httpClient.send(profileRequest, HttpResponse.BodyHandlers.ofString());
            if (profileResponse.statusCode() != 200 || profileResponse.body() == null || profileResponse.body().isBlank()) {
                return null;
            }

            JsonElement profileElement = JsonParser.parseString(profileResponse.body());
            if (!profileElement.isJsonObject()) {
                return null;
            }

            JsonObject profileObject = profileElement.getAsJsonObject();
            String id = profileObject.has("id") ? profileObject.get("id").getAsString() : null;
            if (id == null || id.isBlank()) {
                return null;
            }

            HttpRequest textureRequest = HttpRequest.newBuilder()
                    .uri(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + id + "?unsigned=false"))
                    .GET()
                    .timeout(Duration.ofSeconds(10L))
                    .header("User-Agent", "AddHeads/" + plugin.getDescription().getVersion())
                    .build();

            HttpResponse<String> textureResponse = httpClient.send(textureRequest, HttpResponse.BodyHandlers.ofString());
            if (textureResponse.statusCode() != 200 || textureResponse.body() == null || textureResponse.body().isBlank()) {
                return null;
            }

            JsonElement textureElement = JsonParser.parseString(textureResponse.body());
            if (!textureElement.isJsonObject()) {
                return null;
            }

            JsonObject textureObject = textureElement.getAsJsonObject();
            if (!textureObject.has("properties") || !textureObject.get("properties").isJsonArray()) {
                return null;
            }

            for (JsonElement propertyElement : textureObject.getAsJsonArray("properties")) {
                if (!propertyElement.isJsonObject()) {
                    continue;
                }
                JsonObject propertyObject = propertyElement.getAsJsonObject();
                String name = propertyObject.has("name") ? propertyObject.get("name").getAsString() : null;
                String value = propertyObject.has("value") ? propertyObject.get("value").getAsString() : null;
                String signature = propertyObject.has("signature") ? propertyObject.get("signature").getAsString() : null;
                if ("textures".equals(name) && value != null && !value.isBlank()) {
                    return new Utils.TextureData(value, signature);
                }
            }
        } catch (IOException | InterruptedException | RuntimeException exception) {
            plugin.getLogger().fine("Mojang texture lookup failed for " + playerName + ": " + exception.getMessage());
        }
        return null;
    }

    private List<ResolvedProperty> getOnlinePlayerProperties(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return List.of();
        }

        PlayerProfile playerProfile = player.getPlayerProfile();
        if (playerProfile == null || !playerProfile.hasTextures()) {
            return List.of();
        }

        return toResolvedProperties(playerProfile.getProperties());
    }

    private List<ResolvedProperty> getSkinsRestorerProperties(UUID playerId, String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return List.of();
        }
        if (Bukkit.getPluginManager().getPlugin("SkinsRestorer") == null) {
            return List.of();
        }

        try {
            Class<?> providerClass = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
            Object api = providerClass.getMethod("get").invoke(null);
            Object playerStorage = api.getClass().getMethod("getPlayerStorage").invoke(api);
            Object optionalProperty = playerStorage.getClass()
                    .getMethod("getSkinForPlayer", UUID.class, String.class)
                    .invoke(playerStorage, playerId, playerName);

            if (!(optionalProperty instanceof Optional<?> optional) || optional.isEmpty()) {
                return List.of();
            }

            Object property = optional.get();
            String value = invokeString(property, "getValue");
            if (value == null) {
                value = invokeString(property, "value");
            }

            String signature = invokeString(property, "getSignature");
            if (signature == null) {
                signature = invokeString(property, "signature");
            }

            if (value == null || value.isBlank()) {
                return List.of();
            }

            return List.of(new ResolvedProperty("textures", value, signature));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return List.of();
        }
    }

    private List<ResolvedProperty> toResolvedProperties(Collection<?> properties) {
        List<ResolvedProperty> result = new ArrayList<>();
        for (Object property : properties) {
            String name = invokeString(property, "getName");
            String value = invokeString(property, "getValue");
            String signature = invokeString(property, "getSignature");
            if (name != null && value != null) {
                result.add(new ResolvedProperty(name, value, signature));
            }
        }
        return result;
    }

    private Utils.TextureData toTextureData(List<ResolvedProperty> properties) {
        for (ResolvedProperty property : properties) {
            if ("textures".equals(property.name) && property.value != null && !property.value.isBlank()) {
                return new Utils.TextureData(property.value, property.signature);
            }
        }
        return null;
    }

    private Utils.TextureData toTextureDataFromPaperProfile(Collection<?> properties) {
        for (Object property : properties) {
            String name = invokeString(property, "getName");
            String value = invokeString(property, "getValue");
            String signature = invokeString(property, "getSignature");
            if ("textures".equals(name) && value != null && !value.isBlank()) {
                return new Utils.TextureData(value, signature);
            }
        }
        return null;
    }

    private void notifyTabProfileUpdated(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return;
        }
        // Player-list writes must happen on the ticking thread that owns the player.
        Schedulers.runFor(plugin, player, () -> plugin.refreshTabListName(player));
    }

    private void notifySkinResolved(UUID playerId, String playerName, Utils.TextureData textureData) {
        plugin.fireSkinResolvedEvent(playerId, playerName, textureData);
    }

    private String invokeString(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            Object value = method.invoke(target);
            return value != null ? value.toString() : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private record ResolvedProperty(String name, String value, String signature) {
    }
}
