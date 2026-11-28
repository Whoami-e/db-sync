package com.example.sync.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.example.sync.model.Member;

/** 会员表：单行 MERGE，BATCH 攒批 */
public interface MemberTargetMapper {

    @Update({
            "MERGE INTO ORDER_SYNC.MEMBER t USING (SELECT",
            "  CAST(#{r.memberId} AS NUMBER(19)) AS MEMBER_ID,",
            "  CAST(#{r.nickname} AS VARCHAR2(64)) AS NICKNAME,",
            "  CAST(#{r.level} AS NUMBER(9)) AS LEVEL_NO,",
            "  CAST(#{r.regDate} AS DATE) AS REG_DATE",
            "  FROM DUAL) s ON (t.MEMBER_ID = s.MEMBER_ID)",
            "WHEN MATCHED THEN UPDATE SET",
            "  t.NICKNAME = s.NICKNAME, t.LEVEL_NO = s.LEVEL_NO, t.REG_DATE = s.REG_DATE",
            "WHEN NOT MATCHED THEN INSERT (MEMBER_ID, NICKNAME, LEVEL_NO, REG_DATE)",
            "  VALUES (s.MEMBER_ID, s.NICKNAME, s.LEVEL_NO, s.REG_DATE)"
    })
    int mergeOne(@Param("r") Member row);
}
