package com.campus.bounty.community;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.FileStorageService;
import com.campus.bounty.community.dto.CommentReq;
import com.campus.bounty.community.dto.CommentResp;
import com.campus.bounty.community.dto.CreatePostReq;
import com.campus.bounty.community.dto.PostPage;
import com.campus.bounty.community.dto.PostResp;
import com.campus.bounty.community.dto.UpdatePostReq;
import com.campus.bounty.config.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
public class CommunityController {
    private final FileStorageService fileStorageService;
    private final PostService postService;
    private final CommentService commentService;
    private final FavoriteService favoriteService;

    @PostMapping("/posts")
    public ApiResponse<Post> create(@Valid @RequestBody CreatePostReq request) {
        return ApiResponse.ok(postService.create(CurrentUser.id(), request));
    }

    /**
     * 兼容列表：首页「社区」栏目与个人中心计数还在用它，因此保持数组形态。
     *
     * <p>内部已改为最多返回 50 条（原先是全量），排序仍是最新优先。
     * 需要翻页的新代码请用 {@code /feed}。
     */
    @GetMapping("/posts")
    public ApiResponse<List<PostResp>> feed(@RequestParam(required = false) String tag) {
        return ApiResponse.ok(postService.feed(tag, CurrentUser.id()));
    }

    /** 信息流：游标分页 + 最新/热门排序 */
    @GetMapping("/feed")
    public ApiResponse<PostPage> feedPage(@RequestParam(defaultValue = "latest") String sort,
                                          @RequestParam(required = false) String tag,
                                          @RequestParam(required = false) String cursor,
                                          @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(postService.page(FeedSort.of(sort), tag, cursor, size, CurrentUser.id()));
    }

    @GetMapping("/posts/mine")
    public ApiResponse<List<PostResp>> mine() {
        return ApiResponse.ok(postService.mine(CurrentUser.id()));
    }

    /** 我的收藏：按收藏时间倒序 */
    @GetMapping("/favorites")
    public ApiResponse<PostPage> favorites(@RequestParam(required = false) String cursor,
                                           @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(postService.favorites(CurrentUser.id(), cursor, size));
    }

    /**
     * 帖子详情。
     *
     * <p>没有这个接口时，详情页是「拉一遍全量 feed 再 find」，帖子过百就是一次
     * 白传几十 KB 的请求；而且已删除的帖子根本不在 feed 里，永远找不到。
     */
    @GetMapping("/posts/{id}")
    public ApiResponse<PostResp> detail(@PathVariable Long id) {
        return ApiResponse.ok(postService.detail(id, CurrentUser.id()));
    }

    @PutMapping("/posts/{id}")
    public ApiResponse<PostResp> update(@PathVariable Long id, @Valid @RequestBody UpdatePostReq request) {
        return ApiResponse.ok(postService.update(id, CurrentUser.id(), request));
    }

    @DeleteMapping("/posts/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        postService.delete(id, CurrentUser.id());
        return ApiResponse.ok();
    }

    @PostMapping("/posts/{id}/like")
    public ApiResponse<Integer> toggleLike(@PathVariable Long id) {
        return ApiResponse.ok(commentService.toggleLike(id, CurrentUser.id()));
    }

    @PostMapping("/posts/{id}/favorite")
    public ApiResponse<Integer> toggleFavorite(@PathVariable Long id) {
        return ApiResponse.ok(favoriteService.toggle(id, CurrentUser.id()));
    }

    @GetMapping("/posts/{postId}/comments")
    public ApiResponse<List<CommentResp>> comments(@PathVariable Long postId) {
        return ApiResponse.ok(commentService.list(postId));
    }

    @PostMapping("/posts/{postId}/comments")
    public ApiResponse<Comment> addComment(@PathVariable Long postId,
                                           @Valid @RequestBody CommentReq request) {
        return ApiResponse.ok(commentService.add(postId, CurrentUser.id(), request));
    }

    @PostMapping("/upload")
    public ApiResponse<String> upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "kind", defaultValue = "image") String kind) {
        CurrentUser.id();
        return ApiResponse.ok("attachment".equals(kind)
                ? fileStorageService.storeAttachment(file)
                : fileStorageService.store(file));
    }
}
