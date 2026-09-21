# MSA-Commerce 모듈 개요

이 문서는 `backend/` 하위의 모든 마이크로서비스 모듈을 총괄합니다. 각 모듈의 역할, 현재 구현 상태,
그리고 (엔티티가 정의된 경우) ERD를 정리합니다. 개별 모듈에 더 자세한 설계 문서가 있는 경우
`CLAUDE.md` 링크를 함께 표기합니다.

모듈이 늘어나거나 도메인 모델이 추가/변경될 때마다 이 문서도 함께 갱신합니다.

## 전체 구성

| 모듈 | 포트 | 게이트웨이 라우팅 | DB | 상태 | 문서 |
|---|---|---|---|---|---|
| `gateway` | 8080 | - | - | 라우팅만 구성됨 | - |
| `search-server` | 8083 | `/api/search/**` | Elasticsearch | `Product` 조회용 도큐먼트 + Kafka 이벤트 소비, DB 엔티티 없음 | - |
| `product-server` | 8085 | `/api/products/**` | MySQL (`productdb`) | 스켈레톤 (엔티티 미정의) | - |
| `order-server` | 8086 | `/api/orders/**` | MySQL (`orderdb`) | 스켈레톤 (엔티티 미정의) | - |
| `payment-server` | 8087 | `/api/payments/**` | MySQL (`paymentdb`) | 스켈레톤 + Spring Batch 예제 Job만 존재, 엔티티 미정의 | - |
| `auth-server` | 8088 | `/api/auth/**` | MySQL (`authdb`) + Redis | 이메일 인증 회원가입 구현 완료 | [`backend/auth-server/CLAUDE.md`](backend/auth-server/CLAUDE.md) |
| `user-server` | 8090 | `/api/users/**` | MySQL (`userdb`) | 프로필 CRUD 구현 완료 | [`backend/user-server/CLAUDE.md`](backend/user-server/CLAUDE.md) |
| `event-server` | 8089 | `/api/events/**` | MySQL (`eventdb`) + Redis + Kafka | 스켈레톤 (실시간 쿠폰 발급용, 엔티티 미정의) | - |

> "스켈레톤"으로 표기된 모듈은 `build.gradle.kts`/`Dockerfile`/`Application.kt`와 인프라 의존성만
> 준비되어 있고, 아직 JPA 엔티티나 비즈니스 로직이 작성되지 않은 상태입니다. 이런 모듈은 ERD가 없고
> 구현이 진행되면 이 문서에도 ERD 섹션을 추가합니다.

## 설계 시 공통 고려사항

이 서비스는 MSA이므로 각 모듈이 여러 파드(인스턴스)로 스케일 아웃되어 **동일한 DB에 동시에 접근하는
상황**을 항상 고려해야 합니다. 단일 인스턴스에서만 안전한 로직(JVM 내부 락, 로컬 캐시, 메모리 상의
중복 체크 등)에 의존하지 말고, 다음 사항을 염두에 두고 설계합니다.

- **유니크 제약을 최종 방어선으로 사용**: 조회 후 저장(`existsBy...` → `save`) 방식의 중복 체크는
  파드 간 경쟁 상태에서 깨질 수 있으므로, DB 유니크 제약을 두고 제약 위반 예외(`DataIntegrityViolationException`)를
  처리해 정상적인 실패 응답으로 변환합니다.
- **동시 수정 제어**: 같은 행을 여러 파드가 동시에 갱신할 수 있는 경우 낙관적 락(`@Version`) 또는
  비관적 락, 원자적 UPDATE 쿼리 등으로 갱신 유실(lost update)을 방지합니다.
- **분산 환경에서의 상태 공유**: 파드 간 공유되어야 하는 임시 상태(예: 이메일 인증 진행 상태)는 로컬 메모리가
  아닌 Redis 등 외부 저장소에 두고, 필요하면 분산 락을 사용합니다.
- **트랜잭션 범위와 멱등성**: 요청이 재시도되거나 여러 파드에서 중복 처리되어도 결과가 같도록 멱등하게 설계하고,
  스케줄러/배치처럼 파드마다 실행되는 작업은 중복 실행을 막는 장치(분산 락 등)를 둡니다.
- **Kafka 이벤트 처리**: 컨슈머 그룹 내 파드 간 재분배와 재전달로 같은 이벤트가 중복 처리될 수 있으므로
  컨슈머 로직도 멱등하게 작성합니다.

## `auth-server`

로그인 자격증명(이메일/비밀번호)을 관리하는 서버입니다. 아이디는 이메일이며, 이메일 인증을
통과해야만 회원가입이 완료됩니다. 자세한 API 플로우는 [`backend/auth-server/CLAUDE.md`](backend/auth-server/CLAUDE.md)
를 참고하세요.

### ERD

```mermaid
erDiagram
    ACCOUNTS {
        BIGINT id PK
        VARCHAR email UK "로그인 아이디, 인증 완료된 이메일만 저장"
        VARCHAR password "BCrypt 해시"
        DATETIME created_at
    }
```

이메일 인증 진행 상태(코드 발송/인증 완료)는 DB 테이블이 아니라 Redis 키(`email-verification:{email}`,
`email-verified:{email}`)로만 TTL과 함께 임시 관리되므로 ERD에는 포함하지 않습니다.

## `user-server`

`auth-server`가 소유한 로그인 자격증명과는 분리된 사용자 프로필(닉네임, 연락처, 프로필 이미지 등)을
관리하는 서버입니다. `authUserId` 컬럼 값으로 `auth-server`의 `Account.id`를 참조하지만, DB가 분리되어
있으므로 FK 제약은 걸지 않습니다. 자세한 API는 [`backend/user-server/CLAUDE.md`](backend/user-server/CLAUDE.md)
를 참고하세요.

### ERD

```mermaid
erDiagram
    USER_PROFILES {
        BIGINT id PK
        BIGINT auth_user_id UK "auth-server Account.id 참조 (FK 아님)"
        VARCHAR nickname UK
        VARCHAR phone_number
        VARCHAR profile_image_url
        DATETIME created_at
        DATETIME updated_at
    }
```

## `search-server`

상품 검색을 위한 Elasticsearch 조회 서버입니다. `product-server`가 발행하는 Kafka 이벤트
(`product-events`)를 소비해 Elasticsearch에 색인하는 구조를 목표로 하며, `Product`는 JPA 엔티티가
아닌 색인용 데이터 클래스입니다. 관계형 DB를 사용하지 않아 ERD가 없습니다.

## `product-server` / `order-server` / `payment-server` / `event-server`

각각 MySQL 데이터베이스(`productdb`, `orderdb`, `paymentdb`, `eventdb`)와 Redis/Kafka 의존성이
`docker-compose`에 준비되어 있지만, 아직 `Application.kt` 외의 도메인 엔티티가 작성되지 않았습니다
(`payment-server`는 Spring Batch 예제 Job만 존재). 도메인 모델이 확정되면 이 문서에 ERD 섹션을
추가합니다.

## `gateway`

Spring Cloud Gateway로 각 서버로의 경로를 라우팅합니다. 관계형 DB를 사용하지 않아 ERD가 없습니다.
