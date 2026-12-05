package com.ureca.snac;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * 애플리케이션 전체 컨텍스트가 뜨는지 확인한다.
 * MySQL, Redis, RabbitMQ(STOMP)는 컨테이너로 띄우고, 외부 서비스 설정은 형식만 맞춘 테스트 값을 넣는다.
 */
@SpringBootTest(properties = {
        "AZURE_OPENAI_API_KEY=test-key",
        "AZURE_OPENAI_ENDPOINT=https://test.openai.azure.com/",
        "NAVER_CLIENT_ID=test", "NAVER_CLIENT_SECRET=test", "NAVER_REDIRECT_URI=http://localhost/login/oauth2/code/naver",
        "GOOGLE_CLIENT_ID=test", "GOOGLE_CLIENT_SECRET=test", "GOOGLE_REDIRECT_URI=http://localhost/login/oauth2/code/google",
        "KAKAO_CLIENT_ID=test", "KAKAO_CLIENT_SECRET=test", "KAKAO_REDIRECT_URI=http://localhost/login/oauth2/code/kakao",
        "KAKAO_ADMIN_KEY=test",
        "AWS_SNS_ACCESS_KEY=test", "AWS_SNS_SECRET_KEY=test", "REGION=ap-northeast-2",
        "AWS_ACCESS_KEY_ID=test", "AWS_SECRET_ACCESS_KEY=test",
        "MAIL_USERNAME=test@example.com", "MAIL_PASSWORD=test",
        "JWT_SECRET_KEY=context-load-test-secret-key-at-least-32-bytes",
        "TOSS_SECRET_KEY=test",
        "AES_PASSPHRASE=test-passphrase", "AES_SALT=5c0744940b5c369b",
        "SHEDLOCK_NAMESPACE=snac-test"
})
class SnacServerApplicationTests {

    private static final String RABBIT_USER = "snac";
    private static final String RABBIT_PASS = "snac-test";

    private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"));

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.2-alpine")).withExposedPorts(6379);

    private static final GenericContainer<?> RABBIT = new GenericContainer<>(DockerImageName.parse("rabbitmq:3.13-management"))
            .withEnv("RABBITMQ_DEFAULT_USER", RABBIT_USER)
            .withEnv("RABBITMQ_DEFAULT_PASS", RABBIT_PASS)
            .withCopyToContainer(Transferable.of("[rabbitmq_management,rabbitmq_stomp]."), "/etc/rabbitmq/enabled_plugins")
            .withExposedPorts(5672, 61613)
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));

    static {
        MYSQL.start();
        REDIS.start();
        RABBIT.start();
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("DB_URL", MYSQL::getJdbcUrl);
        registry.add("DB_USERNAME", MYSQL::getUsername);
        registry.add("DB_PASSWORD", MYSQL::getPassword);
        registry.add("REDIS_HOST", REDIS::getHost);
        registry.add("REDIS_PORT", () -> REDIS.getMappedPort(6379));
        registry.add("RABBITMQ_HOST", RABBIT::getHost);
        registry.add("RABBITMQ_PORT", () -> RABBIT.getMappedPort(5672));
        registry.add("RABBITMQ_USERNAME", () -> RABBIT_USER);
        registry.add("RABBITMQ_PASSWORD", () -> RABBIT_PASS);
        registry.add("STOMP_HOST", RABBIT::getHost);
        registry.add("STOMP_PORT", () -> RABBIT.getMappedPort(61613));
        registry.add("STOMP_CLIENT_LOGIN", () -> RABBIT_USER);
        registry.add("STOMP_CLIENT_PASS", () -> RABBIT_PASS);
        registry.add("STOMP_SYSTEM_LOGIN", () -> RABBIT_USER);
        registry.add("STOMP_SYSTEM_PASS", () -> RABBIT_PASS);
    }

    @Test
    void contextLoads() {
    }
}
