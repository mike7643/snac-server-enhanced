package com.ureca.snac.config;

import com.ureca.snac.auth.util.JWTUtil;
import com.ureca.snac.auth.util.TokenClaims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.ureca.snac.common.RedisKeyConstants.WS_CONNECTED_PREFIX;

@Slf4j
@Configuration
@Profile("!scheduler")
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebConfigRabbitMQ implements WebSocketMessageBrokerConfigurer {

    private final JWTUtil jwtUtil;
    private final StompRelayProperties stompProps;
    private final StringRedisTemplate redisTemplate;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
//        registry.enableSimpleBroker("/queue", "/topic");

        registry.enableStompBrokerRelay("/queue", "/topic")
                .setRelayHost(stompProps.getHost())
                .setRelayPort(stompProps.getPort())
                .setClientLogin(stompProps.getClientLogin())
                .setClientPasscode(stompProps.getClientPasscode())
                .setSystemLogin(stompProps.getSystemLogin())
                .setSystemPasscode(stompProps.getSystemPasscode())
                // 알림은 공유 큐를 소비한 서버에서 convertAndSendToUser로 보내는데, 사용자 세션은 소켓이 붙은 서버만 안다.
                // 이 서버에서 해석하지 못한 사용자 메시지를 다른 서버로 브로드캐스트해, 세션을 가진 서버가 전달하게 한다.
                // 두 토픽은 클라이언트가 접근하지 못하도록 InternalBrokerDestinationInterceptor로 막는다.
                .setUserDestinationBroadcast(InternalBrokerDestinationInterceptor.UNRESOLVED_USER_DESTINATION)
                .setUserRegistryBroadcast(InternalBrokerDestinationInterceptor.USER_REGISTRY_DESTINATION);

        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();

    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor
                        .getAccessor(message, StompHeaderAccessor.class);

                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String authHeader = accessor.getFirstNativeHeader("Authorization");
                    if (authHeader != null && authHeader.startsWith("Bearer ")) {
                        String token = authHeader.substring(7);
                        String email = resolveAccessTokenUsername(token);

                        // [중복 접속 체크 & 등록]
                        String redisKey = WS_CONNECTED_PREFIX + email;
                        Boolean already = redisTemplate.opsForValue().setIfAbsent(redisKey, "1", 1, TimeUnit.DAYS); // 1일 TTL

                        // 이미 소켓 연결 중인 상태 (중복)
                        if (Boolean.FALSE.equals(already)) {
                            throw new IllegalStateException("이미 소켓 연결 중입니다.");
                        }

                        Authentication user = new UsernamePasswordAuthenticationToken(
                                email, null,
                                List.of(new SimpleGrantedAuthority("ROLE_USER"))
                        );
                        accessor.setUser(user);
                    }
                }
                return message;
            }
        }, new InternalBrokerDestinationInterceptor());
    }

    // STOMP 연결 시에도 HTTP 와 동일하게 액세스 토큰만 허용한다. (refresh/social 토큰, 위변조 토큰 거절)
    private String resolveAccessTokenUsername(String token) {
        try {
            TokenClaims claims = jwtUtil.parse(token);
            if (claims.isCategory(JWTUtil.ACCESS) && claims.username() != null) {
                return claims.username();
            }
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("웹소켓 연결 토큰 검증 실패: {}", e.getClass().getSimpleName());
        }
        throw new IllegalArgumentException("유효하지 않은 토큰입니다.");
    }
}
