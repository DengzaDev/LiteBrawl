package com.litebrawl.map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * N12：{@code MapService.all()} 不能返回内部注册表的活视图。
 *
 * <p>原状：{@code all()} 直接返回 {@code maps.values()}，外部拿到它就能增删元素，
 * 甚至在遍历时把注册表改掉。</p>
 */
class MapServiceSnapshotTest {

    @Test
    @DisplayName("N12：all() 返回的是不可修改的副本")
    void snapshotIsImmutable() {
        LiteMap first = new LiteMap("a", "A", "world_a");
        LiteMap second = new LiteMap("b", "B", "world_b");

        Collection<LiteMap> all = MapService.snapshot(List.of(first, second));

        assertEquals(2, all.size());
        assertThrows(UnsupportedOperationException.class, () -> all.add(first),
                "返回值必须不可修改");
    }

    @Test
    @DisplayName("N12：返回值是副本：之后改源列表不影响它")
    void snapshotIsDetached() {
        LiteMap first = new LiteMap("a", "A", "world_a");
        List<LiteMap> source = new ArrayList<>(List.of(first));

        Collection<LiteMap> all = MapService.snapshot(source);
        source.add(new LiteMap("b", "B", "world_b"));

        assertEquals(1, all.size(), "返回的必须是当时的快照");
    }
}
