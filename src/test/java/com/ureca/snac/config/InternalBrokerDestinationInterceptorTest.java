package com.ureca.snac.config;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InternalBrokerDestinationInterceptorTest {

    private final InternalBrokerDestinationInterceptor interceptor = new InternalBrokerDestinationInterceptor();

    @Test
    void 클라이언트는_미해결_사용자_메시지_토픽을_구독할_수_없다() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, InternalBrokerDestinationInterceptor.UNRESOLVED_USER_DESTINATION), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void 클라이언트는_사용자_레지스트리_토픽을_구독할_수_없다() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, InternalBrokerDestinationInterceptor.USER_REGISTRY_DESTINATION), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void 클라이언트는_내부_토픽에_메시지를_발행할_수_없다() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SEND, InternalBrokerDestinationInterceptor.UNRESOLVED_USER_DESTINATION), null))
                .isInstanceOf(MessageDeliveryException.class);
    }

    @Test
    void 일반_사용자_알림과_공개_토픽_구독은_허용한다() {
        Message<byte[]> userQueue = frame(StompCommand.SUBSCRIBE, "/user/queue/trade");
        Message<byte[]> publicTopic = frame(StompCommand.SUBSCRIBE, "/topic/connected-users");

        assertThat(interceptor.preSend(userQueue, null)).isSameAs(userQueue);
        assertThat(interceptor.preSend(publicTopic, null)).isSameAs(publicTopic);
    }

    private static Message<byte[]> frame(StompCommand command, String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setDestination(destination);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
