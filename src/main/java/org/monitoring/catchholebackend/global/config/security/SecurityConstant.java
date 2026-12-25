package org.monitoring.catchholebackend.global.config.security;

import java.util.Arrays;
import java.util.stream.Stream;

public final class SecurityConstant {

    private SecurityConstant() {
    }

    public static final String REFRESH_TOKEN_COOKIE_PATH = "/api/v1/auth";
    public static final String INTERNAL_API_KEY_HEADER = "X-Internal-Api-Key";
    public static final String WORKER_LEASE_TOKEN_HEADER = "X-Worker-Lease-Token";

    public static final String[] INTERNAL_URLS = {
            "/api/internal/**"
    };

    // 도메인별 공개 경로 (인증 불필요)
    // 도메인 추가 시 카테고리 주석과 함께 여기에 등록한다.
    public static final String[] PUBLIC_AUTH_URLS = {
            "/api/v1/auth/signup",
            "/api/v1/auth/signup-policy",
            "/api/v1/auth/email-verifications",
            "/api/v1/auth/email-verifications/**",
            "/api/v1/auth/phone-verifications",
            "/api/v1/auth/phone-verifications/**",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh",
            "/api/v1/auth/logout"
    };

    public static final String[] PUBLIC_LEGAL_DOCUMENT_URLS = {
            "/api/v1/legal-documents/**",
            "/api/v1/payment-reviews/terms"
    };

    // 공용 도감 파일만 공개한다. 도감 검색과 작품의 이미지 변경은 인증을 유지한다.
    public static final String[] PUBLIC_WORLD_IMAGE_URLS = {
            "/api/v1/world-image-assets/*.webp"
    };

    // Swagger UI 관련 공개 경로
    public static final String[] SWAGGER_URLS = {
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html"
    };

    // 애플리케이션 인증이 불필요한 경로. 운영 메트릭은 별도 관리 포트와 보안 그룹으로 제한한다.
    public static final String[] ACTUATOR_URLS = {
            "/healthz",
            "/actuator/health",
            "/actuator/prometheus"
    };

    // ROLE_ADMIN 권한 필요 경로
    public static final String[] ADMIN_URLS = {
            "/api/v1/admin/ai-token-extension-requests/**",
            "/api/v1/admin/world-images/**"
    };

    // 모든 공개 URL 통합 (SecurityConfig에서 permitAll에 사용)
    public static final String[] PUBLIC_URLS = Stream.of(
                    PUBLIC_AUTH_URLS,
                    PUBLIC_LEGAL_DOCUMENT_URLS,
                    PUBLIC_WORLD_IMAGE_URLS,
                    SWAGGER_URLS,
                    ACTUATOR_URLS
            )
            .flatMap(Arrays::stream)
            .toArray(String[]::new);
}
