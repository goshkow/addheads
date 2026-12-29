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
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Shared skin cache. A player has at most one lookup queued or running and
 * one delayed recheck. Only bookkeeping and dispatch take the service lock.
 * Blocking calls to skin providers always run outside it on async workers.
 */
public final class SkinService {

    static final int MAX_CONCURRENT = 4;
    static final int MAX_QUEUED = 256;
    static final int MAX_CACHED = 4096;
    private static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(15);

    private final AddHeads plugin;
    private final LongSupplier nanoTime;
    private final LinkedHashMap<UUID, CachedSkin> cache = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<UUID, Lookup> pending = new HashMap<>();
    private final Map<UUID, Lookup> delayed = new HashMap<>();
    private final ArrayDeque<Lookup> queue = new ArrayDeque<>();
    private int active;
    private int nextPlayer;
    private long generation;
    private boolean stopped;
    private Schedulers.Handle refreshTask = Schedulers.Handle.NONE;
    private Schedulers.Handle initialTask = Schedulers.Handle.NONE;
    private Schedulers.Handle cycleTask = Schedulers.Handle.NONE;
    private HttpClient httpClient;

    public SkinService(AddHeads plugin) {
        this(plugin, System::nanoTime);
    }

    SkinService(AddHeads plugin, LongSupplier nanoTime) {
        this.plugin = plugin;
        this.nanoTime = nanoTime;
    }

    public synchronized void start(long refreshTicks) {
        stop();
        httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5L)).build();
        stopped = false;
        long current = generation;
        Runnable cycle = () -> refreshOnlinePlayers(current);
        if (refreshTicks > 0L) {
            refreshTask = Schedulers.runAsyncTimer(plugin, cycle, refreshTicks, refreshTicks);
        }
        initialTask = Schedulers.runAsync(plugin, cycle);
    }

    public synchronized void stop() {
        stopped = true;
        generation++;
        nextPlayer = 0;
        refreshTask.cancel();
        initialTask.cancel();
        cycleTask.cancel();
        refreshTask = initialTask = cycleTask = Schedulers.Handle.NONE;
        clear();
        if (httpClient != null) {
            httpClient.shutdownNow();
            httpClient = null;
        }
    }

    public synchronized void clear() {
        cache.clear();
        queue.clear();
        delayed.values().forEach(lookup -> lookup.task.cancel());
        delayed.clear();
        pending.values().forEach(this::cancel);
        pending.clear();
    }

    public synchronized void invalidate(UUID playerId) {
        cache.remove(playerId);
        Lookup later = delayed.remove(playerId);
        if (later != null) {
            later.task.cancel();
        }
        Lookup lookup = pending.remove(playerId);
        if (lookup != null) {
            queue.remove(lookup);
            cancel(lookup);
            dispatch();
        }
    }

    private void cancel(Lookup lookup) {
        // A running third-party call may not be interruptible. It keeps its
        // slot until it exits, but loses the right to publish its result.
        if (!lookup.running && lookup.task != Schedulers.Handle.NONE) {
            lookup.task.cancel();
            active--;
        }
    }

    public synchronized void refresh(UUID playerId, String playerName) {
        if (playerId == null || stopped || !plugin.isEnabled() || pending.containsKey(playerId)
                || queue.size() >= MAX_QUEUED) {
            return;
        }
        CachedSkin cached = cache.get(playerId);
        if (cached != null && cached.failed && recent(cached)) {
            return;
        }
        Lookup lookup = new Lookup(playerId, playerName);
        pending.put(playerId, lookup);
        queue.addLast(lookup);
        dispatch();
    }

    public synchronized void refreshLater(UUID playerId, String playerName, long delayTicks) {
        if (playerId == null || stopped || !plugin.isEnabled() || delayed.containsKey(playerId)
                || delayed.size() >= MAX_QUEUED) {
            return;
        }
        Lookup lookup = new Lookup(playerId, playerName);
        lookup.task = Schedulers.runAsyncLater(plugin, () -> recheck(lookup), delayTicks);
        if (lookup.task != Schedulers.Handle.NONE) {
            delayed.put(playerId, lookup);
        }
    }

    private synchronized void recheck(Lookup lookup) {
        if (delayed.remove(lookup.id, lookup)) {
            refresh(lookup.id, lookup.name);
        }
    }

    synchronized void refreshAfterChat(UUID playerId, String playerName) {
        CachedSkin cached = cache.get(playerId);
        if (cached != null && !recent(cached) && !pending.containsKey(playerId) && !delayed.containsKey(playerId)
                && Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
            refreshLater(playerId, playerName, 20L);
        }
    }

    private boolean recent(CachedSkin cached) {
        return nanoTime.getAsLong() - cached.checkedAt < RETRY_NANOS;
    }

    public synchronized void refreshOnlinePlayers() {
        refreshOnlinePlayers(generation);
    }

    private synchronized void refreshOnlinePlayers(long current) {
        if (stopped || generation != current || cycleTask != Schedulers.Handle.NONE) {
            return;
        }
        // Bukkit's online player collection is a live view. Enumerate on
        // the global scheduler, then perform lookups through the same queue.
        cycleTask = Schedulers.runGlobal(plugin, () -> {
            synchronized (this) {
                if (stopped || generation != current) {
                    return;
                }
                cycleTask = Schedulers.Handle.NONE;
                // Resume after the last admitted player if a busy server
                // fills the queue, so the same tail isn't skipped each pass.
                List<? extends Player> players = List.copyOf(Bukkit.getOnlinePlayers());
                for (int i = 0; i < players.size() && queue.size() < MAX_QUEUED; i++) {
                    nextPlayer %= players.size();
                    Player player = players.get(nextPlayer++);
                    refresh(player.getUniqueId(), player.getName());
                }
            }
            plugin.refreshAllTabListNames();
        });
    }

    public synchronized Utils.TextureData getTexture(UUID playerId, String playerName) {
        if (playerId == null) {
            return null;
        }
        CachedSkin cached = cache.get(playerId);
        if (cached == null || (cached.texture == null && !recent(cached))) {
            refresh(playerId, playerName);
        }
        return cached == null ? null : cached.texture;
    }

    private void dispatch() {
        while (active < MAX_CONCURRENT && !queue.isEmpty()) {
            Lookup lookup = queue.removeFirst();
            active++;
            Player player = Bukkit.getPlayer(lookup.id);
            // Capture the live profile on the entity's owning thread on Folia.
            lookup.task = player == null
                    ? scheduleWorker(lookup, null)
                    : Schedulers.runFor(plugin, player, () -> captureProfile(lookup, player),
                            () -> Schedulers.runAsync(plugin, () -> retired(lookup)));
            if (lookup.task == Schedulers.Handle.NONE) {
                pending.remove(lookup.id, lookup);
                active--;
            }
        }
    }

    // Folia may retire an entity after accepting its task. Release the slot
    // outside the retirement callback and only if quit hasn't done so already.
    private synchronized void retired(Lookup lookup) {
        if (pending.get(lookup.id) == lookup) {
            finish(lookup);
        }
    }

    private void captureProfile(Lookup lookup, Player player) {
        Utils.TextureData live = null;
        try {
            PlayerProfile profile = player.getPlayerProfile();
            if (profile != null) {
                live = toTextureData(profile.getProperties());
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().fine("Cannot read live profile for " + lookup.id + ": " + exception.getMessage());
        }
        synchronized (this) {
            if (pending.get(lookup.id) != lookup) {
                return;
            }
            lookup.task = scheduleWorker(lookup, live);
            if (lookup.task == Schedulers.Handle.NONE) {
                finish(lookup);
            }
        }
    }

    private Schedulers.Handle scheduleWorker(Lookup lookup, Utils.TextureData live) {
        return Schedulers.runAsync(plugin, () -> {
            synchronized (this) {
                if (pending.get(lookup.id) != lookup) {
                    return;
                }
                lookup.running = true;
            }

            Utils.TextureData result = null;
            try {
                result = resolveTexture(lookup, live);
            } catch (RuntimeException exception) {
                plugin.getLogger().fine("Skin lookup failed for " + lookup.id + ": " + exception.getMessage());
            } finally {
                synchronized (this) {
                    try {
                        if (isCurrent(lookup)) {
                            remember(lookup, result);
                        }
                    } finally {
                        finish(lookup);
                    }
                }
            }
        });
    }

    private void finish(Lookup lookup) {
        pending.remove(lookup.id, lookup);
        active--;
        dispatch();
    }

    private synchronized boolean isCurrent(Lookup lookup) {
        return pending.get(lookup.id) == lookup && plugin.isEnabled();
    }

    private void remember(Lookup lookup, Utils.TextureData result) {
        CachedSkin previous = cache.get(lookup.id);
        Utils.TextureData old = previous == null ? null : previous.texture;
        // Preserve the last known skin if a provider is temporarily unavailable.
        cache.put(lookup.id, new CachedSkin(result == null ? old : result, nanoTime.getAsLong(), result == null));
        if (cache.size() > MAX_CACHED) {
            cache.pollFirstEntry();
        }
        if (result != null && !Objects.equals(result, old)) {
            plugin.fireSkinResolvedEvent(lookup.id, lookup.name, result);
            notifyTabProfileUpdated(lookup.id);
        }
    }

    private Utils.TextureData resolveTexture(Lookup lookup, Utils.TextureData live) {
        String name = Utils.resolveName(lookup.id, lookup.name);
        if (name.isBlank() || name.equals(lookup.id.toString())) {
            return live;
        }
        Utils.TextureData restored = getSkinsRestorerTexture(lookup.id, name);
        if (restored != null || live != null || !isCurrent(lookup)) {
            return restored != null ? restored : live;
        }
        // Keep the entire fallback chain in one bounded worker. Parallel
        // futures used to race each other and overwrite newer custom skins.
        try {
            PlayerProfile profile = Bukkit.createProfileExact(lookup.id, name);
            profile.complete(true);
            Utils.TextureData texture = toTextureData(profile.getProperties());
            if (texture != null) {
                return texture;
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().fine("Paper profile lookup failed for " + name + ": " + exception.getMessage());
        }
        return isCurrent(lookup) ? fetchMojangTexture(lookup, name) : null;
    }

    private Utils.TextureData fetchMojangTexture(Lookup lookup, String playerName) {
        HttpClient client;
        synchronized (this) {
            if (!isCurrent(lookup) || httpClient == null) {
                return null;
            }
            client = httpClient;
        }
        try {
            String encodedName = URLEncoder.encode(playerName, StandardCharsets.UTF_8);
            HttpRequest profileRequest = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.mojang.com/users/profiles/minecraft/" + encodedName))
                    .GET()
                    .timeout(Duration.ofSeconds(10L))
                    .header("User-Agent", "AddHeads/" + plugin.getDescription().getVersion())
                    .build();

            HttpResponse<String> profileResponse = client.send(profileRequest, HttpResponse.BodyHandlers.ofString());
            if (profileResponse.statusCode() != 200 || profileResponse.body() == null || profileResponse.body().isBlank()) {
                return null;
            }

            JsonElement profileElement = JsonParser.parseString(profileResponse.body());
            if (!profileElement.isJsonObject()) {
                return null;
            }

            JsonObject profileObject = profileElement.getAsJsonObject();
            String id = profileObject.has("id") ? profileObject.get("id").getAsString() : null;
            if (id == null || !id.matches("[0-9a-fA-F]{32}") || !isCurrent(lookup)) {
                return null;
            }

            HttpRequest textureRequest = HttpRequest.newBuilder()
                    .uri(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + id + "?unsigned=false"))
                    .GET()
                    .timeout(Duration.ofSeconds(10L))
                    .header("User-Agent", "AddHeads/" + plugin.getDescription().getVersion())
                    .build();

            HttpResponse<String> textureResponse = client.send(textureRequest, HttpResponse.BodyHandlers.ofString());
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
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().fine("Mojang texture lookup failed for " + playerName + ": " + exception.getMessage());
        }
        return null;
    }

    private Utils.TextureData getSkinsRestorerTexture(UUID playerId, String playerName) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
            return null;
        }

        try {
            Class<?> providerClass = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
            Object api = providerClass.getMethod("get").invoke(null);
            Object playerStorage = api.getClass().getMethod("getPlayerStorage").invoke(api);
            Object optionalProperty = playerStorage.getClass()
                    .getMethod("getSkinForPlayer", UUID.class, String.class)
                    .invoke(playerStorage, playerId, playerName);

            if (!(optionalProperty instanceof Optional<?> optional) || optional.isEmpty()) {
                return null;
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
                return null;
            }

            return new Utils.TextureData(value, signature);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private Utils.TextureData toTextureData(Collection<?> properties) {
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
        Schedulers.runFor(plugin, player, () -> {
            if (player.isOnline()) {
                plugin.refreshTabListName(player);
            }
        });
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

    private record CachedSkin(Utils.TextureData texture, long checkedAt, boolean failed) {
    }

    private static final class Lookup {
        final UUID id;
        final String name;
        Schedulers.Handle task = Schedulers.Handle.NONE;
        boolean running;

        Lookup(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
