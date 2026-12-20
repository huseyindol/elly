package com.cms.config;

import java.time.Duration;

import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.datatype.hibernate7.Hibernate7Module;

@Configuration
@EnableCaching
@Slf4j
public class CacheConfig implements CachingConfigurer {

  abstract static class ComponentMixIn {
    @JsonIgnore
    abstract java.util.Set<com.cms.entity.Page> getPages();
  }

  abstract static class CommentMixIn {
    @JsonIgnore
    abstract com.cms.entity.Comment getParentComment();
  }

  private ObjectMapper createRedisObjectMapper() {
    Hibernate7Module hibernateModule = new Hibernate7Module();
    hibernateModule.configure(Hibernate7Module.Feature.FORCE_LAZY_LOADING, false);
    hibernateModule.configure(Hibernate7Module.Feature.SERIALIZE_IDENTIFIER_FOR_LAZY_NOT_LOADED_OBJECTS, false);
    hibernateModule.configure(Hibernate7Module.Feature.REPLACE_PERSISTENT_COLLECTIONS, true);

    // Jackson 2 varsayilanlari: Redis'teki mevcut kayitlarin bicimi korunur (surum gecisinde ortak Redis).
    return JsonMapper.builder()
        .configureForJackson2()
        .addModule(hibernateModule)
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .addMixIn(com.cms.entity.Component.class, ComponentMixIn.class)
        .addMixIn(com.cms.entity.Comment.class, CommentMixIn.class)
        .activateDefaultTyping(
            BasicPolymorphicTypeValidator.builder()
                .allowIfBaseType(Object.class)
                .build(),
            DefaultTyping.NON_FINAL,
            JsonTypeInfo.As.PROPERTY)
        .build();
  }

  @Bean
  public RedisCacheConfiguration redisCacheConfiguration() {
    GenericJacksonJsonRedisSerializer jsonSerializer = new GenericJacksonJsonRedisSerializer(
        createRedisObjectMapper());

    return RedisCacheConfiguration.defaultCacheConfig()
        .entryTtl(Duration.ofMinutes(10))
        .computePrefixWith(cacheName -> {
          String tenantId = TenantContext.getTenantId();
          if (tenantId == null || tenantId.isBlank()) {
            tenantId = "default";
          }
          return tenantId + "::" + cacheName + "::";
        })
        .serializeKeysWith(
            RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
        .serializeValuesWith(
            RedisSerializationContext.SerializationPair.fromSerializer(jsonSerializer));
  }

  @Bean
  public CacheManager cacheManager(RedisConnectionFactory connectionFactory,
      RedisCacheConfiguration redisCacheConfiguration) {
    return RedisCacheManager.builder(connectionFactory)
        .cacheDefaults(redisCacheConfiguration)
        .transactionAware()
        .build();
  }

  @Bean
  public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
    GenericJacksonJsonRedisSerializer jsonSerializer = new GenericJacksonJsonRedisSerializer(
        createRedisObjectMapper());
    RedisTemplate<String, Object> template = new RedisTemplate<>();
    template.setConnectionFactory(connectionFactory);
    template.setKeySerializer(new StringRedisSerializer());
    template.setHashKeySerializer(new StringRedisSerializer());
    template.setValueSerializer(jsonSerializer);
    template.setHashValueSerializer(jsonSerializer);
    return template;
  }

  @Override
  public CacheErrorHandler errorHandler() {
    return new GracefulCacheErrorHandler();
  }
}
