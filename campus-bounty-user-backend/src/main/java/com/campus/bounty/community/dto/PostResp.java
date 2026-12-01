package com.campus.bounty.community.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 帖子对外视图。
 *
 * <p>从 {@code @AllArgsConstructor} 改成 setter 构造：字段从 11 个涨到 14 个之后，
 * 按位置传参已经看不出谁是谁了，加一个字段就要改全部调用点。
 */
@Data
@NoArgsConstructor
public class PostResp {
    private Long id;
    private Long authorId;
    private String authorNickname;
    private String authorAvatar;
    private String content;
    private String images;
    private String tags;
    private Integer likeCount;
    private Integer favoriteCount;
    private Long commentCount;
    /**
     * 当前请求者是否赞过 / 收藏过。
     *
     * <p>没有这两个字段时，点赞按钮只能显示数字：刷新一次就不知道自己点没点过，
     * 于是用户会再点一下——本来是「取消赞」，看起来却像「点赞没生效」。
     */
    private Boolean liked;
    private Boolean favorited;
    private String status;
    private LocalDateTime createdAt;
}
