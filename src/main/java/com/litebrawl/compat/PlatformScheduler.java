package com.litebrawl.compat;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Paper / Folia 统一调度入口。
 *
 * <p>普通 Paper 继续使用 BukkitScheduler；检测到 Folia 后改用全局、区域、实体和异步
 * 调度器。涉及实体或方块位置的任务必须走 {@link #runEntity} / {@link #runAtLocation}，
 * 不能把实体 API 直接丢进全局任务。</p>
 */
public final class PlatformScheduler {

    private static final boolean FOLIA = detectFolia();

    public interface Handle {
        void cancel();

        boolean isCancelled();
    }

    private record BukkitHandle(BukkitTask task) implements Handle {
        @Override
        public void cancel() {
            task.cancel();
        }

        @Override
        public boolean isCancelled() {
            return task.isCancelled();
        }
    }

    private record FoliaHandle(ScheduledTask task) implements Handle {
        @Override
        public void cancel() {
            task.cancel();
        }

        @Override
        public boolean isCancelled() {
            return task.isCancelled();
        }
    }

    private PlatformScheduler() {
    }

    public static boolean isFolia() {
        return FOLIA;
    }

    static boolean isFoliaRuntime(String serverClassName, String version) {
        return (serverClassName != null && serverClassName.contains("RegionizedServer"))
                || (version != null && version.toUpperCase(java.util.Locale.ROOT).contains("FOLIA"));
    }

    public static void run(Plugin plugin, Runnable task) {
        if (FOLIA) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, task);
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public static Handle runLater(Plugin plugin, long delayTicks, Runnable task) {
        long delay = Math.max(0L, delayTicks);
        if (FOLIA) {
            return new FoliaHandle(Bukkit.getGlobalRegionScheduler().runDelayed(
                    plugin, ignored -> task.run(), Math.max(1L, delay)));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskLater(plugin, task, delay));
    }

    public static void runAsync(Plugin plugin, Runnable task) {
        if (FOLIA) {
            Bukkit.getAsyncScheduler().runNow(plugin, ignored -> task.run());
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }
    }

    public static Handle runTimer(Plugin plugin, long delayTicks, long periodTicks, Runnable task) {
        long delay = Math.max(1L, delayTicks);
        long period = Math.max(1L, periodTicks);
        if (FOLIA) {
            return new FoliaHandle(Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                    plugin, ignored -> task.run(), delay, period));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskTimer(plugin, task, delay, period));
    }

    public static Handle runAsyncTimer(Plugin plugin, long delayTicks, long periodTicks, Runnable task) {
        long delayMillis = Math.max(0L, delayTicks) * 50L;
        long periodMillis = Math.max(1L, periodTicks) * 50L;
        if (FOLIA) {
            return new FoliaHandle(Bukkit.getAsyncScheduler().runAtFixedRate(
                    plugin, ignored -> task.run(), delayMillis, periodMillis, TimeUnit.MILLISECONDS));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskTimerAsynchronously(
                plugin, task, Math.max(0L, delayTicks), Math.max(1L, periodTicks)));
    }

    public static void runEntity(Plugin plugin, Entity entity, Runnable task) {
        if (entity == null) {
            return;
        }
        if (FOLIA) {
            entity.getScheduler().execute(plugin, task, () -> {
            }, 0L);
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** 实体已退出或无实体时也保证执行收尾逻辑。 */
    public static void runEntityOrRetired(Plugin plugin, Entity entity,
                                          Runnable task, Runnable retired) {
        Runnable retiredTask = retired == null ? () -> {
        } : retired;
        if (entity == null) {
            retiredTask.run();
            return;
        }
        if (FOLIA) {
            entity.getScheduler().execute(plugin, task, retiredTask, 0L);
        } else {
            try {
                Bukkit.getScheduler().runTask(plugin, task);
            } catch (RuntimeException ex) {
                retiredTask.run();
            }
        }
    }

    public static Handle runEntityLater(Plugin plugin, Entity entity, long delayTicks, Runnable task) {
        if (entity == null) {
            return null;
        }
        long delay = Math.max(1L, delayTicks);
        if (FOLIA) {
            return new FoliaHandle(entity.getScheduler().runDelayed(
                    plugin, ignored -> task.run(), () -> {
                    }, delay));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskLater(plugin, task, delay));
    }

    public static Handle runEntityTimer(Plugin plugin, Entity entity, long delayTicks,
                                        long periodTicks, Runnable task) {
        if (entity == null) {
            return null;
        }
        long delay = Math.max(1L, delayTicks);
        long period = Math.max(1L, periodTicks);
        if (FOLIA) {
            return new FoliaHandle(entity.getScheduler().runAtFixedRate(
                    plugin, ignored -> task.run(), () -> {
                    }, delay, period));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskTimer(plugin, task, delay, period));
    }

    public static void runAtLocation(Plugin plugin, Location location, Runnable task) {
        if (location == null || location.getWorld() == null) {
            return;
        }
        if (FOLIA) {
            Bukkit.getRegionScheduler().execute(plugin, location, task);
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public static Handle runAtLocationLater(Plugin plugin, Location location,
                                            long delayTicks, Runnable task) {
        if (location == null || location.getWorld() == null) {
            return null;
        }
        long delay = Math.max(1L, delayTicks);
        if (FOLIA) {
            return new FoliaHandle(Bukkit.getRegionScheduler().runDelayed(
                    plugin, location, ignored -> task.run(), delay));
        }
        return new BukkitHandle(Bukkit.getScheduler().runTaskLater(plugin, task, delay));
    }

    public static void forEachPlayer(Plugin plugin, Iterable<? extends Player> players,
                                     Consumer<Player> action) {
        if (!FOLIA) {
            for (Player player : players) {
                action.accept(player);
            }
            return;
        }
        for (Player player : players) {
            runEntity(plugin, player, () -> action.accept(player));
        }
    }

    public static <T> Future<T> callSync(Plugin plugin, Supplier<T> supplier) {
        CompletableFuture<T> result = new CompletableFuture<>();
        run(plugin, () -> {
            try {
                result.complete(supplier.get());
            } catch (Throwable ex) {
                result.completeExceptionally(ex);
            }
        });
        return result;
    }

    public static void cancelTasks(Plugin plugin) {
        if (FOLIA) {
            Bukkit.getGlobalRegionScheduler().cancelTasks(plugin);
            Bukkit.getAsyncScheduler().cancelTasks(plugin);
        } else {
            Bukkit.getScheduler().cancelTasks(plugin);
        }
    }

    public static boolean isOwnedByCurrentRegion(Entity entity) {
        if (!FOLIA) {
            return Bukkit.isPrimaryThread();
        }
        return entity != null && Bukkit.isOwnedByCurrentRegion(entity);
    }

    private static boolean detectFolia() {
        try {
            String serverClass = Bukkit.getServer().getClass().getName();
            String version = Bukkit.getServer().getVersion();
            return isFoliaRuntime(serverClass, version);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
