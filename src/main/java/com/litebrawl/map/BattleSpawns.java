package com.litebrawl.map;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/** 公共战场选点。按距离排序后逐个核对地形，只为将要使用的落点异步读取区块。 */
public final class BattleSpawns {
    private static final long DEATH_MEMORY_MS = 30_000L;
    private static final long RESERVATION_MS = 3_000L;
    private static final int SAMPLE_SIZE = 16;

    record Point(int x, int y, int z) {
        Location target(World world, int offset, float yaw) {
            return new Location(world, x + 0.5D, y + offset, z + 0.5D, yaw, 0.0F);
        }
    }

    record Position(double x, double y, double z) {
        static Position of(Location location) {
            return new Position(location.getX(), location.getY(), location.getZ());
        }

        double distanceSquared(Point point) {
            double dx = point.x + 0.5D - x;
            double dy = point.y + 1.0D - y;
            double dz = point.z + 0.5D - z;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    private record Death(UUID world, Position position, long time) {
    }

    private record Reservation(UUID world, Point point) {
    }

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Death> deaths = new ConcurrentHashMap<>();
    private final Map<Reservation, Long> reservations = new HashMap<>();

    public BattleSpawns(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void died(Player player) {
        deaths.put(player.getUniqueId(), new Death(player.getWorld().getUID(),
                Position.of(player.getLocation()), System.currentTimeMillis()));
    }

    public void forget(UUID player) {
        deaths.remove(player);
    }

    public void find(Player player, LiteMap map, Consumer<Location> callback) {
        World world = map.world();
        if (world == null) {
            callback.accept(null);
            return;
        }
        int radius = plugin.settings().spawnSafeDistance();
        int offset = plugin.settings().spawnYOffset();
        List<Position> risks = new ArrayList<>();
        if (radius > 0) {
            for (Player other : world.getPlayers()) {
                if (other != player && plugin.game().isPlaying(other)
                        && PlatformScheduler.isOwnedByCurrentRegion(other)
                        && !plugin.teams().sameTeam(player.getUniqueId(), other.getUniqueId())) {
                    risks.add(Position.of(other.getLocation()));
                }
            }
            if (!PlatformScheduler.isFolia()) {
                for (var bot : plugin.bots().entities()) {
                    if (bot.getWorld() == world) {
                        risks.add(Position.of(bot.getLocation()));
                    }
                }
            }
            Death last = deaths.get(player.getUniqueId());
            if (last != null && last.world.equals(world.getUID())
                    && System.currentTimeMillis() - last.time < DEATH_MEMORY_MS) {
                risks.add(last.position);
            }
        }
        List<Point> points = sample(map.spawnPoints(), ThreadLocalRandom.current());
        points.removeIf(point -> !MapService.validHeight(point.y, offset, world.getMinHeight(), world.getMaxHeight())
                || !world.getWorldBorder().isInside(point.target(world, offset, map.spawnYaw())));
        tryNext(world, map.spawnYaw(), points, risks, radius, offset, callback);
    }

    /** 同一回合一次分配，优先分开双方。仅有一个出生点的旧地图仍可开局。 */
    public static List<Location> roomPositions(LiteMap map, World world, int offset) {
        List<Point> pool = sample(map.spawnPoints(), ThreadLocalRandom.current());
        pool.removeIf(point -> !MapService.validHeight(point.y, offset, world.getMinHeight(), world.getMaxHeight())
                || !world.getWorldBorder().isInside(point.target(world, offset, map.spawnYaw())));
        List<Location> result = new ArrayList<>();
        List<Position> used = new ArrayList<>();
        while (!pool.isEmpty()) {
            Point next = pool.stream().max(Comparator.comparingDouble(p -> score(p, used, Integer.MAX_VALUE)))
                    .orElseThrow();
            pool.remove(next);
            Location target = next.target(world, offset, map.spawnYaw());
            result.add(target);
            used.add(Position.of(target));
        }
        return result;
    }

    /** Floyd 不放回抽样，地图有大量缓存点时仍只分配固定大小的候选列表。 */
    static List<Point> sample(List<int[]> points, RandomGenerator random) {
        int size = points.size();
        Set<Integer> indices = new LinkedHashSet<>();
        for (int i = Math.max(0, size - SAMPLE_SIZE); i < size; i++) {
            if (!indices.add(random.nextInt(i + 1))) {
                indices.add(i);
            }
        }
        List<Point> sample = new ArrayList<>(indices.size());
        for (int index : indices) {
            int[] p = points.get(index);
            Point point = new Point(p[0], p[1], p[2]);
            if (!sample.contains(point)) {
                sample.add(point);
            }
        }
        for (int i = sample.size() - 1; i > 0; i--) {
            Collections.swap(sample, i, random.nextInt(i + 1));
        }
        return sample;
    }

    /** 安全距离以外同分，保持随机性；都在交战区时取最近威胁距离最大的点。 */
    static double score(Point point, List<Position> risks, int radius) {
        double nearest = (double) radius * radius;
        for (Position risk : risks) {
            nearest = Math.min(nearest, risk.distanceSquared(point));
        }
        return nearest;
    }

    private synchronized Point reserve(UUID world, List<Point> remaining,
                                       List<Position> risks, int radius) {
        long now = System.currentTimeMillis();
        reservations.values().removeIf(until -> now >= until);
        Point best = remaining.stream().max(Comparator
                .comparing((Point p) -> !reservations.containsKey(new Reservation(world, p)))
                .thenComparingDouble(p -> score(p, risks, radius))).orElseThrow();
        reservations.put(new Reservation(world, best), now + RESERVATION_MS);
        remaining.remove(best);
        return best;
    }

    private void tryNext(World world, float yaw, List<Point> remaining, List<Position> risks,
                         int radius, int offset, Consumer<Location> callback) {
        if (remaining.isEmpty() || !plugin.isEnabled()) {
            callback.accept(null);
            return;
        }
        Point point = reserve(world.getUID(), remaining, risks, radius);
        Location target = point.target(world, offset, yaw);
        Runnable check = () -> {
            if (safe(world, point, offset)) {
                callback.accept(target);
            } else {
                tryNext(world, yaw, remaining, risks, radius, offset, callback);
            }
        };
        if (!PlatformScheduler.isFolia() && world.isChunkLoaded(point.x >> 4, point.z >> 4)) {
            check.run();
            return;
        }
        world.getChunkAtAsync(point.x >> 4, point.z >> 4, false).whenComplete((chunk, error) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            if (error != null || chunk == null) {
                PlatformScheduler.run(plugin, () -> tryNext(world, yaw, remaining, risks, radius, offset, callback));
            } else {
                PlatformScheduler.runAtLocation(plugin, target, check);
            }
        });
    }

    private boolean safe(World world, Point point, int offset) {
        if (!world.isChunkLoaded(point.x >> 4, point.z >> 4)
                || world.getBlockAt(point.x, point.y, point.z).getType() != plugin.settings().spawnBlock()
                || plugin.settings().isLethal(plugin.settings().spawnBlock())) {
            return false;
        }
        for (int dy = 1; dy <= offset + 1; dy++) {
            if (!world.getBlockAt(point.x, point.y + dy, point.z).getType().isAir()) {
                return false;
            }
        }
        return true;
    }
}
