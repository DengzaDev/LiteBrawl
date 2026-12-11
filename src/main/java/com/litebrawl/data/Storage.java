package com.litebrawl.data;

import java.util.List;
import java.util.UUID;

/** 存储后端抽象：SQLite 与 MySQL 都实现这一层。 */
public interface Storage extends AutoCloseable {

    void init() throws Exception;

    /**
     * 按 UUID 查档案，结果三态（见 {@link FindResult}）。
     *
     * <p>返回 {@link FindResult#missing()} 只代表「这行不存在」；读库失败必须是
     * {@link FindResult#failed(String, Throwable)}，否则调用方会把失败当成新玩家，
     * 用全 0 的占位档案覆盖掉真实数据（N1）。</p>
     */
    FindResult find(UUID uuid);

    /**
     * 写整份档案。
     *
     * @return true 仅当**所有列**（含 pending_items / cosmetics / settings）都写进去了；
     *         降级写（只写数值列）或彻底失败返回 false，调用方据此决定"能不能认为已落库"
     */
    boolean save(Profile profile);

    /**
     * 取排行榜。
     *
     * @param column coins / experience / kills / deaths / assists
     */
    List<Profile> top(String column, int limit);

    /** 给某个周期的统计 +delta（column = kills / deaths）。 */
    void recordStat(java.util.UUID uuid, String name, String periodKey, String column, int delta);

    /** 按周期取榜（periodKey 见 {@link Period#key()}）。 */
    List<Profile> topPeriod(String periodKey, String column, int limit);

    /**
     * 删除过期的历史周期数据，防止周期表无限膨胀。
     *
     * @param keepDays 保留最近多少天；&lt;= 0 表示不清理
     * @return 实际删除的行数
     */
    int purgeOldPeriods(int keepDays);

    /**
     * 把数据库导出到指定文件（供备份使用）。
     *
     * @return 成功返回 true；不支持或失败返回 false
     */
    boolean backupTo(java.io.File target);

    /**
     * 进程内能不能导出一份一致的副本。
     *
     * <p>SQLite 可以（{@code VACUUM INTO}）；MySQL 不行，只能 {@code mysqldump}。
     * 「完整备份」的结果文案要据此如实说明有没有把数据库装进去——只报文件名和
     * 「N 个配置文件」会让服主以为玩家数据也备了（L6）。</p>
     */
    boolean supportsInProcessExport();

    @Override
    void close() throws Exception;

    String describe();
}
