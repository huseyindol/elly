package com.cms.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.hibernate.collection.spi.PersistentSet;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

import com.cms.dto.DtoPageSummary;
import com.cms.entity.Banner;
import com.cms.entity.Component;

/** Redis'e yazılan değer, okunduğunda aynı tip ve içerikle dönmeli (DB/Redis gerekmez). */
class CacheSerializationTest {

  private final SerializationPair<Object> redis = new CacheConfig().redisCacheConfiguration()
      .getValueSerializationPair();

  private static final SharedSessionContractImplementor SESSION = mock(SharedSessionContractImplementor.class,
      RETURNS_DEEP_STUBS);

  private static <T> Set<T> loaded(Set<T> values) {
    return new PersistentSet<>(SESSION, new LinkedHashSet<>(values));
  }

  @SuppressWarnings("unchecked")
  private <T> T roundTrip(T value) {
    return (T) redis.read(redis.write(value));
  }

  @Test
  void countStaysLong() {
    Long small = roundTrip(5L);
    Long big = roundTrip(5_000_000_000L);
    assertEquals(5L, small);
    assertEquals(5_000_000_000L, big);
    assertEquals(4.0, roundTrip(4.0));
  }

  @Test
  void pagedListIsReadable() {
    DtoPageSummary dto = new DtoPageSummary();
    dto.setTitle("Sayfa");
    Page<DtoPageSummary> page = roundTrip(
        new PageImpl<>(List.of(dto), PageRequest.of(2, 3, Sort.by("id").descending()), 7));

    assertEquals("Sayfa", page.getContent().get(0).getTitle());
    assertEquals(2, page.getNumber());
    assertEquals(3, page.getSize());
    assertEquals(7, page.getTotalElements());
    assertEquals(3, page.getTotalPages());
    assertTrue(page.isLast());
    assertEquals(0, roundTrip(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0)).getTotalElements());
  }

  @Test
  void orderedRelationKeepsItsOrder() {
    Set<Banner> banners = new LinkedHashSet<>();
    for (int i = 0; i < 50; i++) {
      Banner banner = new Banner();
      banner.setOrderIndex(i);
      banners.add(banner);
    }
    Component component = new Component();
    component.setBanners(loaded(banners));
    component.setWidgets(new PersistentSet<>(SESSION)); // yüklenmemiş

    Component cached = roundTrip(component);
    assertEquals(banners.stream().map(Banner::getOrderIndex).toList(),
        cached.getBanners().stream().map(Banner::getOrderIndex).toList());
    assertNull(cached.getWidgets());
  }

  @Test
  void componentKeepsItsPagesWithoutLoopingBack() {
    com.cms.entity.Page page = new com.cms.entity.Page();
    page.setSlug("ana-sayfa");
    Component component = new Component();
    page.setComponents(loaded(Set.of(component)));
    component.setPages(loaded(Set.of(page)));

    Component cached = roundTrip(component);
    assertEquals("ana-sayfa", cached.getPages().iterator().next().getSlug());
    assertTrue(cached.getPages().iterator().next().getComponents().isEmpty());
  }

  /** Sürüm geçişinde eski ve yeni pod aynı Redis'i paylaşır: eski kaydın biçimi okunabilmeli. */
  @Test
  void readsRecordsWrittenByPreviousVersion() {
    assertEquals(List.of("a", "b"), read("[\"java.util.ArrayList\",[\"a\",\"b\"]]"));
    Component component = (Component) read(
        "{\"@class\":\"com.cms.entity.Component\",\"id\":1,\"banners\":[\"java.util.HashSet\",[]],\"widgets\":null}");
    assertTrue(component.getPages().isEmpty());
  }

  private Object read(String json) {
    return redis.read(ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8)));
  }
}
