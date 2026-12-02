package com.ureca.snac.notification;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.config.StompBrokerRelayRegistration;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 서버가 여러 대일 때 사용자 대상 실시간 알림이 전달되는지 재현한다.
 *
 * 알림은 RabbitMQ 공유 큐(notification_queue)를 여러 서버가 나눠 소비한 뒤 convertAndSendToUser로 보낸다.
 * 따라서 알림을 소비한 서버와 사용자의 소켓이 붙은 서버가 다를 수 있다.
 * 서버 A, B를 띄우고 사용자를 각 서버에 연결한 뒤, 알림 100건을 두 서버에서 번갈아 보내 전달률을 측정한다.
 * 결과는 build/reports/notification/multi-instance-delivery.md 에 기록된다.
 */
class MultiInstanceUserNotificationTest {

    private static final int EVENTS = 100;
    private static final String RABBIT_USER = "snac";
    private static final String RABBIT_PASS = "snac-test";
    private static final List<String> REPORT = new ArrayList<>();

    private static final GenericContainer<?> RABBIT = new GenericContainer<>(DockerImageName.parse("rabbitmq:3.13-management"))
            .withEnv("RABBITMQ_DEFAULT_USER", RABBIT_USER)
            .withEnv("RABBITMQ_DEFAULT_PASS", RABBIT_PASS)
            .withCopyToContainer(Transferable.of("[rabbitmq_management,rabbitmq_stomp]."), "/etc/rabbitmq/enabled_plugins")
            .withExposedPorts(5672, 61613)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

    static {
        RABBIT.start();
    }

    enum Mode {
        SIMPLE_BROKER("SimpleBroker (전환 전)"),
        BROKER_RELAY("Broker Relay (수정 전 운영 설정)"),
        BROKER_RELAY_WITH_USER_BROADCAST("Broker Relay + 미해결 사용자 메시지 브로드캐스트 (수정 후 운영 설정)");

        final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    @AfterAll
    static void writeReport() throws IOException {
        Path out = Path.of("build/reports/notification/multi-instance-delivery.md");
        Files.createDirectories(out.getParent());
        List<String> lines = new ArrayList<>();
        lines.add("# 다중 인스턴스 사용자 알림 전달률");
        lines.add("");
        lines.add("- 서버 2대(A, B), 사용자 2명(A에 alice, B에 bob 연결), 사용자별 알림 " + EVENTS + "건");
        lines.add("- 알림을 보내는 서버는 A, B 번갈아 선택 (RabbitMQ 공유 큐를 두 서버가 나눠 소비하는 상황)");
        lines.add("");
        lines.add("| 설정 | 전달 | 전달률 |");
        lines.add("| --- | ---: | ---: |");
        lines.addAll(REPORT);
        Files.write(out, lines);
        RABBIT.stop();
    }

    @Test
    void SimpleBroker는_다른_서버에_연결된_사용자에게_알림을_전달하지_못한다() throws Exception {
        double rate = measure(Mode.SIMPLE_BROKER);
        assertThat(rate).isLessThan(1.0);
    }

    @Test
    void BrokerRelay만으로는_다른_서버의_사용자_대상_알림을_해석하지_못한다() throws Exception {
        double rate = measure(Mode.BROKER_RELAY);
        assertThat(rate).isLessThan(1.0);
    }

    @Test
    void 미해결_사용자_메시지를_브로드캐스트하면_모든_알림이_전달된다() throws Exception {
        double rate = measure(Mode.BROKER_RELAY_WITH_USER_BROADCAST);
        assertThat(rate).isEqualTo(1.0);
    }

    private double measure(Mode mode) throws Exception {
        try (ConfigurableApplicationContext serverA = startServer(mode);
             ConfigurableApplicationContext serverB = startServer(mode)) {
            Map<String, Set<String>> received = new ConcurrentHashMap<>();
            StompSession alice = connect(serverA, "alice", received);
            StompSession bob = connect(serverB, "bob", received);
            TimeUnit.MILLISECONDS.sleep(1_500);

            SimpMessagingTemplate[] senders = {
                    serverA.getBean(SimpMessagingTemplate.class),
                    serverB.getBean(SimpMessagingTemplate.class)
            };
            for (int i = 0; i < EVENTS; i++) {
                SimpMessagingTemplate sender = senders[i % 2];
                sender.convertAndSendToUser("alice", "/queue/trade", "alice-" + i);
                sender.convertAndSendToUser("bob", "/queue/trade", "bob-" + i);
            }

            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline && total(received) < EVENTS * 2) {
                TimeUnit.MILLISECONDS.sleep(100);
            }
            alice.disconnect();
            bob.disconnect();

            int delivered = total(received);
            double rate = delivered / (double) (EVENTS * 2);
            REPORT.add(String.format("| %s | %d/%d | %.1f%% |", mode.label, delivered, EVENTS * 2, rate * 100));
            return rate;
        }
    }

    private static int total(Map<String, Set<String>> received) {
        return received.values().stream().mapToInt(Set::size).sum();
    }

    private static ConfigurableApplicationContext startServer(Mode mode) {
        return new SpringApplicationBuilder(TestServer.class)
                .properties(
                        "server.port=0",
                        "spring.main.banner-mode=off",
                        "test.broker.mode=" + mode.name(),
                        "test.rabbit.host=" + RABBIT.getHost(),
                        "test.rabbit.stomp-port=" + RABBIT.getMappedPort(61613))
                .run();
    }

    private static StompSession connect(ConfigurableApplicationContext server, String user,
                                        Map<String, Set<String>> received) throws Exception {
        int port = ((ServletWebServerApplicationContext) server).getWebServer().getPort();
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new StringMessageConverter());
        StompSession session = client.connectAsync("ws://localhost:" + port + "/ws?user=" + user,
                new StompSessionHandlerAdapter() {
                }).get(10, TimeUnit.SECONDS);
        session.subscribe("/user/queue/trade", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return String.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                received.computeIfAbsent(user, key -> ConcurrentHashMap.newKeySet()).add((String) payload);
            }
        });
        return session;
    }

    @SpringBootConfiguration
    @ImportAutoConfiguration({
            ServletWebServerFactoryAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class,
            WebSocketServletAutoConfiguration.class,
            JacksonAutoConfiguration.class
    })
    @EnableWebSocketMessageBroker
    static class TestServer implements WebSocketMessageBrokerConfigurer {

        private final Environment env;

        TestServer(Environment env) {
            this.env = env;
        }

        /**
     * WebConfigRabbitMQ.configureMessageBroker 와 같은 구성을 모드별로 재현한다.
     * BROKER_RELAY_WITH_USER_BROADCAST 가 현재 WebConfigRabbitMQ 설정과 같다.
     */
        @Override
        public void configureMessageBroker(MessageBrokerRegistry registry) {
            Mode mode = Mode.valueOf(env.getProperty("test.broker.mode"));
            if (mode == Mode.SIMPLE_BROKER) {
                registry.enableSimpleBroker("/queue", "/topic");
            } else {
                StompBrokerRelayRegistration relay = registry.enableStompBrokerRelay("/queue", "/topic")
                        .setRelayHost(env.getProperty("test.rabbit.host"))
                        .setRelayPort(Integer.parseInt(env.getProperty("test.rabbit.stomp-port")))
                        .setClientLogin(RABBIT_USER)
                        .setClientPasscode(RABBIT_PASS)
                        .setSystemLogin(RABBIT_USER)
                        .setSystemPasscode(RABBIT_PASS);
                if (mode == Mode.BROKER_RELAY_WITH_USER_BROADCAST) {
                    relay.setUserDestinationBroadcast("/topic/unresolved-user-destination")
                            .setUserRegistryBroadcast("/topic/simp-user-registry");
                }
            }
            registry.setApplicationDestinationPrefixes("/app");
            registry.setUserDestinationPrefix("/user");
        }

        @Override
        public void registerStompEndpoints(StompEndpointRegistry registry) {
            registry.addEndpoint("/ws")
                    .setAllowedOriginPatterns("*")
                    .setHandshakeHandler(new DefaultHandshakeHandler() {
                        @Override
                        protected Principal determineUser(ServerHttpRequest request, WebSocketHandler handler,
                                                          Map<String, Object> attributes) {
                            String query = request.getURI().getQuery();
                            String user = query.substring(query.indexOf("user=") + "user=".length());
                            return () -> user;
                        }
                    });
        }
    }
}
