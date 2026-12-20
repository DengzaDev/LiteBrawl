package com.litebrawl.map;

import org.bukkit.Location;

import java.util.Locale;

/** 地图内可保存/重置的轴对齐方块区域。 */
public record MapRegion(int minX, int minY, int minZ,
                        int maxX, int maxY, int maxZ) {

    public static MapRegion between(Location first, Location second) {
        if (first == null || second == null) {
            return null;
        }
        return between(
                first.getBlockX(), first.getBlockY(), first.getBlockZ(),
                second.getBlockX(), second.getBlockY(), second.getBlockZ());
    }

    public static MapRegion between(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new MapRegion(
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    public static MapRegion parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.split(",");
        if (parts.length != 6) {
            return null;
        }
        try {
            return between(
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()),
                    Integer.parseInt(parts[3].trim()),
                    Integer.parseInt(parts[4].trim()),
                    Integer.parseInt(parts[5].trim()));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public String serialize() {
        return minX + "," + minY + "," + minZ + "," + maxX + "," + maxY + "," + maxZ;
    }

    public long volume() {
        long x = (long) maxX - minX + 1L;
        long y = (long) maxY - minY + 1L;
        long z = (long) maxZ - minZ + 1L;
        if (x <= 0L || y <= 0L || z <= 0L || x > Long.MAX_VALUE / y) {
            return Long.MAX_VALUE;
        }
        long xy = x * y;
        if (xy > Long.MAX_VALUE / z) {
            return Long.MAX_VALUE;
        }
        return xy * z;
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }

    public String describe() {
        return String.format(Locale.ROOT, "(%d,%d,%d) → (%d,%d,%d)",
                minX, minY, minZ, maxX, maxY, maxZ);
    }
}
