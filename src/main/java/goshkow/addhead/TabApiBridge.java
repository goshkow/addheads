package goshkow.addhead;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;

/**
 * Integrates AddHeads directly into TAB's own tablist formatting pipeline.
 *
 * <p>When TAB's tablist-name-formatting feature is enabled, TAB blocks
 * external display-name rewrites. Instead of fighting that, this bridge
 * registers a relational TAB placeholder and prepends it through TAB's
 * own TabListFormatManager.</p>
 */
public final class TabApiBridge {

    private static final String RELATIONAL_PLACEHOLDER = "%rel_addhead_tab_head%";
    private static final int PLACEHOLDER_REFRESH_MS = 1000;
    private static final long PREFIX_SYNC_TICKS = 20L;
    private static final LegacyComponentSerializer LEGACY_AMPERSAND = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private final AddHeads plugin;
    private final ConcurrentMap<UUID, String> externalPrefixes = new ConcurrentHashMap<>();
    private Plugin tabPlugin;
    private ClassLoader classLoader;
    private Object tabApi;
    private Object eventBus;
    private Object placeholderManager;
    private Class<?> eventHandlerClass;
    private Object relationalPlaceholder;
    private Object playerLoadHandler;
    private Object tabLoadHandler;
    private Schedulers.Handle prefixSyncTask = Schedulers.Handle.NONE;

    public TabApiBridge(AddHeads plugin) {
        this.plugin = plugin;
    }

    public boolean start() {
        tabPlugin = Bukkit.getPluginManager().getPlugin("TAB");
        if (tabPlugin == null) {
            return false;
        }

        try {
            classLoader = tabPlugin.getClass().getClassLoader();
            Class<?> tabApiClass = Class.forName("me.neznamy.tab.api.TabAPI", true, classLoader);
            tabApi = tabApiClass.getMethod("getInstance").invoke(null);
            if (tabApi == null) {
                return false;
            }

            eventBus = invoke(tabApi, "getEventBus");
            placeholderManager = invoke(tabApi, "getPlaceholderManager");
            eventHandlerClass = Class.forName("me.neznamy.tab.api.event.EventHandler", true, classLoader);

            if (!registerRelationalPlaceholder()) {
                stop();
                return false;
            }

            registerHandlers();
            Schedulers.runGlobal(plugin, this::refreshAll);
            Schedulers.runGlobalLater(plugin, this::refreshAll, 40L);
            prefixSyncTask = Schedulers.runGlobalTimer(plugin, this::syncPrefixes, PREFIX_SYNC_TICKS, PREFIX_SYNC_TICKS);
            plugin.getLogger().info("TAB detected. Direct TAB API tablist compatibility is enabled.");
            return true;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            plugin.getLogger().warning("Failed to initialize TAB API compatibility: " + exception.getMessage());
            stop();
            return false;
        }
    }

    public void stop() {
        prefixSyncTask.cancel();
        prefixSyncTask = Schedulers.Handle.NONE;
        clearAll();
        externalPrefixes.clear();
        unregister(playerLoadHandler);
        unregister(tabLoadHandler);
        unregisterPlaceholder();
        playerLoadHandler = null;
        tabLoadHandler = null;
        relationalPlaceholder = null;
        eventHandlerClass = null;
        placeholderManager = null;
        eventBus = null;
        tabApi = null;
        classLoader = null;
        tabPlugin = null;
    }

    public boolean isAvailable() {
        return tabApi != null;
    }

    public boolean isManagingTabFormatting() {
        return isAvailable() && invoke(tabApi, "getTabListFormatManager") != null;
    }

    public Component resolveBaseComponent(UUID playerId, String playerName) {
        Object tabPlayer = getTabPlayer(playerId, playerName);
        if (tabPlayer == null) {
            return null;
        }

        String prefix = resolveEffectivePrefix(tabPlayer);
        String name = resolveCurrentValue(tabPlayer, "getCustomName", "getOriginalRawName", playerName);
        String suffix = resolveCurrentValue(tabPlayer, "getCustomSuffix", "getOriginalRawSuffix", "");
        String merged = nullToEmpty(prefix) + nullToEmpty(name) + nullToEmpty(suffix);
        if (merged.isBlank()) {
            return playerName != null && !playerName.isBlank() ? Component.text(playerName) : null;
        }
        return LEGACY_AMPERSAND.deserialize(merged);
    }

    public void refreshViewer(Player viewer) {
        if (!isManagingTabFormatting() || viewer == null) {
            return;
        }

        Object viewerTabPlayer = getTabPlayer(viewer.getUniqueId(), viewer.getName());
        if (viewerTabPlayer == null) {
            return;
        }

        for (Player target : Bukkit.getOnlinePlayers()) {
            Object targetTabPlayer = getTabPlayer(target.getUniqueId(), target.getName());
            if (targetTabPlayer == null) {
                continue;
            }
            updateRelationalPlaceholder(viewerTabPlayer, targetTabPlayer);
        }
    }

    public void refreshTarget(Player target) {
        if (!isManagingTabFormatting() || target == null) {
            return;
        }

        Object targetTabPlayer = getTabPlayer(target.getUniqueId(), target.getName());
        if (targetTabPlayer == null) {
            return;
        }

        applyFormatting(targetTabPlayer);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            Object viewerTabPlayer = getTabPlayer(viewer.getUniqueId(), viewer.getName());
            if (viewerTabPlayer == null) {
                continue;
            }
            updateRelationalPlaceholder(viewerTabPlayer, targetTabPlayer);
        }
    }

    public void clearTarget(Player target) {
        if (!isManagingTabFormatting() || target == null) {
            return;
        }

        Object targetTabPlayer = getTabPlayer(target.getUniqueId(), target.getName());
        if (targetTabPlayer != null) {
            resetFormatting(targetTabPlayer);
        }
    }

    void forgetPlayer(UUID id) {
        externalPrefixes.remove(id);
    }

    public void refreshAll() {
        if (!isManagingTabFormatting()) {
            return;
        }

        Object[] tabPlayers = getOnlineTabPlayers();
        for (Object tabPlayer : tabPlayers) {
            applyFormatting(tabPlayer);
        }

        for (Object viewer : tabPlayers) {
            for (Object target : tabPlayers) {
                updateRelationalPlaceholder(viewer, target);
            }
        }
    }

    private boolean registerRelationalPlaceholder() {
        if (placeholderManager == null) {
            return false;
        }

        try {
            Class<?> biFunctionClass = Class.forName("java.util.function.BiFunction");
            Object function = Proxy.newProxyInstance(
                    classLoader,
                    new Class<?>[]{biFunctionClass},
                    (proxy, method, args) -> {
                        if ("apply".equals(method.getName()) && args != null && args.length == 2) {
                            return buildHeadValue(args[0], args[1]);
                        }
                        if (method.getDeclaringClass() == Object.class) {
                            return objectMethod(proxy, method.getName(), args);
                        }
                        return null;
                    }
            );

            Method method = placeholderManager.getClass().getMethod(
                    "registerRelationalPlaceholder",
                    String.class,
                    int.class,
                    java.util.function.BiFunction.class
            );
            relationalPlaceholder = method.invoke(placeholderManager, RELATIONAL_PLACEHOLDER, PLACEHOLDER_REFRESH_MS, function);
            return relationalPlaceholder != null;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            plugin.getLogger().warning("Failed to register TAB relational placeholder: " + exception.getMessage());
            relationalPlaceholder = null;
            return false;
        }
    }

    private void unregisterPlaceholder() {
        if (placeholderManager == null || relationalPlaceholder == null) {
            return;
        }
        try {
            Method method = placeholderManager.getClass().getMethod("unregisterPlaceholder", Class.forName("me.neznamy.tab.api.placeholder.Placeholder", true, classLoader));
            method.invoke(placeholderManager, relationalPlaceholder);
        } catch (ReflectiveOperationException ignored) {
            try {
                placeholderManager.getClass().getMethod("unregisterPlaceholder", String.class)
                        .invoke(placeholderManager, RELATIONAL_PLACEHOLDER);
            } catch (ReflectiveOperationException ignoredAgain) {
                // Best effort only.
            }
        }
    }

    private void registerHandlers() throws ReflectiveOperationException {
        if (eventBus == null || eventHandlerClass == null) {
            return;
        }

        Class<?> eventBusClass = Class.forName("me.neznamy.tab.api.event.EventBus", true, classLoader);
        Class<?> playerLoadEventClass = Class.forName("me.neznamy.tab.api.event.player.PlayerLoadEvent", true, classLoader);
        Class<?> tabLoadEventClass = Class.forName("me.neznamy.tab.api.event.plugin.TabLoadEvent", true, classLoader);

        playerLoadHandler = createHandler(this::handlePlayerLoad);
        tabLoadHandler = createHandler(event -> handleTabLoad());

        Method registerMethod = eventBusClass.getMethod("register", Class.class, eventHandlerClass);
        registerMethod.invoke(eventBus, playerLoadEventClass, playerLoadHandler);
        registerMethod.invoke(eventBus, tabLoadEventClass, tabLoadHandler);
    }

    private Object createHandler(Consumer<Object> consumer) {
        return Proxy.newProxyInstance(
                classLoader,
                new Class<?>[]{eventHandlerClass},
                (proxy, method, args) -> {
                    if ("handle".equals(method.getName()) && args != null && args.length == 1) {
                        consumer.accept(args[0]);
                        return null;
                    }
                    if (method.getDeclaringClass() == Object.class) {
                        return objectMethod(proxy, method.getName(), args);
                    }
                    return null;
                }
        );
    }

    private Object objectMethod(Object proxy, String methodName, Object[] args) {
        return switch (methodName) {
            case "toString" -> "AddHeads-TAB-Handler";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == (args != null && args.length == 1 ? args[0] : null);
            default -> null;
        };
    }

    private void unregister(Object handler) {
        if (handler == null || eventBus == null || eventHandlerClass == null) {
            return;
        }
        try {
            Class<?> eventBusClass = Class.forName("me.neznamy.tab.api.event.EventBus", true, classLoader);
            eventBusClass.getMethod("unregister", eventHandlerClass).invoke(eventBus, handler);
        } catch (ReflectiveOperationException ignored) {
            // Best effort only.
        }
    }

    private void handlePlayerLoad(Object event) {
        UUID playerId = resolveEventPlayerId(event);
        if (playerId == null) {
            return;
        }

        Schedulers.runGlobal(plugin, () -> {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null) {
                return;
            }
            plugin.forgetTabBaseName(playerId);
            refreshTarget(player);
            refreshViewer(player);
        });
    }

    private void handleTabLoad() {
        Schedulers.runGlobal(plugin, () -> {
            placeholderManager = invoke(tabApi, "getPlaceholderManager");
            unregisterPlaceholder();
            registerRelationalPlaceholder();
            for (Player player : Bukkit.getOnlinePlayers()) {
                plugin.forgetTabBaseName(player.getUniqueId());
            }
            refreshAll();
        });
    }

    private UUID resolveEventPlayerId(Object event) {
        Object tabPlayer = invoke(event, "getPlayer");
        if (tabPlayer == null) {
            return null;
        }

        Object uuid = invoke(tabPlayer, "getUniqueId");
        return uuid instanceof UUID id ? id : null;
    }

    private Object[] getOnlineTabPlayers() {
        if (tabApi == null) {
            return new Object[0];
        }

        Object players = invoke(tabApi, "getOnlinePlayers");
        if (players instanceof Object[] array) {
            return array;
        }
        return new Object[0];
    }

    private Object getTabPlayer(UUID playerId, String playerName) {
        if (tabApi == null) {
            return null;
        }

        Object tabPlayer = null;
        if (playerId != null) {
            tabPlayer = invoke(tabApi, "getPlayer", UUID.class, playerId);
        }
        if (tabPlayer == null && playerName != null && !playerName.isBlank()) {
            tabPlayer = invoke(tabApi, "getPlayer", String.class, playerName);
        }
        return tabPlayer;
    }

    private void clearAll() {
        if (!isManagingTabFormatting()) {
            return;
        }
        for (Object tabPlayer : getOnlineTabPlayers()) {
            resetFormatting(tabPlayer);
        }
    }

    private void applyFormatting(Object tabPlayer) {
        Object formatManager = invoke(tabApi, "getTabListFormatManager");
        if (formatManager == null || tabPlayer == null) {
            return;
        }

        String basePrefix = resolveEffectivePrefix(tabPlayer);
        if (basePrefix == null) {
            basePrefix = "";
        }
        setStringValue(formatManager, "setPrefix", tabPlayer, RELATIONAL_PLACEHOLDER + basePrefix);
    }

    private void resetFormatting(Object tabPlayer) {
        Object formatManager = invoke(tabApi, "getTabListFormatManager");
        if (formatManager == null || tabPlayer == null) {
            return;
        }

        String currentCustom = invokeString(formatManager, "getCustomPrefix", tabPlayer);
        UUID id = resolveTabPlayerUuid(tabPlayer);
        String external = id == null ? null : externalPrefixes.remove(id);
        if (currentCustom == null || !currentCustom.startsWith(RELATIONAL_PLACEHOLDER)) {
            return;
        }

        // Restore another plugin's override, or hand the prefix back to TAB.
        setStringValue(formatManager, "setPrefix", tabPlayer, external);
    }

    private String resolveEffectivePrefix(Object tabPlayer) {
        Object formatManager = invoke(tabApi, "getTabListFormatManager");
        if (formatManager == null || tabPlayer == null) {
            return "";
        }

        return selectBasePrefix(
                resolveTabPlayerUuid(tabPlayer),
                invokeString(formatManager, "getCustomPrefix", tabPlayer),
                invokeString(formatManager, "getOriginalRawPrefix", tabPlayer)
        );
    }

    String selectBasePrefix(UUID id, String customPrefix, String originalPrefix) {
        if (id != null) {
            if (customPrefix == null) {
                externalPrefixes.remove(id);
            } else if (!customPrefix.startsWith(RELATIONAL_PLACEHOLDER)) {
                externalPrefixes.put(id, customPrefix);
            } else {
                String external = externalPrefixes.get(id);
                if (external != null) {
                    return external;
                }
            }
        }
        return selectBasePrefix(customPrefix, originalPrefix);
    }

    /**
     * Picks the prefix the head is prepended to. A custom prefix that starts
     * with our own placeholder is one we set earlier, so it may hold the prefix
     * of a group the player no longer has; TAB's configured prefix is the
     * current one. Custom prefixes set by other plugins are kept.
     */
    static String selectBasePrefix(String customPrefix, String originalPrefix) {
        if (customPrefix != null && !customPrefix.startsWith(RELATIONAL_PLACEHOLDER)) {
            return customPrefix;
        }
        return originalPrefix == null ? "" : originalPrefix;
    }

    /**
     * Our custom prefix hides TAB's own update after a group change, so
     * re-apply it for players whose configured prefix has changed. TAB has no
     * group change event, so this polls once a second. Methods are looked up
     * once per run, not per player.
     */
    private void syncPrefixes() {
        Object formatManager = invoke(tabApi, "getTabListFormatManager");
        if (formatManager == null) {
            return;
        }
        Object[] tabPlayers = getOnlineTabPlayers();
        if (tabPlayers.length == 0) {
            return;
        }
        Method customPrefix = findMethod(formatManager, "getCustomPrefix");
        Method originalPrefix = findMethod(formatManager, "getOriginalRawPrefix");
        for (Object tabPlayer : tabPlayers) {
            String custom = invokeString(formatManager, customPrefix, tabPlayer);
            String original = invokeString(formatManager, originalPrefix, tabPlayer);
            if (needsPrefixSync(custom, original)) {
                UUID id = resolveTabPlayerUuid(tabPlayer);
                if (id == null || !externalPrefixes.containsKey(id)) {
                    applyFormatting(tabPlayer);
                }
            }
        }
    }

    static boolean needsPrefixSync(String customPrefix, String originalPrefix) {
        return customPrefix != null
                && originalPrefix != null
                && customPrefix.startsWith(RELATIONAL_PLACEHOLDER)
                && !customPrefix.equals(RELATIONAL_PLACEHOLDER + originalPrefix);
    }

    private String resolveCurrentValue(Object tabPlayer, String customMethod, String originalMethod, String fallback) {
        Object formatManager = invoke(tabApi, "getTabListFormatManager");
        if (formatManager == null || tabPlayer == null) {
            return fallback;
        }

        String currentCustom = invokeString(formatManager, customMethod, tabPlayer);
        if (currentCustom != null) {
            return currentCustom;
        }

        String original = invokeString(formatManager, originalMethod, tabPlayer);
        return original != null ? original : fallback;
    }

    private void updateRelationalPlaceholder(Object viewerTabPlayer, Object targetTabPlayer) {
        if (relationalPlaceholder == null || viewerTabPlayer == null || targetTabPlayer == null) {
            return;
        }

        try {
            for (Method method : relationalPlaceholder.getClass().getMethods()) {
                if ("update".equals(method.getName()) && method.getParameterCount() == 2) {
                    method.invoke(relationalPlaceholder, viewerTabPlayer, targetTabPlayer);
                    return;
                }
                if ("updateValue".equals(method.getName()) && method.getParameterCount() == 3) {
                    method.invoke(relationalPlaceholder, viewerTabPlayer, targetTabPlayer, buildHeadValue(viewerTabPlayer, targetTabPlayer));
                    return;
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // Manual update is best-effort. Periodic refresh still keeps the placeholder alive.
        }
    }

    private String buildHeadValue(Object viewerTabPlayer, Object targetTabPlayer) {
        UUID viewerId = resolveTabPlayerUuid(viewerTabPlayer);
        UUID targetId = resolveTabPlayerUuid(targetTabPlayer);
        String targetName = resolveTabPlayerName(targetTabPlayer);

        if (!plugin.shouldRenderTabHeadFor(viewerId)) {
            return "";
        }

        String head = plugin.getApiProvider().getTabHeadMarkup(targetId, targetName);
        if (head == null || head.isBlank()) {
            return "";
        }
        return head + Utils.buildTabHeadSeparatorMarkup(plugin.getTabHeadSpacing());
    }

    private UUID resolveTabPlayerUuid(Object tabPlayer) {
        Object uuid = invoke(tabPlayer, "getUniqueId");
        return uuid instanceof UUID id ? id : null;
    }

    private String resolveTabPlayerName(Object tabPlayer) {
        Object name = invoke(tabPlayer, "getName");
        return name instanceof String text ? text : null;
    }

    private void setStringValue(Object target, String methodName, Object tabPlayer, String value) {
        try {
            for (Method method : target.getClass().getMethods()) {
                if (!method.getName().equals(methodName) || method.getParameterCount() != 2) {
                    continue;
                }
                method.invoke(target, tabPlayer, value);
                return;
            }
        } catch (ReflectiveOperationException ignored) {
            // Best effort only.
        }
    }

    private Object invoke(Object target, String methodName) {
        if (target == null) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private Object invoke(Object target, String methodName, Class<?> parameterType, Object argument) {
        if (target == null) {
            return null;
        }
        try {
            Method method = target.getClass().getMethod(methodName, parameterType);
            return method.invoke(target, argument);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private String invokeString(Object target, String methodName, Object argument) {
        return target == null ? null : invokeString(target, findMethod(target, methodName), argument);
    }

    private String invokeString(Object target, Method method, Object argument) {
        if (method == null || argument == null) {
            return null;
        }
        try {
            return method.invoke(target, argument) instanceof String text ? text : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private Method findMethod(Object target, String methodName) {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(methodName) && method.getParameterCount() == 1) {
                return method;
            }
        }
        return null;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
