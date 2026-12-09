package com.cms.service.impl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.cms.entity.Post;
import com.cms.repository.PostRepository;
import com.cms.service.IAiRagService;

/** Yazı kaydı/toplu kayıt sonrası RAG indekslemesinin planlandığını doğrular. */
class PostServiceRagHookTest {

  private final PostRepository repo = mock(PostRepository.class);
  private final IAiRagService rag = mock(IAiRagService.class);
  private final PostService service = new PostService(repo, rag);

  private static Post postWithId(long id) {
    Post p = mock(Post.class);
    when(p.getId()).thenReturn(id);
    return p;
  }

  @Test
  void savePost_schedulesIndexForSavedId() {
    Post saved = postWithId(5L);
    when(repo.save(any())).thenReturn(saved);
    service.savePost(new Post());
    verify(rag).scheduleIndexAfterCommit(List.of(5L));
  }

  @Test
  @SuppressWarnings("unchecked")
  void bulkSavePosts_schedulesIndexForAllSavedIds() {
    List<Post> saved = List.of(postWithId(1L), postWithId(2L));
    when(repo.saveAll(anyList())).thenReturn(saved);
    service.bulkSavePosts(List.of(new Post(), new Post()));
    verify(rag).scheduleIndexAfterCommit(List.of(1L, 2L));
  }
}
