package com.aaalife.mapper;

import com.aaalife.domain.Media;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 第 4 期：除 BaseMapper 外，增加 worker 所需的原子认领/启动恢复/下一个待处理查询。
 */
@Mapper
public interface MediaMapper extends BaseMapper<Media> {

    /** 原子认领一条 PENDING（仅当仍为 PENDING 时置 PROCESSING），返回 1 表示认领成功。 */
    @Update("UPDATE media SET process_status = 'PROCESSING', process_started_at = #{startedAt}, "
            + "process_error = NULL WHERE id = #{id} AND process_status = 'PENDING'")
    int claimPending(@Param("id") Long id, @Param("startedAt") LocalDateTime startedAt);

    /** 启动恢复：把上次进程遗留的 PROCESSING 全部重置为 PENDING（单机 worker 启动时调用）。 */
    @Update("UPDATE media SET process_status = 'PENDING', process_started_at = NULL "
            + "WHERE process_status = 'PROCESSING'")
    int resetStuckProcessing();

    /** 按 id 升序取指定类型的一条 PENDING（使用 idx_media_process）；无则 null。 */
    @Select("SELECT id FROM media WHERE process_status = 'PENDING' AND media_type = #{mediaType} "
            + "ORDER BY id ASC LIMIT 1")
    Long selectNextPendingId(@Param("mediaType") String mediaType);
}
