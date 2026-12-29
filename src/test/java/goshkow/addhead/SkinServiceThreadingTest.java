package goshkow.addhead;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that AddHeads never resolves skins (which blocks on
 * SkinsRestorer/Mojang HTTPS lookups) on a ticking thread, and that player-list
 * refreshes are dispatched back to the global thread through
 * {@link Schedulers}.
 *
 * <p>Regression tests for issue #9 (watchdog freeze caused by synchronous skin
 * resolution) and issue #7 (Folia rejects {@code BukkitScheduler}).</p>
 */
class SkinServiceThreadingTest {

    private MockedStatic<Bukkit> bukkit;
    private BukkitScheduler scheduler;
    private AddHeads plugin;
    private SkinService skinService;
    private PluginManager plugins;
    private final ArrayDeque<Runnable> workers = new ArrayDeque<>();
    private final ArrayDeque<Runnable> global = new ArrayDeque<>();
    private long now;

    @BeforeEach
    void setUp() {
        scheduler = mock(BukkitScheduler.class);
        plugin = mock(AddHeads.class);
        when(plugin.isEnabled()).thenReturn(true);
        plugins = mock(PluginManager.class);
        when(scheduler.runTaskAsynchronously(any(), any(Runnable.class))).thenAnswer(invocation -> {
            workers.addLast(invocation.getArgument(1));
            return mock(BukkitTask.class);
        });
        when(scheduler.runTask(any(), any(Runnable.class))).thenAnswer(invocation -> {
            global.addLast(invocation.getArgument(1));
            return mock(BukkitTask.class);
        });
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
        // Unknown offline players make Utils.resolveName fall back to the UUID string.
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(mock(OfflinePlayer.class));
        skinService = new SkinService(plugin, () -> now);
    }

    @AfterEach
    void tearDown() {
        skinService.stop();
        bukkit.close();
    }

    private BukkitTask stubAsyncTimer() {
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskTimerAsynchronously(any(), any(Runnable.class), anyLong(), anyLong()))
                .thenReturn(task);
        return task;
    }

    @Test
    void startSchedulesRefreshCycleOffTheTickingThreads() {
        stubAsyncTimer();

        skinService.start(6000L);

        verify(scheduler).runTaskTimerAsynchronously(eq(plugin), any(Runnable.class), eq(6000L), eq(6000L));
        verify(scheduler, never()).scheduleSyncRepeatingTask(any(), any(Runnable.class), anyLong(), anyLong());
        // The immediate first pass is off the ticking threads as well.
        verify(scheduler).runTaskAsynchronously(eq(plugin), any(Runnable.class));
    }

    @Test
    void stopCancelsTheRefreshCycle() {
        BukkitTask task = stubAsyncTimer();

        skinService.start(6000L);
        skinService.stop();

        verify(task).cancel();
    }

    @Test
    void refreshAlwaysDefersToTheAsyncScheduler() {
        skinService.refresh(UUID.randomUUID(), "Notch");

        verify(scheduler).runTaskAsynchronously(eq(plugin), any(Runnable.class));
        // No work is queued on the global thread and nothing is resolved inline.
        verify(scheduler, never()).runTask(any(), any(Runnable.class));
        bukkit.verify(() -> Bukkit.getPluginManager(), never());
    }

    @Test
    void refreshLaterUsesADelayedAsyncTask() {
        skinService.refreshLater(UUID.randomUUID(), "Notch", 20L);

        verify(scheduler).runTaskLaterAsynchronously(eq(plugin), any(Runnable.class), eq(20L));
        verify(scheduler, never()).runTaskLater(any(), any(Runnable.class), anyLong());
    }

    @Test
    void getTextureWithColdCacheReturnsNullAndWarmsAsynchronously() {
        Utils.TextureData texture = skinService.getTexture(UUID.randomUUID(), "Notch");

        assertNull(texture);
        verify(scheduler).runTaskAsynchronously(eq(plugin), any(Runnable.class));
        bukkit.verify(() -> Bukkit.getPluginManager(), never());
    }

    @Test
    void refreshCycleDispatchesTabRefreshBackToTheGlobalThread() {
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
        stubAsyncTimer();

        skinService.start(6000L);

        ArgumentCaptor<Runnable> cycleCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskTimerAsynchronously(eq(plugin), cycleCaptor.capture(), eq(6000L), eq(6000L));
        cycleCaptor.getValue().run();

        ArgumentCaptor<Runnable> globalCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTask(eq(plugin), globalCaptor.capture());
        globalCaptor.getValue().run();
        verify(plugin).refreshAllTabListNames();
    }

    @Test
    void refreshCycleWithOnlinePlayersStillRunsOffTheTickingThreads() {
        UUID playerId = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(playerId);
        // Unknown name: resolution yields nothing, so no follow-up profile or
        // Mojang lookups are triggered either.
        when(player.getName()).thenReturn(null);
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player));

        skinService.refreshOnlinePlayers();

        // Enumerate the live collection on the global thread. The actual
        // lookup still goes through a bounded async worker.
        verify(scheduler).runTask(eq(plugin), any(Runnable.class));
        bukkit.verify(Bukkit::getOnlinePlayers, never());
        global.removeFirst().run();
        assertEquals(1, workers.size());
        workers.removeFirst().run();
        assertTrue(workers.isEmpty());
    }

    @Test
    void disabledPluginDropsSchedulingInsteadOfThrowing() {
        when(plugin.isEnabled()).thenReturn(false);

        skinService.refreshLater(UUID.randomUUID(), "Steve", 40L);

        verify(scheduler, never()).runTaskLaterAsynchronously(any(), any(Runnable.class), anyLong());
    }

    @Test
    void stopCancelsQueuedOneShotAsyncTasks() {
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskLaterAsynchronously(any(), any(Runnable.class), anyLong())).thenReturn(task);

        skinService.refreshLater(UUID.randomUUID(), "Steve", 40L);
        skinService.stop();

        verify(task).cancel();
    }

    @Test
    void repeatedColdReadsShareOneLookupAndFailuresBackOff() {
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 1000; i++) {
            assertNull(skinService.getTexture(id, null));
            skinService.refresh(id, null);
        }
        assertEquals(1, workers.size());
        workers.removeFirst().run();
        now = TimeUnit.SECONDS.toNanos(14);
        assertNull(skinService.getTexture(id, null));
        skinService.refresh(id, null);
        assertTrue(workers.isEmpty());
        now = TimeUnit.SECONDS.toNanos(15);
        assertNull(skinService.getTexture(id, null));
        assertEquals(1, workers.size());
    }

    @Test
    void concurrentWorkAndBacklogAreBoundedAndRejectedIdsCanRetry() {
        int capacity = SkinService.MAX_CONCURRENT + SkinService.MAX_QUEUED;
        UUID last = new UUID(0, capacity);
        for (int i = 0; i <= capacity; i++) {
            skinService.refresh(new UUID(0, i), null);
        }
        assertEquals(SkinService.MAX_CONCURRENT, workers.size());
        int resolved = 0;
        while (!workers.isEmpty()) {
            assertTrue(workers.size() <= SkinService.MAX_CONCURRENT);
            workers.removeFirst().run();
            resolved++;
        }
        assertEquals(capacity, resolved);
        skinService.refresh(last, null);
        assertEquals(1, workers.size());
    }

    @Test
    void fullRefreshQueueResumesWithTheNextPlayerOnTheNextPass() {
        int capacity = SkinService.MAX_CONCURRENT + SkinService.MAX_QUEUED;
        for (int i = 0; i < capacity - 1; i++) {
            skinService.refresh(new UUID(0, i), null);
        }
        Player first = mock(Player.class);
        Player second = mock(Player.class);
        UUID firstId = UUID.randomUUID();
        when(first.getUniqueId()).thenReturn(firstId);
        when(second.getUniqueId()).thenReturn(UUID.randomUUID());
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(first, second));
        skinService.refreshOnlinePlayers();
        global.removeFirst().run();
        verify(second, never()).getUniqueId();
        skinService.invalidate(firstId);
        skinService.refreshOnlinePlayers();
        global.removeFirst().run();
        verify(first).getUniqueId();
        verify(second).getUniqueId();
    }

    @Test
    void retiringAnEntityReleasesItsWorkerSlotEvenWithoutAQuitNotification() {
        UUID id = UUID.randomUUID();
        Player player = mock(Player.class);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
        ArrayDeque<Runnable> retired = new ArrayDeque<>();
        try (MockedStatic<Schedulers> schedulers = mockStatic(Schedulers.class, CALLS_REAL_METHODS)) {
            schedulers.when(() -> Schedulers.runFor(eq(plugin), eq(player), any(), any())).thenAnswer(invocation -> {
                retired.add(invocation.getArgument(3));
                return (Schedulers.Handle) () -> {};
            });
            skinService.refresh(id, "Steve");
            for (int i = 0; i < SkinService.MAX_CONCURRENT; i++) {
                skinService.refresh(UUID.randomUUID(), null);
            }
            assertEquals(SkinService.MAX_CONCURRENT - 1, workers.size());
            retired.removeFirst().run();
            workers.removeLast().run();
            assertEquals(SkinService.MAX_CONCURRENT, workers.size());
            verify(player, never()).getPlayerProfile();
        }
    }

    @Test
    void delayedRechecksCoalesceAndQuitInvalidatesEvenADispatchedCallback() {
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskLaterAsynchronously(any(), any(Runnable.class), anyLong())).thenReturn(task);
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 500; i++) {
            skinService.refreshLater(id, "Steve", 20L);
        }
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskLaterAsynchronously(eq(plugin), callback.capture(), eq(20L));
        skinService.invalidate(id);
        verify(task).cancel();
        skinService.refreshLater(id, "Steve", 20L);
        callback.getValue().run();
        assertTrue(workers.isEmpty());
    }

    @Test
    void aLateAnswerCannotReplaceANewSessionWithTheSameUuid() {
        UUID id = UUID.randomUUID();
        PlayerProfile old = profile("old");
        PlayerProfile fresh = profile("fresh");
        bukkit.when(() -> Bukkit.createProfileExact(id, "Alex")).thenReturn(old, fresh);
        when(old.complete(true)).thenAnswer(invocation -> {
            skinService.invalidate(id);
            skinService.refresh(id, "Alex");
            return true;
        });
        skinService.refresh(id, "Alex");
        workers.removeFirst().run();
        assertNull(skinService.getTexture(id, "Alex"));
        assertEquals(1, workers.size());
        workers.removeFirst().run();
        Utils.TextureData texture = new Utils.TextureData("fresh", null);
        assertEquals(texture, skinService.getTexture(id, "Alex"));
        verify(plugin, times(1)).fireSkinResolvedEvent(eq(id), eq("Alex"), any());
        verify(plugin).fireSkinResolvedEvent(id, "Alex", texture);
    }

    @Test
    void stoppingDuringAProviderCallDiscardsResultAndTheRestOfTheQueue() {
        UUID id = UUID.randomUUID();
        PlayerProfile old = profile("old");
        bukkit.when(() -> Bukkit.createProfileExact(id, "Steve")).thenReturn(old);
        when(old.complete(true)).thenAnswer(invocation -> {
            skinService.stop();
            return true;
        });
        skinService.refresh(id, "Steve");
        for (int i = 0; i < 20; i++) {
            skinService.refresh(UUID.randomUUID(), "Other");
        }
        while (!workers.isEmpty()) {
            workers.removeFirst().run();
        }
        assertNull(skinService.getTexture(id, "Steve"));
        assertTrue(workers.isEmpty());
        verify(plugin, never()).fireSkinResolvedEvent(any(), any(), any());
    }

    @Test
    void liveProfileIsCapturedOnOwningSchedulerAndLastGoodSkinSurvivesFailure() {
        UUID id = UUID.randomUUID();
        Player player = mock(Player.class);
        PlayerProfile live = profile("custom");
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player, player, null);
        when(player.getPlayerProfile()).thenReturn(live);
        skinService.refresh(id, "Alex");
        verify(player, never()).getPlayerProfile();
        global.removeFirst().run();
        verify(player).getPlayerProfile();
        workers.removeFirst().run();
        bukkit.verify(() -> Bukkit.createProfileExact(id, "Alex"), never());
        skinService.refresh(id, null);
        workers.removeFirst().run();
        assertEquals(new Utils.TextureData("custom", null), skinService.getTexture(id, "Alex"));
        verify(plugin, times(1)).fireSkinResolvedEvent(eq(id), eq("Alex"), any());
    }

    @Test
    void chatProbesAreThrottledAndRequireSkinsRestorer() {
        UUID id = UUID.randomUUID();
        PlayerProfile profile = profile("custom");
        bukkit.when(() -> Bukkit.createProfileExact(id, "Alex")).thenReturn(profile);
        skinService.refresh(id, "Alex");
        workers.removeFirst().run();
        skinService.refreshAfterChat(id, "Alex");
        now = TimeUnit.SECONDS.toNanos(20);
        skinService.refreshAfterChat(id, "Alex");
        verify(scheduler, never()).runTaskLaterAsynchronously(any(), any(Runnable.class), anyLong());
        when(plugins.isPluginEnabled("SkinsRestorer")).thenReturn(true);
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskLaterAsynchronously(any(), any(Runnable.class), anyLong())).thenReturn(task);
        for (int i = 0; i < 100; i++) {
            skinService.refreshAfterChat(id, "Alex");
        }
        verify(scheduler).runTaskLaterAsynchronously(eq(plugin), any(Runnable.class), eq(20L));
    }

    @Test
    void chatRendererDoesNotScheduleARefreshPerViewer() {
        SkinService skins = mock(SkinService.class);
        AsyncChatEvent event = mock(AsyncChatEvent.class);
        Player player = mock(Player.class);
        ChatRenderer renderer = mock(ChatRenderer.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Steve");
        when(event.getPlayer()).thenReturn(player);
        when(event.renderer()).thenReturn(renderer);
        when(plugin.isChatFeatureEnabled()).thenReturn(true);
        new AsyncChatListener(plugin, skins).onChat(event);
        ArgumentCaptor<ChatRenderer> captor = ArgumentCaptor.forClass(ChatRenderer.class);
        verify(event).renderer(captor.capture());
        for (int i = 0; i < 500; i++) {
            captor.getValue().render(player, null, null, player);
        }
        verify(skins).refreshAfterChat(id, "Steve");
        verify(skins, never()).refreshLater(any(), any(), anyLong());
    }

    @Test
    void joinUsesSingleTabAndSkinRechecksAndSkipsTheTabWriteAfterQuit() {
        SkinService skins = mock(SkinService.class);
        Player player = mock(Player.class);
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Alex");
        when(event.getPlayer()).thenReturn(player);
        new SkinSyncListener(plugin, skins).onJoin(event);
        ArgumentCaptor<Runnable> later = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).runTaskLater(eq(plugin), later.capture(), eq(40L));
        verify(skins).refresh(id, "Alex");
        verify(skins).refreshLater(eq(id), eq("Alex"), anyLong());
        when(player.isOnline()).thenReturn(false);
        later.getValue().run();
        verify(plugin).refreshTabView(player);
        verify(plugin).refreshTabListName(player);
    }

    private PlayerProfile profile(String texture) {
        PlayerProfile profile = mock(PlayerProfile.class);
        when(profile.getProperties()).thenReturn(Set.of(new ProfileProperty("textures", texture, null)));
        return profile;
    }
}
