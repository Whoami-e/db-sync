package com.example.sync.job;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.sync.config.SqlTemplates;
import com.example.sync.config.SyncProperties;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.MemberSourceMapper;
import com.example.sync.mapper.MemberTargetMapper;
import com.example.sync.model.Member;

/**
 * 任务 member-sync：public.member -> ORDER_SYNC.MEMBER（独立调度）
 */
@Component
public class MemberSyncJob extends AbstractKeysetSyncJob<Member> {

    private static final String TASK = "member-sync";
    private static final String SOURCE = "gauss";
    private static final String TARGET = "oracle";

    private final SqlTemplates.Db source;
    private final SqlTemplates.Db target;

    public MemberSyncJob(SqlTemplates templates, SyncProperties props) {
        super(props);
        this.source = templates.source(SOURCE);
        this.target = templates.target(TARGET);
    }

    @Override
    public String taskId() {
        return TASK;
    }

    @Override
    public String id() {
        return "members";
    }

    @Override
    public String jobName() {
        return "public.member -> ORDER_SYNC.MEMBER";
    }

    @Override
    public String sourceName() {
        return SOURCE;
    }

    @Override
    public String targetName() {
        return TARGET;
    }

    /** 取一页：reg_date = 目标日期，主键 member_id 游标翻页（日期来自 params.targetDate） */
    @Override
    protected List<Member> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
        final java.time.LocalDate targetDate = requireTargetDate(params);
        final Long cursorId = cursor == null ? null : (Long) cursor[0];
        return Mybatis.read(source,
                session -> session.getMapper(MemberSourceMapper.class).page(targetDate, cursorId, limit));
    }

    /** 写一批：BATCH 会话内逐行 MERGE，结束时 flush + commit */
    @Override
    protected void writeBatch(List<Member> chunk) {
        Mybatis.write(target, session -> {
            MemberTargetMapper mapper = session.getMapper(MemberTargetMapper.class);
            for (Member row : chunk) {
                mapper.mergeOne(row);
            }
        });
    }

    /** 游标取主键，用于推进下一页 */
    @Override
    protected Object[] cursorOf(Member lastRow) {
        return new Object[] { lastRow.getMemberId() };
    }
}
