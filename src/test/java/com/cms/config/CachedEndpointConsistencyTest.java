package com.cms.config;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewFilter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import com.cms.elly.EllyApplication;
import com.cms.entity.Banner;
import com.cms.entity.BannerImage;
import com.cms.entity.CmsBasicInfo;
import com.cms.entity.CmsContent;
import com.cms.entity.Comment;
import com.cms.entity.Component;
import com.cms.entity.FormDefinition;
import com.cms.entity.FormSubmission;
import com.cms.entity.MailAccount;
import com.cms.entity.Page;
import com.cms.entity.Post;
import com.cms.entity.Rating;
import com.cms.entity.SeoInfo;
import com.cms.entity.Widget;
import com.cms.entity.form.FormSchema;
import com.cms.enums.ComponentTypeEnum;
import com.cms.enums.WidgetTypeEnum;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;

/**
 * Önbellekli her GET ucu: boş önbellekle gelen ilk yanıt ile Redis'ten gelen ikinci yanıt birebir aynı olmalı
 * ve ikincisi DB'ye hiç gitmemeli. Varsayılan olarak ATLANIR: tenant1'e kayıt ekler ve önbelleği boşaltır,
 * yalnız ATILABİLİR Postgres + Redis ile çalıştırın:
 *
 * <pre>
 * CACHE_IT=true DB_HOST=127.0.0.1 DB_PORT=55432 JPA_DDL_AUTO=update REDIS_PORT=56379 \
 *   ./mvnw test -Dtest=CachedEndpointConsistencyTest
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "CACHE_IT", matches = "true")
@SpringBootTest(classes = EllyApplication.class)
class CachedEndpointConsistencyTest {

  @Autowired
  private WebApplicationContext context;
  @Autowired
  private CacheManager cacheManager;
  @Autowired
  private EntityManagerFactory emf;
  @Autowired
  private PlatformTransactionManager txManager;
  @PersistenceContext
  private EntityManager em;

  private MockMvc mvc;
  private final String key = "cache-it-" + System.nanoTime();

  @BeforeEach
  void setUp() {
    TenantContext.setTenantId("tenant1");
    String[] authorities = { "ratings:read", "comments:read", "contents:read", "components:read", "widgets:read",
        "pages:read", "posts:read", "banners:read", "forms:read", "forms:submissions:read" };
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
        "cache-it", "n/a", Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    // Canlıdaki gibi: oturum istek boyunca açık (JpaConfig.openEntityManagerInViewFilter)
    OpenEntityManagerInViewFilter osiv = new OpenEntityManagerInViewFilter();
    osiv.setServletContext(context.getServletContext());
    mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(osiv).build();
  }

  @AfterEach
  void tearDown() {
    TenantContext.clear();
    SecurityContextHolder.clearContext();
  }

  @Test
  void secondResponseComesFromCacheAndIsIdentical() {
    List<String> urls = new TransactionTemplate(txManager).execute(status -> seed());
    Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
    stats.setStatisticsEnabled(true);

    assertAll(urls.stream().map(url -> () -> {
      for (String cache : List.of("ratings", "comments", "cmsContents", "components", "widgets", "pages", "posts",
          "banners", "formDefinitions", "formSubmissions")) {
        cacheManager.getCache(cache).clear();
      }
      String first = body(url);
      stats.clear();
      String second = body(url);
      assertEquals(first, second, url);
      assertEquals(0, stats.getPrepareStatementCount(), url + " önbellek yerine DB'ye gitti");
    }));
  }

  private String body(String url) throws Exception {
    MockHttpServletResponse response = mvc.perform(get(url)).andReturn().getResponse();
    String body = response.getContentAsString(StandardCharsets.UTF_8);
    assertEquals(200, response.getStatus(), url + " → " + body);
    assertTrue(body.contains("\"result\":true"), url + " → " + body);
    return body;
  }

  private <T> T save(T entity) {
    em.persist(entity);
    return entity;
  }

  /** Her ilişkiyi dolu kurar; orderIndex ekleme sırasının TERSİ, böylece sıra kaybı da görünür. */
  private List<String> seed() {
    List<Post> posts = new ArrayList<>();
    List<Banner> banners = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      SeoInfo seo = new SeoInfo();
      seo.setTitle(key + " seo " + i);
      Post post = new Post();
      post.setTitle("Yazı " + i);
      post.setSlug(key + "-" + i);
      post.setContent("içerik");
      post.setOrderIndex(9 - i);
      post.setSeoInfo(seo);
      posts.add(save(post));

      Banner banner = new Banner();
      banner.setTitle("Afiş " + i);
      banner.setImages(new BannerImage("d" + i, null, "m" + i));
      banner.setOrderIndex(9 - i);
      banner.setSubFolder(key);
      banners.add(save(banner));
    }
    Post post = posts.get(0);

    Rating rating = null;
    Comment root = null;
    for (int i = 0; i < 2; i++) {
      rating = new Rating();
      rating.setPost(post);
      rating.setRating(4 + i);
      rating.setUserIdentifier("10.0.0." + i);
      save(rating);

      root = comment(post, null, "yorum " + i);
      comment(post, comment(post, root, "yanıt"), "yanıta yanıt");
    }

    CmsContent content = null;
    for (int i = 0; i < 3; i++) {
      CmsBasicInfo info = new CmsBasicInfo();
      info.setSectionKey(key);
      info.setTitle("Bölüm " + i);
      info.setIsActive(true);
      info.setSortOrder(9 - i);
      save(info);
      content = new CmsContent();
      content.setBasicInfo(info);
      content.setContentType("metin");
      content.setMetadata(Map.of("tam", 3, "ondalik", 1.5, "liste", List.of(1, 2)));
      save(content);
    }

    MailAccount account = new MailAccount();
    account.setName("Hesap");
    account.setFromAddress("cache-it@example.test");
    account.setSmtpHost("localhost");
    account.setSmtpPort(25);
    account.setSmtpUsername("cache-it");
    account.setSmtpPassword("sifreli-test-degeri");
    save(account);
    FormDefinition form = new FormDefinition();
    form.setTitle("Form " + key);
    form.setVersion(1);
    form.setActive(true);
    form.setSchema(new FormSchema(Map.of("sutun", 2), List.of(), List.of()));
    form.setSenderMailAccount(account);
    form.setRecipientEmail("alici@example.test");
    save(form);
    FormSubmission submission = null;
    for (int i = 0; i < 2; i++) {
      submission = new FormSubmission();
      submission.setFormDefinition(form);
      submission.setPayload(Map.of("yas", 30 + i));
      save(submission);
    }

    Widget bannerWidget = widget(WidgetTypeEnum.BANNER, 2);
    bannerWidget.setBanners(Set.copyOf(banners));
    Widget postWidget = widget(WidgetTypeEnum.POST, 1);
    postWidget.setPosts(Set.copyOf(posts));
    save(bannerWidget);
    save(postWidget);

    Component bannerComponent = component(ComponentTypeEnum.BANNER, 3);
    bannerComponent.setBanners(Set.copyOf(banners));
    Component widgetComponent = component(ComponentTypeEnum.WIDGET, 2);
    widgetComponent.setWidgets(Set.of(bannerWidget, postWidget));
    Component formComponent = component(ComponentTypeEnum.FORM, 1);
    formComponent.setForms(Set.of(form));
    for (int i = 0; i < 2; i++) {
      Page page = new Page();
      page.setTitle("Sayfa " + i);
      page.setSlug(key + "-sayfa-" + i);
      SeoInfo seo = new SeoInfo();
      seo.setTitle("sayfa seo");
      page.setSeoInfo(seo);
      page.setComponents(Set.of(bannerComponent, widgetComponent, formComponent));
      save(page);
    }
    em.flush();

    List<String> urls = new ArrayList<>(List.of(
        "/ratings/stats/" + post.getId(), "/ratings/post/" + post.getId(), "/ratings/" + rating.getId(),
        "/comments/post/" + post.getId(), "/comments/" + root.getId(),
        "/contents/" + content.getId(), "/contents/section/" + key, "/contents/section/list",
        "/contents/list", "/contents/list/paged", "/contents/list/paged?sort=sortOrder,desc&size=2",
        "/contents/list/paged?sort=contentType,asc",
        "/posts/" + post.getId(), "/posts/slug/" + post.getSlug(),
        "/pages/" + key + "-sayfa-0",
        "/widgets/" + bannerWidget.getId(), "/widgets/" + postWidget.getId(),
        "/components/" + bannerComponent.getId(), "/components/" + widgetComponent.getId(),
        "/components/" + formComponent.getId(),
        "/banners/" + banners.get(0).getId(), "/banners/sub-folders", "/banners/list/" + key,
        "/banners/list/summary/" + key,
        "/forms/" + form.getId(), "/forms/list", "/forms/list/active", "/forms/list/paged",
        "/forms/submissions/" + submission.getId(), "/forms/" + form.getId() + "/submissions",
        "/forms/" + form.getId() + "/submissions/paged?size=1", "/forms/" + form.getId() + "/submissions/count"));
    for (String resource : List.of("posts", "pages", "widgets", "components", "banners")) {
      for (String list : List.of("list", "list/summary", "list/paged", "list/summary/paged?page=1&size=2")) {
        urls.add("/" + resource + "/" + list);
      }
    }
    return urls.stream().map(url -> "/api/v1" + url).toList();
  }

  private Comment comment(Post post, Comment parent, String text) {
    Comment comment = new Comment();
    comment.setPost(post);
    comment.setParentComment(parent);
    comment.setName("Ziyaretçi");
    comment.setEmail("z@example.test");
    comment.setContent(text);
    return save(comment);
  }

  private Widget widget(WidgetTypeEnum type, int order) {
    Widget widget = new Widget();
    widget.setName("Parça " + type);
    widget.setType(type);
    widget.setOrderIndex(order);
    return widget;
  }

  private Component component(ComponentTypeEnum type, int order) {
    Component component = new Component();
    component.setName("Bileşen " + type);
    component.setType(type);
    component.setOrderIndex(order);
    return save(component);
  }
}
