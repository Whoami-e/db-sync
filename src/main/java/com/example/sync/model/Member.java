package com.example.sync.model;

import java.time.LocalDate;

/** 会员行：按业务日期 regDate 取数 */
public class Member {

    /** 主键，游标翻页与 MERGE 的匹配键 */
    private Long memberId;
    /** 昵称 */
    private String nickname;
    /** 会员等级，Oracle 侧列名 LEVEL_NO（LEVEL 是保留字） */
    private Integer level;
    /** 业务日期：取数条件就是它等于目标日期 */
    private LocalDate regDate;

    public Long getMemberId() {
        return memberId;
    }

    public void setMemberId(Long memberId) {
        this.memberId = memberId;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public Integer getLevel() {
        return level;
    }

    public void setLevel(Integer level) {
        this.level = level;
    }

    public LocalDate getRegDate() {
        return regDate;
    }

    public void setRegDate(LocalDate regDate) {
        this.regDate = regDate;
    }
}
