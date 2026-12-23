# dowoo API 명세서

## 0. 문서 개요

### 0.1 목적

기존 프론트엔드(React + Vite, IndexedDB/LocalStorage 기반)를 백엔드 연동 구조로 전환하기 위한 API 명세서. 프론트엔드의 기존 타입(`src/types/novel.ts`, `src/types/settings.ts`)과 필드명을 최대한 맞춰서 마이그레이션 비용을 줄인다.

### 0.2 서비스 구성

| 서비스 | 기술 스택 | 담당 영역 | Base URL (개발) |
| --- | --- | --- | --- |
| **Core API** | Spring Boot + Spring Security(JWT) | 회원가입/로그인(아이디/비밀번호), 서재(소설/챕터), 용어집, API 키·테마 설정, **AI API로의 내부 프록시** | `http://localhost:8080` |
| **AI API** | FastAPI (Python) | 웹소설 크롤링/파싱, Gemini 번역 스트리밍 (Core API 전용, 외부 비공개) | `http://localhost:8000` (사설 네트워크 전용) |

- 두 서비스는 **동일한 PostgreSQL 인스턴스**를 데이터 저장소로 공유한다. 단, 실제로 DB에 접근하는 것은 Core API뿐이다. AI API는 DB 접근 권한이 없는 완전한 stateless 계산 서비스로, 크롤링/번역에 필요한 모든 입력값(API 키, 프롬프트, 원문 등)을 Core API가 매 요청마다 body에 담아 전달한다.
- **프론트엔드는 Core API만 호출한다.** AI API는 외부에 노출되지 않고 Core API가 사설 네트워크에서만 호출하는 내부 전용 서비스다. 이렇게 하면 로그인/토큰 검증 로직이 Spring Boot(Core API) 한 곳에만 존재하면 되고, FastAPI 쪽에는 JWT 검증을 별도로 구현할 필요가 없다.
- 소설/챕터처럼 스키마가 고정된 데이터는 PostgreSQL의 일반 컬럼(RDB)으로, 테마 프리셋처럼 사용자가 자유롭게 구성하는 값(`Partial<ThemeSettings>`)은 PostgreSQL의 `JSONB` 컬럼으로 저장한다. 문서 구조가 자주 바뀌지 않는 이 프로젝트 규모에서는 별도 NoSQL(MongoDB 등) 없이 PostgreSQL 단일 DB + JSONB 조합으로 충분하다.

### 0.3 공통 응답 포맷

모든 REST 엔드포인트(SSE 제외)는 아래 포맷으로 응답한다.

```json
{
  "status": 200,
  "data": {},
  "message": "요청이 성공적으로 처리되었습니다.",
  "error": null
}
```

| 필드명 | 타입 | 설명 |
| --- | --- | --- |
| status | Integer | HTTP 상태 코드와 동일한 값 |
| data | Object \| Array \| null | 성공 시 실제 응답 데이터, 실패 시 `null` |
| message | String | 사람이 읽을 수 있는 처리 결과 메시지 |
| error | Object \| null | 실패 시 `{ code, details }`, 성공 시 `null` |

### 0.4 인증 방식

- Access Token: JWT(HS256, Core API가 자체 발급/검증하는 대칭키 — OAuth2 IdP가 없어 비대칭키 공개키 배포가 필요 없으므로 단순한 HS256을 사용), `Authorization: Bearer {accessToken}` 헤더로 전달. 만료 30분 고정(`JwtTokenProvider`). **검증은 Core API에서만 수행**한다.
- Refresh Token: `httpOnly`, `SameSite=Lax` 쿠키(`refresh_token`, path=`/api/v1/auth`)로 전달. 만료 14일 고정(`RefreshTokenService`). JS에서 접근 불가. 원문 값은 쿠키에만 담기고 DB에는 SHA-256 해시만 저장되며, `/auth/refresh` 호출 시마다 회전(rotate)된다. `Secure` 속성은 사용자가 설정할 필요 없이 요청이 HTTPS로 왔는지(`request.isSecure()`, 리버스 프록시의 `X-Forwarded-Proto` 헤더 기준)를 보고 매 요청마다 자동으로 결정된다.
- AI API는 JWT를 전혀 검증하지 않는다 (사용자 인증 개념 자체가 없음). 대신 Core API → AI API 요청에 고정 서비스 시크릿인 `X-Internal-Token` 헤더를 실어 보내고, AI API는 이 값이 일치하는지만 확인한다. 자세한 내부 엔드포인트는 9장 참고.

### 0.5 공통 에러 코드

| 에러 코드 | HTTP 상태 | 설명 |
| --- | --- | --- |
| `UNAUTHORIZED` | 401 | Access Token이 없거나 유효하지 않음 |
| `TOKEN_EXPIRED` | 401 | Access Token 만료 (프론트는 `/auth/refresh` 호출 후 재시도) |
| `FORBIDDEN` | 403 | 본인 소유가 아닌 리소스 접근 |
| `RESOURCE_NOT_FOUND` | 404 | 요청한 리소스가 존재하지 않음 |
| `VALIDATION_ERROR` | 400 | 요청 값 검증 실패 |
| `RATE_LIMITED` | 429 | 요청 빈도 초과 |
| `INTERNAL_ERROR` | 500 | 서버 내부 오류 |

도메인 전용 에러 코드는 각 엔드포인트 섹션에서 별도 기술한다.

### 0.6 데이터 모델 요약 (PostgreSQL)

| 테이블 | 주요 컬럼 | 비고 |
| --- | --- | --- |
| `users` | id(uuid, PK), username, password_hash, created_at, withdrawn_at | `username` 유니크. 커뮤니티 기능이 없어 닉네임/프로필 이미지 등 표시용 필드는 두지 않는다 — 계정은 API 키·서재를 묶는 식별자 역할만 한다 |
| `refresh_tokens` | id, user_id(FK), token_hash, expires_at, created_at | 로그아웃/재발급 시 갱신 |
| `novels` | id(uuid, PK), user_id(FK), title, original_title, cover_url, source_url, site_name, prompt_id(FK, nullable), last_read_chapter_index, last_read_scroll_pos, order_index, created_at, updated_at | 사용자별 서재. `prompt_id`가 NULL이면 "사용자의 기본 프롬프트를 쓴다"는 뜻 |
| `prompts` | id(uuid, PK), user_id(FK), title, system_prompt, translation_note, is_default, created_at, updated_at | `novels`와 분리된 독립 리소스 — 소설과 무관하게 여러 개 만들어 재사용/전환 가능. 사용자당 `is_default=true` 행이 정확히 하나(부분 유니크 인덱스), 제목 고정·내용만 수정 가능. 회원가입 시 자동 시드 |
| `chapters` | id(uuid, PK), novel_id(FK), source_url, title, original_text, translated_text, prev_url, next_url, chapter_index, created_at, updated_at | `(novel_id, source_url)` 유니크 |
| `api_key_settings` | id, user_id(FK, 유니크), model, thinking_budget, updated_at | |
| `api_keys` | id, user_id(FK), encrypted_key, key_order, created_at | 로테이션 순서 = `key_order` |
| `theme_settings` | id, user_id(FK, 유니크), font_family, font_color, bg_color, font_size, font_weight, line_height, text_indent, updated_at | |
| `theme_presets` | id, user_id(FK), name, theme(**JSONB**), created_at | `theme` 컬럼이 `Partial<ThemeSettings>` 자유 형식을 그대로 저장 |

---

## 1. 인증(Auth) API — Core API

### 1.1 개요

일반적인 아이디/비밀번호 로그인을 사용한다(OAuth2는 향후 확장 항목으로 보류, 10장 Open Items 참고). 회원가입은 아이디/비밀번호/비밀번호 확인만 입력받는 별도 절차다.

**회원가입 시퀀스**

1. (선택) 프론트엔드가 입력 중인 아이디에 대해 `GET /api/v1/auth/check-username`으로 실시간 중복 확인.
2. `POST /api/v1/auth/signup`으로 아이디/비밀번호/비밀번호 확인을 전송, 성공 시 로그인과 동일하게 Access Token + Refresh Token(쿠키)이 즉시 발급된다(가입과 동시에 로그인 처리).

**로그인 시퀀스**

1. `POST /api/v1/auth/login`으로 아이디/비밀번호 전송.
2. 성공 시 Access Token을 응답 body로, Refresh Token을 `Set-Cookie`로 받는다.
3. 이후 요청은 `Authorization: Bearer {accessToken}` 헤더 사용, 만료 시 `POST /api/v1/auth/refresh` 로 재발급(재발급 시 Refresh Token도 함께 회전됨).

### 1.2 `GET /api/v1/auth/check-username`

**설명**: 아이디 중복 여부를 조회한다(회원가입 폼의 실시간 중복확인용, 인증 불필요).

**Query Parameter**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| username | String | 확인할 아이디 | ✅ |

**📥 Response**

```json
{
  "status": 200,
  "data": { "username": "hero123", "available": true },
  "message": "조회 성공",
  "error": null
}
```

### 1.3 `POST /api/v1/auth/signup`

**설명**: 아이디/비밀번호로 회원가입한다. 성공 시 로그인과 동일한 형태로 Access/Refresh Token을 즉시 발급한다(가입 = 자동 로그인).

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| username | String | 영문/숫자/밑줄 4~20자 | ✅ |
| password | String | 8~72자 | ✅ |
| passwordConfirm | String | `password`와 일치해야 함 | ✅ |

**📥 Response**

**HTTP Status Code**: `201 Created`

```json
{
  "status": 201,
  "data": {
    "accessToken": "eyJhbGciOi...",
    "accessTokenExpiresIn": 1800,
    "user": { "id": "5e1c...", "username": "hero123", "createdAt": "2026-07-04T09:00:00Z" }
  },
  "message": "회원가입에 성공했습니다.",
  "error": null
}
```

응답 헤더에 `Set-Cookie: refresh_token=...; HttpOnly; SameSite=Lax; Max-Age=1209600` 포함(HTTPS로 들어온 요청이면 `Secure` 속성이 자동으로 붙는다, 0.4 참고).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `DUPLICATE_USERNAME` | 409 | 이미 존재하는 아이디 |
| `PASSWORD_MISMATCH` | 400 | `password`와 `passwordConfirm`이 다름 |
| `VALIDATION_ERROR` | 400 | 아이디/비밀번호 형식이 규칙에 맞지 않음 |

### 1.4 `POST /api/v1/auth/login`

**설명**: 아이디/비밀번호로 로그인한다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| username | String | | ✅ |
| password | String | | ✅ |

**📥 Response**: 1.3과 동일한 형태(`status: 200`, `message: "로그인에 성공했습니다."`), 동일하게 `Set-Cookie`로 Refresh Token 포함.

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `INVALID_CREDENTIALS` | 401 | 아이디가 없거나 비밀번호가 일치하지 않음(탈퇴 계정 포함) |

### 1.5 `POST /api/v1/auth/refresh`

**설명**: 쿠키의 Refresh Token으로 새 Access Token을 발급한다. Body 없음, 쿠키만 사용. **쿠키만으로 인증되는 요청**이라 `X-Requested-With: XMLHttpRequest` 헤더를 반드시 포함해야 한다(CSRF 방어, 아래 참고).

**📤 Request Header**

| 헤더 | 값 | 필수 |
| --- | --- | --- |
| X-Requested-With | `XMLHttpRequest` | ✅ |

**📥 Response**

**HTTP Status Code**: `200 OK`

```json
{
  "status": 200,
  "data": { "accessToken": "eyJhbGciOi...", "accessTokenExpiresIn": 1800 },
  "message": "토큰이 재발급되었습니다.",
  "error": null
}
```

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `CSRF_HEADER_MISSING` | 403 | `X-Requested-With` 헤더가 없거나 값이 다름 |
| `REFRESH_TOKEN_INVALID` | 401 | 쿠키가 없거나, DB에 없거나(로그아웃됨), 만료됨 |

**CSRF 방어 노트**: 이 API는 Bearer 토큰이 아니라 쿠키(브라우저가 자동으로 첨부)만으로 동작하는 유일한 인증 필요 엔드포인트라 CSRF 표적이 될 수 있다. Refresh Token 쿠키의 `SameSite=Lax`가 cross-site POST에는 쿠키 자체를 안 실어 보내므로 1차 방어가 되지만, `X-Requested-With` 커스텀 헤더 요구를 한 겹 더 둔다 — 단순 HTML 폼 기반 CSRF는 커스텀 헤더를 붙일 수 없고, 다른 오리진의 fetch/XHR이 이 헤더를 붙이면 CORS preflight가 발생해 허용되지 않은 오리진의 요청은 브라우저가 막는다. `POST /api/v1/auth/logout`도 동일하게 이 헤더를 요구한다(아래 1.6).

### 1.6 `POST /api/v1/auth/logout`

**설명**: 쿠키로 전달된 Refresh Token을 DB에서 무효화하고 쿠키를 삭제한다. Refresh Token 쿠키 자체가 곧 로그아웃 대상 식별자이므로 별도 `Authorization` 헤더는 요구하지 않는다. 1.5와 동일하게 `X-Requested-With: XMLHttpRequest` 헤더 필수(CSRF 방어).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `CSRF_HEADER_MISSING` | 403 | `X-Requested-With` 헤더가 없거나 값이 다름 |

**📥 Response**: `200 OK`, `data: null`, `message: "로그아웃되었습니다."`

### 1.7 `GET /api/v1/users/me`

**설명**: 로그인된 사용자 정보 조회. 커뮤니티 기능이 없어 닉네임/프로필 이미지 같은 표시용 필드는 응답에 없다 — 계정은 API 키·서재를 묶는 식별자 역할만 한다. (인증 필요)

**📥 Response**

```json
{
  "status": 200,
  "data": {
    "id": "5e1c...",
    "username": "hero123",
    "createdAt": "2026-01-10T09:00:00Z"
  },
  "message": "조회 성공",
  "error": null
}
```

### 1.8 `DELETE /api/v1/users/me`

**설명**: 회원 탈퇴. 사용자 레코드에 `withdrawn_at`을 기록하는 소프트 삭제 처리만 수행한다(인증 필요). `novels`/`chapters`/`api_keys`/`theme_*` 등 소유 데이터의 cascade 정리와 기존 Refresh Token 즉시 무효화는 아직 구현되지 않았다 — 10장 Open Items 참고.

---

## 2. 서재(Library) - 소설(Novel) API — Core API

프론트엔드 `Novel` 타입과 1:1로 매핑된다. 모든 엔드포인트는 인증 필요하며, 본인 소유 소설만 조회/수정 가능(`FORBIDDEN`).

시스템 프롬프트/번역 노트(용어집)는 더 이상 `Novel`이 직접 들고 있지 않다 - 소설과 분리된 독립 리소스인 `prompts`(2.9~2.12 참고)를 `promptId`로 참조만 한다. `promptId`가 `null`이면 사용자의 기본 프롬프트(`prompts.is_default=true`)를 쓴다는 뜻이다. `Novel` 응답에는 참조용으로 `promptId`/`promptTitle`(해석된 제목, `null`이면 "기본 프롬프트")만 담긴다.

### 2.1 `GET /api/v1/novels`

**설명**: 내 서재의 소설 목록을 `order_index` 오름차순으로 조회한다. 목록 조회 시 챕터 본문(`original_text`, `translated_text`)은 포함하지 않고 챕터 개수만 반환해 응답 크기를 줄인다.

**Query Parameter**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| keyword | String | 제목/원제목 부분 검색 | ❌ |

**📥 Response**

```json
{
  "status": 200,
  "data": [
    {
      "id": "n_01",
      "title": "이세계 転生 이야기",
      "originalTitle": "異世界転生物語",
      "coverUrl": "https://...",
      "sourceUrl": "https://ixdzs8.com/read/562760/p601.html",
      "siteName": "ixdzs8.com",
      "chapterCount": 42,
      "lastReadChapterIndex": 12,
      "lastReadChapterTitle": "12화. 각성",
      "order": 0,
      "updatedAt": "2026-07-01T10:00:00Z"
    }
  ],
  "message": "조회 성공",
  "error": null
}
```

### 2.2 `POST /api/v1/novels`

**설명**: URL 또는 붙여넣은 텍스트로 새 소설을 서재에 등록한다. `title`을 비워두면 크롤링 결과에서 감지한 원문 제목을 그대로 사용한다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| sourceUrl | String | 소설(첫/현재 회차) URL | ✅ |
| siteName | String | 사이트 호스트명 (예: `ixdzs8.com`) | ✅ |
| title | String | 미입력 시 원문 제목 자동 감지 | ❌ |
| originalTitle | String | | ❌ |
| coverUrl | String | | ❌ |
| promptId | UUID | 미입력 시 사용자의 기본 프롬프트 사용 | ❌ |

**📥 Response**: `201 Created`, `data`는 생성된 `Novel` 객체 (2.1과 동일 형태 + `chapters: []`).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `DUPLICATE_NOVEL` | 409 | 동일 `sourceUrl`의 소설이 이미 서재에 존재 |
| `VALIDATION_ERROR` | 400 | `sourceUrl`이 URL 형식이 아님 |
| `RESOURCE_NOT_FOUND` | 404 | `promptId`가 본인 소유 프롬프트가 아님 |

### 2.3 `GET /api/v1/novels/{novelId}`

**설명**: 소설 상세 + 전체 챕터 목록(본문 제외, `id/title/sourceUrl/chapterIndex` 등 메타만) 조회.

### 2.4 `PATCH /api/v1/novels/{novelId}`

**설명**: 제목/원제목/표지 등 메타데이터 수정. 프롬프트 변경은 2.9 참고(부분 수정과 성격이 달라 별도 엔드포인트로 분리). (`NovelMetaEditModal`에 대응)

**Request Body**: `title`/`originalTitle`/`coverUrl` 중 변경할 값만 포함 (부분 수정, `null`/미포함은 미변경).

### 2.5 `DELETE /api/v1/novels/{novelId}`

**설명**: 소설과 하위 챕터 전체 삭제 (cascade).

### 2.6 `PATCH /api/v1/novels/reorder`

**설명**: 서재 내 소설 정렬 순서를 일괄 변경한다.

**Request Body**

```json
{ "orderedIds": ["n_03", "n_01", "n_02"] }
```

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| orderedIds | String[] | 원하는 순서대로 나열한 소설 id 배열 (본인 소유 전체와 개수 일치해야 함) | ✅ |

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `VALIDATION_ERROR` | 400 | `orderedIds`가 본인 소유 novel id 집합과 일치하지 않음 |

### 2.7 `PATCH /api/v1/novels/{novelId}/last-read`

**설명**: 자동 이어보기용 마지막 읽은 위치 저장. 뷰어에서 스크롤/챕터 변경 시 짧은 주기로 호출됨 (디바운스는 프론트 책임).

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| lastReadChapterIndex | Integer | | ✅ |
| lastReadScrollPos | Number | | ❌ |

### 2.8 `GET /api/v1/novels/{novelId}/export`

**설명**: 번역 완료된 챕터를 순서대로 이어 붙여 `txt` 파일로 다운로드한다.

**Query Parameter**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| lang | String | `translated`(기본) \| `original` \| `both` | ❌ |

**📥 Response**: `200 OK`, `Content-Type: text/plain; charset=utf-8`, `Content-Disposition: attachment; filename="{title}.txt"` — 이 엔드포인트만 예외적으로 JSON 봉투를 쓰지 않고 파일 스트림을 그대로 반환한다.

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `NO_TRANSLATED_CHAPTERS` | 400 | 번역된 챕터가 하나도 없음 |

### 2.9 `PATCH /api/v1/novels/{novelId}/prompt`

**설명**: 이 소설에 연결할 프롬프트를 선택/해제한다. 2.4의 일반 메타데이터 수정과 분리한 이유: `promptId: null`이 "기본 프롬프트로 되돌린다"는 유효한 값이라 부분 수정(필드 미포함=미변경) 방식과 의미가 충돌하기 때문 - 이 엔드포인트는 항상 `promptId`를 그대로 반영한다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| promptId | UUID \| null | `null`이면 기본 프롬프트 사용으로 되돌림 | ✅ |

**📥 Response**: `200 OK`, `data`는 갱신된 `Novel` 상세 객체(2.3과 동일 형태).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `RESOURCE_NOT_FOUND` | 404 | 소설 또는 `promptId`가 본인 소유가 아님 |

### 2.10 `GET /api/v1/prompts`

**설명**: 내 프롬프트 목록 조회(생성일 오름차순, 기본 프롬프트 포함).

**📥 Response**

```json
{
  "status": 200,
  "data": [
    {
      "id": "p_00",
      "title": "기본 프롬프트",
      "systemPrompt": "...",
      "translationNote": null,
      "isDefault": true,
      "createdAt": "2026-01-01T00:00:00Z",
      "updatedAt": "2026-07-01T10:00:00Z"
    }
  ],
  "message": "조회 성공",
  "error": null
}
```

### 2.11 `POST /api/v1/prompts`

**설명**: 새 프롬프트를 만든다(`isDefault`는 항상 `false`로 생성됨 - 기본 프롬프트는 회원가입 시 자동 생성되는 한 개뿐).

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| title | String | 같은 사용자 내에서 유일해야 함 | ✅ |
| systemPrompt | String | | ❌ |
| translationNote | String | | ❌ |

**📥 Response**: `201 Created`, `data`는 생성된 프롬프트 객체(2.10과 동일 형태).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `DUPLICATE_PROMPT_TITLE` | 409 | 같은 사용자 내에 동일 제목의 프롬프트가 이미 존재 |

### 2.12 `PATCH /api/v1/prompts/{promptId}` / `DELETE /api/v1/prompts/{promptId}`

**설명**: 프롬프트 내용 수정/삭제. **기본 프롬프트(`isDefault=true`)는 `title` 변경 요청이 와도 조용히 무시되고(내용은 수정 가능), 삭제는 거부된다.** 삭제된 프롬프트를 참조하던 소설은 `prompt_id`가 자동으로 `NULL`(기본 프롬프트 사용)로 복귀한다(`ON DELETE SET NULL`).

**Request Body (PATCH)**: `title`/`systemPrompt`/`translationNote` 중 변경할 값만 포함.

**📥 Response**: PATCH는 `200 OK` + 갱신된 프롬프트 객체, DELETE는 `200 OK` + `data: null`.

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `RESOURCE_NOT_FOUND` | 404 | 본인 소유 프롬프트가 아님 |
| `DUPLICATE_PROMPT_TITLE` | 409 | (PATCH) 변경하려는 제목이 이미 다른 프롬프트에 사용 중 |
| `CANNOT_DELETE_DEFAULT_PROMPT` | 400 | (DELETE) 대상이 기본 프롬프트임 |

---

## 3. 챕터(Chapter) API — Core API

프론트엔드 `Chapter` 타입과 매핑. 크롤링/번역의 실제 계산은 AI API가 수행하지만, 프론트가 직접 호출하는 창구는 항상 Core API다(6장/7장). 이 3장은 그 결과의 **저장/조회** 엔드포인트다.

### 3.1 `GET /api/v1/novels/{novelId}/chapters/{chapterId}`

**설명**: 챕터 원문/번역문 조회 (뷰어 진입 시 호출).

**📥 Response**

```json
{
  "status": 200,
  "data": {
    "id": "c_012",
    "novelId": "n_01",
    "title": "12화. 각성",
    "sourceUrl": "https://ixdzs8.com/read/562760/p612.html",
    "originalText": "……",
    "translatedText": "……",
    "prevUrl": "https://ixdzs8.com/read/562760/p611.html",
    "nextUrl": "https://ixdzs8.com/read/562760/p613.html",
    "chapterIndex": 12
  },
  "message": "조회 성공",
  "error": null
}
```

### 3.2 `POST /api/v1/novels/{novelId}/chapters`

**설명**: 6장에서 크롤링한(또는 사용자가 직접 붙여넣은) 원문 결과를 새 챕터로 저장한다 (원문만 먼저 저장, 번역문은 7장 번역 완료 후 자동 반영). 이미 같은 `sourceUrl`의 챕터가 있으면 갱신 없이 기존 챕터를 그대로 반환한다(캐시 히트).

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| sourceUrl | String | | ✅ |
| title | String | | ✅ |
| originalText | String | | ✅ |
| prevUrl | String | | ❌ |
| nextUrl | String | | ❌ |

**📥 Response**: `201 Created` (신규) 또는 `200 OK` (기존 캐시 히트), `data`는 3.1과 동일 형태(`translatedText`는 신규 시 `""`).

### 3.3 `PATCH /api/v1/novels/{novelId}/chapters/{chapterId}`

**설명**: 번역문을 수동으로 덮어쓴다. 7장의 스트리밍 번역이 끝나면(`done` 이벤트) Core API가 이미 자동으로 저장하므로, 이 엔드포인트는 사용자가 번역 결과를 직접 수정하거나 재번역 이전 상태로 되돌리는 등 **수동 편집 용도**로만 쓰인다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| translatedText | String | | ✅ |

### 3.4 `DELETE /api/v1/novels/{novelId}/chapters/{chapterId}`

**설명**: 챕터 삭제 (재번역을 위해 캐시를 지우는 용도).

---

## 4. 설정 - API 키 API — Core API

### 4.1 `GET /api/v1/settings/api`

**설명**: 저장된 Gemini API 키 설정을 조회한다. 원문 키는 절대 반환하지 않고 마스킹된 값만 내려준다.

**📥 Response**

```json
{
  "status": 200,
  "data": {
    "model": "gemini-4-hydrogen",
    "thinkingBudget": null,
    "customModels": [],
    "apiKeys": [
      { "id": "k_1", "masked": "AIza********f92k", "order": 0 },
      { "id": "k_2", "masked": "AIza********a10x", "order": 1 }
    ],
    "provider": "gemini",
    "openaiKey": null,
    "claudeKey": null
  },
  "message": "조회 성공",
  "error": null
}
```

### 4.2 `PUT /api/v1/settings/api`

**설명**: 모델 설정을 저장하고, `apiKeys`가 함께 오면 키 목록(로테이션 순서 포함)도 전체 교체한다. 키는 서버에서 AES-256-GCM으로 암호화되어 `api_keys.encrypted_key`에 저장된다. `apiKeys`를 생략하면 키 목록은 건드리지 않고 `model`/`thinkingBudget`만 갱신한다 — `GET`이 마스킹된 값만 돌려주기 때문에 프론트가 기존 키를 다시 입력하지 않고는 전체 교체를 할 수 없어서다(키 하나만 추가하려면 4.4 참고).

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| apiKeys | String[] | 줄 단위로 입력된 키 목록, 배열 순서 = 로테이션 순서. 생략 시 기존 키 유지 | ❌ |
| model | String | 예: `gemini-4-hydrogen`, `gemini-4-carbon` | ✅ |
| thinkingBudget | Integer | | ❌ |
| modelOrder | String[] | Gemini 자동 모드에서 시도할 모델 목록(순서대로). 생략 시 기존 목록 유지, 빈 배열이면 기본 목록으로 초기화 | ❌ |

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `INVALID_API_KEY_FORMAT` | 400 | 키에 ASCII 출력 가능 문자(`\x21`-`\x7E`) 이외 문자가 포함됨 |
| `INVALID_MODEL_ORDER` | 400 | `modelOrder`에 중복되거나 형식이 잘못된 모델 ID가 있음 |

### 4.3 `DELETE /api/v1/settings/api/keys/{keyId}`

**설명**: 개별 키 하나만 삭제 (전체 교체 없이).

### 4.4 `POST /api/v1/settings/api/keys`

**설명**: 키 하나만 기존 목록 끝에 추가한다(`key_order`는 현재 개수). `GET`이 마스킹된 값만 돌려주기 때문에 기존 키를 다시 입력하지 않고는 4.2(PUT, 전체 교체)로 "키 하나만 추가"를 할 수 없다 — 프론트의 "새 키 추가" 입력은 이 엔드포인트를 쓴다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| apiKey | String | 추가할 키 1개 | ✅ |

**📥 Response**: `201 Created`, `data`는 4.1과 동일한 형태(갱신된 전체 키 목록).

**🔥 ERROR**: 4.2와 동일(`INVALID_API_KEY_FORMAT`).

### 4.5 `POST /api/v1/settings/api/keys/bulk`

**설명**: 여러 키를 한 번에 붙여넣기(줄바꿈 구분)로 등록할 때 쓰는 벌크 추가 엔드포인트. 4.4를 키 개수만큼 반복 호출하는 대신 한 번의 요청으로 처리하고, 입력된 배열 순서 그대로 `key_order`를 이어붙인다(`nextOrder = 현재 키 개수`, 이후 순차 증가) — 여러 번의 왕복이나 병렬 호출로 인한 순서 꼬임을 피하기 위함.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| apiKeys | String[] | 추가할 키 목록, 배열 순서 = 로테이션 순서로 이어붙임 | ✅ (최소 1개) |

**📥 Response**: `201 Created`, `data`는 4.1과 동일한 형태(갱신된 전체 키 목록).

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `INVALID_API_KEY_FORMAT` | 400 | 키 중 하나라도 ASCII 출력 가능 문자 이외 문자가 포함됨 |
| `VALIDATION_ERROR` | 400 | `apiKeys`가 비어 있거나 빈 문자열을 포함 |

### 4.6 `PUT /api/v1/settings/api/models/{modelId}`

현재 계정의 직접 선택 목록에 모델 ID를 추가한다. 같은 ID를 다시 보내도 한 번만 등록된다. 모델 ID는 영문 또는 숫자로 시작하고 영문, 숫자, 점, 밑줄, 하이픈을 최대 100자까지 허용한다. 형식이 잘못되면 `INVALID_MODEL_ID`(400)를 반환한다.

### 4.7 `DELETE /api/v1/settings/api/models/{modelId}`

현재 계정이 추가한 모델을 삭제한다. 삭제한 모델을 사용 중이면 `model`을 `null`로 설정하여 자동 모드로 전환한다. 두 모델 관리 API는 4.1과 같은 응답을 반환한다.

### 4.8 `PUT /api/v1/settings/api/provider/{provider}`

번역 프로바이더를 `gemini`, `openai` 또는 `claude`로 바꾼다. 프로바이더가 실제로 바뀌면 이전 프로바이더의 모델 ID가 남지 않도록 `model`을 `null`(자동/기본 모델)로 되돌린다. 그 외 값이면 `INVALID_PROVIDER`(400). 4.1과 같은 응답을 반환한다.

- `gemini`: `api_keys`의 키를 로테이션하며, `model`이 비어 있으면 `modelOrder` 순서대로 시도한다.
- `openai`: 아래 4.9의 키 하나만 쓰고, `model`이 비어 있으면 `gpt-6-luna`를 쓴다.
- `claude`: 아래 4.9의 키 하나만 쓰고, `model`이 비어 있으면 `claude-sonnet-5-6`을 쓴다.

### 4.9 `PUT /api/v1/settings/api/{openai|claude}-key`

Body `{ "apiKey": "sk-..." }`로 OpenAI(`/openai-key`) 또는 Claude(`/claude-key`) 키를 저장(교체)한다. Gemini 키와 같은 방식으로 암호화해 `api_key_settings.openai_key`/`claude_key`에 저장하며, 응답의 `openaiKey`/`claudeKey`에는 마스킹된 값만 내려준다. 형식 오류는 `INVALID_API_KEY_FORMAT`(400).

### 4.10 `DELETE /api/v1/settings/api/{openai|claude}-key`

저장된 OpenAI/Claude 키를 삭제한다. 4.1과 같은 응답을 반환한다.

### 4.11 `GET /api/v1/settings/api/provider/{gemini|openai|claude}/models`

저장된 키로 쓸 수 있는 텍스트 모델 목록을 반환한다(`data`: `[{ "id": "claude-sonnet-5-6", "name": "Claude Sonnet 5.6" }]`). AI API의 `POST /internal/models`(Body `{ "provider": "claude", "apiKeys": ["..."] }`)에 위임하며, 키가 여러 개면 순서대로 시도한다. 키가 없으면 `NO_API_KEY`(400), 조회가 실패하면(잘못된 키 포함) `UPSTREAM_ERROR`(502).

---

## 5. 설정 - 테마 API — Core API

### 5.1 `GET /api/v1/settings/theme`

**설명**: 현재 사용자의 테마 설정 조회. 저장된 값이 없으면 기본값(`defaults.ts`의 `defaultTheme`)을 반환한다.

### 5.2 `PUT /api/v1/settings/theme`

**Request Body**: 프론트엔드 `ThemeSettings` 타입과 동일 (`fontFamily`, `fontColor`, `bgColor`, `fontSize`, `fontWeight`, `lineHeight`, `textIndent`).

### 5.3 `GET /api/v1/settings/theme/presets`

**설명**: 사용자가 저장한 커스텀 테마 프리셋 목록 조회.

**📥 Response**

```json
{
  "status": 200,
  "data": [
    { "name": "미디엄 그린", "theme": { "bgColor": "#eef3ec", "fontColor": "#1f2a1f" } }
  ],
  "message": "조회 성공",
  "error": null
}
```

`theme` 필드는 `theme_presets.theme`(JSONB) 컬럼 값을 그대로 반환한다 — 프리셋마다 저장하는 속성 개수가 달라도(`Partial<ThemeSettings>`) 스키마 변경 없이 저장 가능한 것이 JSONB를 쓰는 이유다.

### 5.4 `POST /api/v1/settings/theme/presets`

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| name | String | 프리셋 이름 (사용자별 유니크) | ✅ |
| theme | Object | `Partial<ThemeSettings>` | ✅ |

### 5.5 `DELETE /api/v1/settings/theme/presets/{name}`

---

## 6. 크롤링(Crawl) API — Core API (내부적으로 AI API 위임)

### 6.1 `POST /api/v1/crawl`

**설명**: 소설 사이트 URL을 받아 광고/스크립트를 제거한 본문과 제목, 이전/다음 화 URL을 반환한다. 69shuba.com·twkan.com은 Cloudflare 챌린지로 프론트엔드 `fetch` 직접 호출이 막혀 있어 반드시 서버를 경유해야 한다. 프론트는 이 Core API 엔드포인트만 호출하며, Core API가 내부망에서 AI API의 `POST /internal/crawl`(9.1)을 대신 호출해 결과를 그대로 감싸서 돌려준다. (인증 필요, `Authorization: Bearer`)

**지원 사이트**: `ixdzs8.com`, `m.xsw.tw`, `69shuba.com`(`www.69shuba.com` 포함), `twkan.com`

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| url | String | 회차 URL | ✅ |

**📥 Response**

```json
{
  "status": 200,
  "data": {
    "title": "12화. 각성",
    "bookTitle": "이세계 転生 이야기",
    "content": "……원문 본문……",
    "prevUrl": "https://ixdzs8.com/read/562760/p611.html",
    "nextUrl": "https://ixdzs8.com/read/562760/p613.html",
    "siteName": "ixdzs8.com"
  },
  "message": "크롤링 성공",
  "error": null
}
```

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `UNSUPPORTED_SITE` | 400 | 등록된 파서가 없는 호스트 |
| `INVALID_URL` | 400 | URL 형식이 아니거나 http/https가 아님 |
| `CRAWL_TARGET_ERROR` | 502 | 대상 사이트가 4xx/5xx를 반환 (Cloudflare 차단 포함) |
| `PARSE_FAILED` | 502 | 응답은 받았지만 파서가 본문/제목을 추출하지 못함 (사이트 마크업 변경 추정) |
| `AI_API_UNAVAILABLE` | 503 | Core API가 AI API 내부 호출(9.1)에 실패 (네트워크/타임아웃) |

**추가 참고사항**

- 이 API는 6.2가 내부적으로 호출한다. 프론트가 직접 호출할 일은 거의 없다(이전/다음 챕터 이동처럼 novelId를 이미 아는 경우는 3.2를 직접 쓴다).

### 6.2 `POST /api/v1/read`

**설명**: 메인 입력창(URL 또는 붙여넣은 텍스트)의 실제 진입점. "먼저 2.2로 서재에 소설을 등록하고 그 다음 3.2로 챕터를 등록"하는 2단계를 사용자가 직접 거치지 않도록, 소설/챕터 조회부터 필요 시 크롤링 및 서재 자동 생성까지 한 번에 처리한다. **기본 동작은 캐시 우선**이다 — 이미 저장된 챕터면 크롤링도 번역도 다시 하지 않고 DB에 있는 그대로 돌려준다. 번역 스트림(7.1) 호출 여부는 프론트가 응답의 `translatedText`를 보고 판단한다: 비어 있으면(최초 진입이거나 이전 시도가 중간에 끊겨 저장 전에 실패한 경우) 7.1을 호출해 번역하고, 값이 있으면 그대로 화면에 표시하고 7.1을 호출하지 않는다. 사용자가 명시적으로 "다시 번역" 버튼을 눌렀을 때만 `forceRecrawl=true`로 이 API를 다시 호출한다 — 이 경우에만 원문을 재크롤링하고, 이어서 프론트가 무조건 7.1을 호출해 재번역한다. (인증 필요, `Authorization: Bearer`)

**Request Body**: `sourceUrl`(URL 입력 시) 또는 `pastedText`(붙여넣기 시) 중 정확히 하나만 채운다.

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| sourceUrl | String | 회차 URL. `pastedText`와 동시 사용 불가 | ❌ |
| pastedText | String | 직접 붙여넣은 원문. `sourceUrl`과 동시 사용 불가 | ❌ |
| forceRecrawl | Boolean | "다시 번역" 버튼으로 명시적 재요청 시 `true`. 기본 `false` | ❌ |

**동작**

- `sourceUrl`이 주어진 경우:
  1. 로그인 사용자의 챕터 중 동일 `sourceUrl`을 가진 챕터가 이미 있고 `forceRecrawl`이 아니면, 그 챕터를 그대로 반환한다(캐시 히트 — 크롤링도 번역도 하지 않음).
  2. 챕터가 없거나(최초 진입) `forceRecrawl=true`이면 9.1 크롤링을 호출해 `title`/`content`/`prevUrl`/`nextUrl`/`siteName`을 새로 얻는다.
     - 챕터가 없던 경우: 크롤링 `title`로 새 `Novel`을 자동 생성(`sourceUrl`=요청 URL, `siteName`=크롤링 결과)하고, 그 아래 새 `Chapter`(원문만, `translatedText` 빈 문자열)를 생성한다.
     - `forceRecrawl=true`로 기존 챕터가 있던 경우: 새 `Novel`을 만들지 않고 기존 `Chapter`의 `original_text`/`prevUrl`/`nextUrl`만 갱신한다(`translatedText`는 그대로 둔다 — 어차피 프론트가 이어서 7.1을 호출해 덮어쓴다).
- `pastedText`가 주어진 경우: 항상 새 `Novel`(`title`="새 도서", `sourceUrl`=`pasted:{uuid}`, `siteName`="pasted")과 그 아래 `pastedText`를 원문으로 하는 새 `Chapter`를 생성한다. 붙여넣기는 매번 새 항목으로 취급한다(내용이 같아도 재사용 판단 안 함, `forceRecrawl` 의미 없음).

**📥 Response**

```json
{
  "status": 200,
  "data": { "novelId": "n_01", "chapterId": "c_012", "translatedText": "" },
  "message": "조회/등록 성공",
  "error": null
}
```

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `VALIDATION_ERROR` | 400 | `sourceUrl`/`pastedText`가 둘 다 비었거나 둘 다 채워짐 |
| `UNSUPPORTED_SITE` / `CRAWL_TARGET_ERROR` / `PARSE_FAILED` / `AI_API_UNAVAILABLE` | 6.1과 동일 | `sourceUrl` 크롤링 과정에서 발생 |

---

## 7. 번역(Translate) API — Core API (내부적으로 AI API 위임)

### 7.1 `POST /api/v1/novels/{novelId}/chapters/{chapterId}/translate/stream`

**설명**: 이미 저장된 챕터의 원문(`chapters.original_text`)을 번역한다. Body 없이 path의 `novelId`/`chapterId`만으로 동작한다.

동작 순서:
1. Core API가 자기 DB에서 해당 챕터의 `original_text`, 소설이 참조하는 `prompts` 행(없으면 사용자의 기본 프롬프트, 시스템 프롬프트/번역 노트), 로그인 사용자의 `api_keys`(복호화)·`model`·`thinking_budget`을 모두 조회한다.
2. 조회한 값을 그대로 body에 담아 AI API의 `POST /internal/translate/stream`(9.2)을 호출한다.
3. AI API가 돌려주는 SSE 이벤트(`start`/`title`/`line`/`progress`/`done`/`error`)를 프론트에 그대로 릴레이(relay)한다.
4. `done` 이벤트를 받으면 Core API가 즉시 `chapters.translated_text`를 갱신해 저장한다 (프론트가 3.3을 별도로 호출할 필요 없음). `title` 이벤트는 받는 즉시 `chapters.translated_title`에 저장하고, 이후 챕터/서재 응답의 `title`은 번역 제목이 있으면 그 값을 내보낸다(원문 제목 `chapters.title`은 그대로 보존, TXT 내보내기의 `original` 모드만 원문 제목 사용).

이 흐름 덕분에 AI API는 DB나 사용자 인증을 전혀 몰라도 되는 순수 계산 서비스로 남는다. 이 요청 자체는 인증 필요(`Authorization: Bearer`).

**📥 Response**: `Content-Type: text/event-stream`. 이벤트 타입별 `data`는 JSON (AI API가 보낸 이벤트를 그대로 전달).

| event | data 예시 | 설명 |
| --- | --- | --- |
| `start` | `{ "totalLines": 84 }` | 원문을 줄 단위로 나눈 총 라인 수 (진행률 계산 기준) |
| `title` | `{ "text": "제624장 돌파" }` | 번역된 챕터 제목. 요청에 `title`이 있을 때 본문보다 먼저 한 번 온다(없을 수도 있음). `line`의 `index`/진행률에 포함되지 않는다 |
| `line` | `{ "index": 0, "text": "그날 하늘은 유난히 붉었다." }` | 번역된 한 줄. 도착 즉시 화면에 줄 단위로 표시 |
| `progress` | `{ "percent": 42 }` | 원형 로딩 인디케이터용 진행률(0~100). `receivedLines / totalLines` 기준, 완료 전까지 최대 95%로 캡핑 |
| `done` | `{ "translatedText": "……전체 번역문……" }` | 스트림 종료. Core API에 저장(3.3)은 이 이벤트 수신 후 프론트가 수행 |
| `error` | `{ "code": "INVALID_API_KEY", "message": "API 키가 올바르지 않습니다. 설정 화면에서 API 키를 다시 확인해주세요." }` | 스트림 도중 실패 |

**🔥 ERROR (스트림 시작 전 즉시 실패하는 경우, 일반 JSON 응답)**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `NO_API_KEY` | 400 | 사용자가 등록한 API 키가 하나도 없음 (Core API가 AI API 호출 전에 자체 확인) |
| `INVALID_API_KEY` | 502 | 모든 로테이션 키가 401/403 반환 |
| `QUOTA_EXCEEDED` | 502 | 모든 로테이션 키가 429(사용량 한도) 반환 |
| `UPSTREAM_ERROR` | 502 | Gemini 서버 5xx |
| `AI_API_UNAVAILABLE` | 503 | Core API가 AI API 내부 호출(9.2)에 실패 (네트워크/타임아웃) |

**타임아웃**: 번역 스트림은 긴 챕터일수록 정상적으로 몇 분씩 걸릴 수 있어 전체 응답 시간에는 상한을 두지 않는다. 대신 Core API가 "마지막으로 SSE 이벤트를 받은 이후 경과 시간"을 감시하다가 유휴(idle) 300초를 넘기면 AI API와의 연결을 강제로 끊고 `error` 이벤트(`{ "code": "TRANSLATE_TIMEOUT", "message": "번역 응답이 지연되어 중단되었습니다. 잠시 후 다시 시도해주세요." }`)로 스트림을 마무리한다(`TranslateService.IDLE_TIMEOUT`). 본문이 아주 길면 Gemini가 첫 줄을 스트리밍하기 전까지 하트비트 없이 "생각"만 하는 구간이 몇 분씩 걸릴 수 있어 넉넉하게 잡은 값이다(`docs/troubleshooting/18` 참고). Core API → AI API 커넥션 연결 자체의 타임아웃은 10초로 고정돼 있다. 크롤링(6.1/9.1) 릴레이는 read 타임아웃 180초를 쓰는데(`HttpCrawlClient.READ_TIMEOUT`), AI API의 크롤링 재시도 로직(최대 5회 요청 x 20초 + 403 백오프)이 끝나기 전에 Core API가 먼저 끊어버리지 않도록 그보다 넉넉하게 잡혀 있다. 이 값들은 애플리케이션 내부 튜닝값이라 코드에 고정돼 있고 배포 시 환경변수로 바꿀 수 없다.

키 로테이션 정책, `{{memo}}` 치환 등 실제 번역 동작의 세부 사항은 9.2(AI API가 수행하는 실제 처리)에 정리되어 있다.

---

## 8. 인증/인가 요약

| 구분 | 대상 API |
| --- | --- |
| 인증 불필요 | `GET /api/v1/auth/check-username`, `POST /api/v1/auth/signup`, `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh`(쿠키 사용), `POST /api/v1/auth/logout`(쿠키 사용) |
| 인증 필요(Bearer) | 그 외 Core API 전체 (1.7~7장) |
| 내부 전용(`X-Internal-Token`, Core API만 호출 가능) | AI API 전체 (9장) — 프론트에서 직접 호출 불가 |

---

## 9. 내부 전용 API — AI API (Core API 전용 호출)

이 장의 엔드포인트는 모두 **AI API(FastAPI)가 제공**하며, 외부(프론트엔드)에서는 절대 호출할 수 없다. 사설 네트워크(Docker 내부망 등)에서만 접근 가능하고, 모든 요청에 `X-Internal-Token`(고정 서비스 시크릿) 헤더가 필요하다. AI API는 이 토큰이 일치하는지만 확인할 뿐 JWT를 검증하거나 DB를 조회하지 않는다 — 필요한 데이터는 항상 Core API가 요청 body에 담아 보낸다.

### 9.1 `POST /internal/crawl`

**설명**: 6.1이 위임하는 실제 크롤링/파싱 수행. Core API의 6.1과 요청/응답 형태가 동일하다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| url | String | 회차 URL | ✅ |

**📥 Response**

```json
{
  "status": 200,
  "data": {
    "title": "12화. 각성",
    "bookTitle": "이세계 転生 이야기",
    "content": "……원문 본문……",
    "prevUrl": "https://ixdzs8.com/read/562760/p611.html",
    "nextUrl": "https://ixdzs8.com/read/562760/p613.html",
    "siteName": "ixdzs8.com"
  },
  "message": "크롤링 성공",
  "error": null
}
```

**🔥 ERROR**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `INTERNAL_UNAUTHORIZED` | 401 | `X-Internal-Token` 누락/불일치 |
| `UNSUPPORTED_SITE` | 400 | 등록된 파서가 없는 호스트 |
| `CRAWL_TARGET_ERROR` | 502 | 대상 사이트가 4xx/5xx 반환 |
| `PARSE_FAILED` | 502 | 파서가 본문/제목을 추출하지 못함 |

### 9.2 `POST /internal/translate/stream`

**설명**: 7.1이 위임하는 실제 Gemini 스트리밍 번역 수행. 사용자 컨텍스트를 Core API가 모두 body로 넘겨주므로, AI API는 이 값만으로 Gemini를 호출한다.

**Request Body**

| 필드명 | 타입 | 설명 | 필수 |
| --- | --- | --- | --- |
| provider | String | `gemini`(기본), `openai` 또는 `claude`. `openai`면 Responses API를 `reasoning.effort=none`으로(거부하는 모델은 `low`, 그다음 생략으로 재시도), `claude`면 Messages API를 생각을 최소로(Sonnet 5.6은 끌 수 없어 `effort: "low"`, Sonnet 5.5는 `between_tools`, 둘 다 안전 거절 시 서버 측 폴백 `fallbacks: "default"`) 호출한다 | ❌ |
| apiKeys | String[] | 복호화된 API 키 목록, 배열 순서 = 로테이션 순서 | ✅ |
| model | String | | ✅ |
| thinkingBudget | Integer | | ❌ |
| systemPrompt | String | `{{memo}}` 치환 전 원본 템플릿 | ✅ |
| translationNote | String | `{{memo}}`에 들어갈 값 | ❌ |
| originalText | String | 번역할 원문 | ✅ |
| title | String | 챕터 원문 제목. 있으면 원문 첫 줄에 붙여 본문 맥락과 함께 번역하고, 돌아온 첫 줄을 `title` 이벤트로 떼어낸다(본문 첫 줄이 이미 제목이면 붙이지 않고 그 줄을 본문에도 남긴다). Core API는 붙여넣기 챕터엔 보내지 않는다 | ❌ |

**📥 Response**: `Content-Type: text/event-stream`

| event | data 예시 | 설명 |
| --- | --- | --- |
| `start` | `{ "totalLines": 84 }` | 원문을 줄 단위로 나눈 총 라인 수 (진행률 계산 기준) |
| `title` | `{ "text": "제624장 돌파" }` | 번역된 챕터 제목. 요청에 `title`이 있을 때 본문보다 먼저 한 번 온다(없을 수도 있음). `line`의 `index`/진행률에 포함되지 않는다 |
| `line` | `{ "index": 0, "text": "그날 하늘은 유난히 붉었다." }` | 번역된 한 줄 |
| `progress` | `{ "percent": 42 }` | 진행률(0~100). `receivedLines / totalLines` 기준, 완료 전까지 최대 95%로 캡핑 |
| `done` | `{ "translatedText": "……전체 번역문……" }` | 스트림 종료 |
| `error` | `{ "code": "INVALID_API_KEY", "message": "API 키가 올바르지 않습니다. 설정 화면에서 API 키를 다시 확인해주세요." }` | 스트림 도중 실패 |

**🔥 ERROR (스트림 시작 전 즉시 실패, 일반 JSON 응답)**

| 에러 코드 | HTTP 상태 | 발생 조건 |
| --- | --- | --- |
| `INTERNAL_UNAUTHORIZED` | 401 | `X-Internal-Token` 누락/불일치 |
| `INVALID_API_KEY` | 502 | 모든 로테이션 키가 401/403 반환 |
| `QUOTA_EXCEEDED` | 502 | 모든 로테이션 키가 429 반환 |
| `UPSTREAM_ERROR` | 502 | Gemini 서버 5xx |

**추가 참고사항**

- 키 로테이션 정책: 매 요청마다 시작 키를 무작위로 선택 후 순차 폴백(기존 `geminiClient.ts`의 `translateStream` 로직을 그대로 이전). 인증/한도 에러(401/403/429)일 때만 다음 키로 넘어가고, 그 외 에러는 즉시 `error` 이벤트로 종료.
- `{{memo}}` 플레이스홀더가 포함된 시스템 프롬프트는 AI API가 `translationNote`로 치환한 뒤 Gemini에 전달한다 (`resolveSystemPrompt` 로직 이전).
- 원문 베끼기 판정: 응답 본문이 200자(장 제목 `第…章` 줄 제외) 모인 뒤에 한 번 판정하고, 그 전에 스트림이 끝나면 남은 줄로 판정한다. 판정으로 버린 응답은 앞 100자를 로그(`head=`)에 남긴다.
- 첫 텍스트 대기 제한: 30초 안에 첫 텍스트가 오지 않으면 그 키를 포기하고 다음 키로 넘어간다(`FIRST_TEXT_TIMEOUT_SECONDS`). Gemini thinking이 medium/high면 생각만 몇 분 걸릴 수 있어 제한하지 않고, OpenAI는 넘길 키가 하나뿐이라 제한하지 않는다(Core API 유휴 타임아웃 5분 적용).

---

## 10. 다음 단계 (Open Items)

- [x] Spring Boot 프로젝트 초기화 (Spring Security, Spring Data JPA, Flyway 마이그레이션)
- [x] FastAPI 프로젝트 초기화 (기존 `src/crawl/parser/*.ts` 파서 로직을 Python(BeautifulSoup 등)으로 이식)
- [x] 아이디/비밀번호 회원가입·로그인(JWT) 구현
- [ ] OAuth2(Google/GitHub) 로그인 — 향후 확장 항목으로 보류. 붙일 경우 `users` 테이블에 `oauth_provider`/`oauth_id` 재도입 검토 필요(현재는 `username`/`password_hash`만 존재)
- [ ] 회원 탈퇴(`DELETE /api/v1/users/me`) 시 소유 데이터(`novels`/`chapters`/`api_keys`/`theme_*`) cascade 정리 및 기존 Refresh Token 즉시 무효화 — 현재는 소프트 삭제(`withdrawn_at`)만 수행
- [ ] `api_keys` 암호화 키 관리 방식 결정 (환경변수 vs KMS)
- [ ] `X-Internal-Token` 서비스 시크릿 발급/배포 방식 결정 (환경변수 공유, Docker Compose 내부망 분리 등)
- [ ] 프론트엔드 IndexedDB(`db.ts`, `novelsRepo.ts`, `settingsRepo.ts`) 코드를 위 API 호출로 교체, 오프라인 캐시 레이어로 재설계
