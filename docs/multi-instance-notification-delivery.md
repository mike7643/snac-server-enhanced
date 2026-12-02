# 다중 인스턴스 사용자 알림 전달률

## 결과 요약

서버 2대(A, B)에 사용자 2명을 나눠 연결하고, 사용자별 알림 100건(총 200건)을 두 서버에서 번갈아 보냈을 때:

| 설정 | 전달 | 전달률 |
| --- | ---: | ---: |
| SimpleBroker (Broker Relay 전환 전) | 100/200 | 50.0% |
| Broker Relay (수정 전 운영 설정) | 100/200 | 50.0% |
| Broker Relay + 미해결 사용자 메시지 브로드캐스트 (수정 후) | 200/200 | 100% |

## 문제

- 거래·매칭·취소·에러 알림은 RabbitMQ 공유 큐(`notification_queue` 등)를 여러 서버가 나눠 소비한 뒤 `convertAndSendToUser`로 보낸다.
- 알림을 소비한 서버와 사용자의 소켓이 붙은 서버가 다를 수 있다.
- SimpleBroker는 서버 메모리 안에서만 메시지를 전달하므로 다른 서버의 사용자에게 닿지 않는다.
- Broker Relay로 바꿔도 사용자 대상 목적지(`/user/{username}/queue/...`)는 알림을 보내는 서버의 세션 목록으로 해석한다. 사용자 세션이 다른 서버에 있으면 해석하지 못하고 버려진다.
  - 그래서 수정 전 운영 설정도 SimpleBroker와 같은 50%였다. `/topic` 브로드캐스트는 Relay로 모든 서버에 전달된다.

## 수정

`WebConfigRabbitMQ`의 Relay 설정에 두 가지를 추가했다.

- `setUserDestinationBroadcast("/topic/unresolved-user-destination")`: 이 서버에서 해석하지 못한 사용자 메시지를 RabbitMQ 토픽으로 브로드캐스트해, 세션을 가진 서버가 전달한다.
- `setUserRegistryBroadcast("/topic/simp-user-registry")`: 서버 간 사용자 세션 목록을 공유한다.
- `InternalBrokerDestinationInterceptor`: 두 토픽에는 다른 사용자의 알림 본문과 세션 정보가 실리므로, 클라이언트의 SUBSCRIBE와 SEND를 차단한다.
  - 차단하지 않으면 내부 토픽을 구독한 클라이언트가 다른 사용자의 알림을 그대로 받는 것을 테스트로 확인했다.

## 측정 방법

- `MultiInstanceUserNotificationTest`
- RabbitMQ 3.13 (STOMP 플러그인) Testcontainers, 같은 JVM에 Spring 웹소켓 서버 2대 기동
- 서버 구성은 `WebConfigRabbitMQ.configureMessageBroker`와 같은 브로커 설정을 모드별로 재현
- 알림 발송 서버를 A, B로 번갈아 선택해 공유 큐를 두 서버가 나눠 소비하는 상황을 재현
- 측정 전 Relay 연결 준비와 준비 메시지 수신을 확인해, 고정 대기 없이 전달 경로가 열린 뒤 측정
- Relay 모드에서는 내부 토픽을 구독한 클라이언트가 아무 메시지도 받지 못하는지 함께 확인
