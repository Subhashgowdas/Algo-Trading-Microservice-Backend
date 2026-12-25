# algotrade-security-starter

Shared security for every AlgoTrade service. Add the dependency and three properties; nothing else.

```xml
<dependency>
    <groupId>com.algotrade</groupId>
    <artifactId>algotrade-security-starter</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>
```

```yaml
algotrade:
  security:
    jwt:
      issuer: algotrade-auth-service
      audience: prediction-service          # must be in the token's aud (auth-service app.jwt.audiences)
      jwk-set-uri: ${AUTH_JWKS_URI:http://localhost:8081/.well-known/jwks.json}
    cors:
      allowed-origins: http://localhost:3000
```

Build once (and after every change): `./mvnw install` in this folder.

## What a service gets

| | |
|---|---|
| Token check | RS256 against auth-service's published keys (cached; refreshed on an unknown `kid`, so keys rotate without redeploys). Requires `typ: at+jwt`, `exp`, the issuer, this service in `aud`, and `sub` = user id. |
| Current user | `@AuthenticationPrincipal AuthenticatedUser user` or `CurrentUser.get()`: `userId`, `email`, `roles`, `scopes`. Store data by `userId`, never by email. |
| Access rules | Everything needs a token except `/actuator/health` and `algotrade.security.public-paths`. Add scope rules with an `AuthorizationRules` bean; scopes are authorities `SCOPE_<scope>`. |
| Errors | `application/problem+json` for 401, 403, unknown routes, malformed JSON, validation and unexpected errors, with `code`, `requestId` and (legacy) `message`. Map your own exceptions with `ProblemDetails.response(status, code, detail)` in an advice without a catch-all handler. |
| Request id | `X-Request-Id` on every response and in the log MDC (`%X{requestId}`); a caller's well-formed id is kept. |
| CORS | From `algotrade.security.cors.allowed-origins`. |
| Internal API | `/internal/**` is for other AlgoTrade services, never browsers: the caller sends the shared key in `X-Internal-Key` (`InternalHeaders`), compared in constant time; a wrong or missing key gets 401 `INTERNAL_KEY_INVALID`. The key is `app.internal.api-key` (`INTERNAL_API_KEY`, at least 32 characters, the same in every service that calls or is called); without one the whole internal API answers 404, so it is off unless turned on. |
