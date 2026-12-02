package com.ureca.snac.config;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;

import java.util.List;

/**
 * 서버 간 전달에만 쓰는 내부 브로커 토픽에 클라이언트가 접근하지 못하게 막는다.
 *
 * 미해결 사용자 메시지 토픽에는 다른 사용자의 알림 본문이, 사용자 레지스트리 토픽에는 세션 정보가 실린다.
 * 클라이언트가 구독하면 남의 알림을 엿볼 수 있고, 발행하면 다른 사용자에게 가짜 알림을 보낼 수 있다.
 * 서버 자신의 구독과 발행은 브로커 채널로 처리되어 클라이언트 인바운드 채널을 거치지 않는다.
 */
public class InternalBrokerDestinationInterceptor implements ChannelInterceptor {

    public static final String UNRESOLVED_USER_DESTINATION = "/topic/unresolved-user-destination";
    public static final String USER_REGISTRY_DESTINATION = "/topic/simp-user-registry";

    private static final List<String> INTERNAL_DESTINATIONS = List.of(
            UNRESOLVED_USER_DESTINATION,
            USER_REGISTRY_DESTINATION
    );

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        if ((StompCommand.SUBSCRIBE.equals(command) || StompCommand.SEND.equals(command))
                && isInternal(accessor.getDestination())) {
            throw new MessageDeliveryException("내부 브로커 목적지에는 접근할 수 없습니다: " + accessor.getDestination());
        }
        return message;
    }

    static boolean isInternal(String destination) {
        return destination != null && INTERNAL_DESTINATIONS.stream().anyMatch(destination::startsWith);
    }
}
