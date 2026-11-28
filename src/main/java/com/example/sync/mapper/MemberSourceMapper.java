package com.example.sync.mapper;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.example.sync.model.Member;

/** 会员表固定 SQL：按 reg_date = 目标日期 */
public interface MemberSourceMapper {

    @Select({
            "<script>",
            "<![CDATA[",
            "SELECT member_id, nickname, level, reg_date",
            "  FROM public.member",
            " WHERE reg_date = #{targetDate}",
            "]]>",
            "<if test='cursorId != null'>",
            "<![CDATA[   AND member_id > #{cursorId} ]]>",
            "</if>",
            "<![CDATA[ ORDER BY member_id LIMIT #{limit} ]]>",
            "</script>"
    })
    List<Member> page(@Param("targetDate") LocalDate targetDate,
                      @Param("cursorId") Long cursorId,
                      @Param("limit") int limit);
}
