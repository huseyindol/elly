package com.cms.config;

import jakarta.websocket.server.ServerContainer;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

  @Override
  public void configureMessageBroker(MessageBrokerRegistry config) {
    // In-memory broker, V1 için yeterli (çok instance gerektiğinde RabbitMQ relay'e geçilir)
    config.enableSimpleBroker("/topic", "/user");
    config.setApplicationDestinationPrefixes("/app");
    config.setUserDestinationPrefix("/user");
  }

  @Override
  public void registerStompEndpoints(StompEndpointRegistry registry) {
    registry.addEndpoint("/ws")
        .setAllowedOriginPatterns("*")
        .withSockJS();
    // SockJS protokolü implemente etmeyen istemciler için raw WebSocket ucu
    // (örn. macOS ajanı). Aynı broker ve CONNECT-auth kurallarına bağlanır;
    // tarayıcı/mobile /ws (SockJS) ucunda değişiksiz kalır.
    registry.addEndpoint("/ws-native")
        .setAllowedOriginPatterns("*");
  }

  @Override
  public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
    // Ekran görüntüsü (JPEG base64) ve uzaktan kumanda yükleri için genişletilmiş sınırlar.
    registration.setMessageSizeLimit(512 * 1024);
    registration.setSendBufferSizeLimit(1024 * 1024);
    registration.setSendTimeLimit(20_000);
    // Tomcat WsSci ServerContainer'ı ServletContextInitializer'dan sonra kurabildiğinden
    // oturum başına metin/ikili tampon sınırını bağlantı açılışında doğrudan uygula.
    registration.addDecoratorFactory(handler -> new WebSocketHandlerDecorator(handler) {
      @Override
      public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        session.setTextMessageSizeLimit(512 * 1024);
        session.setBinaryMessageSizeLimit(512 * 1024);
        super.afterConnectionEstablished(session);
      }
    });
  }

  /**
   * Spring'in STOMP taşıma sınırına ek olarak Tomcat'in alttaki jakarta.websocket
   * metin/ikili tampon sınırını (varsayılan 8 KB) 512 KB'a yükseltir.
   */
  @Bean
  public ServletContextInitializer webSocketContainerInitializer() {
    return servletContext -> {
      try {
        servletContext.setInitParameter("org.apache.tomcat.websocket.textBufferSize", String.valueOf(512 * 1024));
        servletContext.setInitParameter("org.apache.tomcat.websocket.binaryBufferSize", String.valueOf(512 * 1024));
      } catch (IllegalStateException | IllegalArgumentException ignored) {
        // Test veya farklı servlet konteyneri bağlamında init parameter kilitli olabilir.
      }
      Object attr = servletContext.getAttribute("jakarta.websocket.server.ServerContainer");
      if (attr instanceof ServerContainer container) {
        container.setDefaultMaxTextMessageBufferSize(512 * 1024);
        container.setDefaultMaxBinaryMessageBufferSize(512 * 1024);
      }
    };
  }
}
