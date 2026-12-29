package goshkow.addhead;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class FoliaSchedulerTest {
    @Test
    void routesWorkWithoutAccessingTheLegacyScheduler() {
        Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        Player player = mock(Player.class);
        EntityScheduler entity = mock(EntityScheduler.class);
        when(player.getScheduler()).thenReturn(entity);
        GlobalRegionScheduler global = mock(GlobalRegionScheduler.class);
        AsyncScheduler background = mock(AsyncScheduler.class);
        try (var bukkit = mockStatic(Bukkit.class);
             var schedulers = mockStatic(Schedulers.class, CALLS_REAL_METHODS)) {
            schedulers.when(Schedulers::isFolia).thenReturn(true);
            bukkit.when(Bukkit::getGlobalRegionScheduler).thenReturn(global);
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(background);
            Runnable noop = () -> {};
            Schedulers.runGlobalLater(plugin, noop, 0);
            Schedulers.runGlobalTimer(plugin, noop, 0, 0);
            Schedulers.runForLater(plugin, player, noop, 0);
            Schedulers.runForLater(plugin, player, noop, 2);
            Schedulers.runAsyncTimer(plugin, noop, 40, 100);
            verify(global).run(eq(plugin), any());
            verify(global).runAtFixedRate(eq(plugin), any(), eq(1L), eq(1L));
            verify(entity).run(eq(plugin), any(), isNull());
            verify(entity).runDelayed(eq(plugin), any(), isNull(), eq(2L));
            verify(background).runAtFixedRate(eq(plugin), any(), eq(2000L), eq(5000L), eq(TimeUnit.MILLISECONDS));
            bukkit.verify(Bukkit::getScheduler, never());
        }
    }

    @Test
    void toleratesDisableDuringSubmissionButReportsOtherErrors() {
        Plugin plugin = mock(Plugin.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTaskAsynchronously(eq(plugin), any(Runnable.class)))
                    .thenThrow(new IllegalPluginAccessException("disabled"));
            when(plugin.isEnabled()).thenReturn(true, false, true);
            assertSame(Schedulers.Handle.NONE, Schedulers.runAsync(plugin, () -> {}));
            assertThrows(IllegalPluginAccessException.class, () -> Schedulers.runAsync(plugin, () -> {}));
        }
    }
}
