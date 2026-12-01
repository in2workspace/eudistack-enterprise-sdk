# Changelog

Todos los cambios relevantes de este repositorio se anotan aquí. El formato sigue [Keep a Changelog 1.1.0](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto usa [SemVer 2.0.0](https://semver.org/lang/es/). La versión es una sola para el BOM y todos los módulos públicos.

## [Unreleased]

## [0.3.0] - 2026-12-01

### Added

- `eudistack-observability-starter` (EUD-379): un canal gRPC único hacia `OTEL_COLLECTOR_GRPC_URL` (por defecto `http://127.0.0.1:4317`; TLS si la URL es `https`; puerto 4317 si no trae) para trazas, métricas (paso de 5 s) y registros, encendidas con `MANAGEMENT_OTLP_TRACING_EXPORT_ENABLED`, `MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED` y `MANAGEMENT_OTLP_LOGGING_EXPORT_ENABLED`, apagadas por defecto. El canal solo se abre con una señal encendida y se cierra con el contexto. Las métricas usan un `OtlpMetricsSender` gRPC que Spring Boot conecta a su `OtlpMeterRegistry`; trazas y registros, exportadores OTLP gRPC sobre el mismo canal con el emisor de grpc-java en vez del de OkHttp. `MANAGEMENT_OTLP_GRPC_TRACING_ENABLED` no enciende nada.
- Defaults de Actuator con la precedencia más baja (un valor del servicio gana): propagación `w3c`, `metrics.enable.all` con la denylist de `jvm.buffer`, `jvm.classes`, `jvm.compilation`, las de `jvm.gc.*` y `tasks.scheduled.execution.active`, percentiles 0.5, 0.95 y 0.99 de `http.server.requests` entre 10 ms y 5 s, `health` y `prometheus` en la raíz y el muestreo de `OTEL_SAMPLING_PROBABILITY` (por defecto `1.0`). `TenantObservationFilter` etiqueta cada observación con `tenant` (`platform` sin tenant), nunca con `tenant.id`.
- `eudistack-logback-base.xml`: texto en el perfil `local` y un objeto JSON por línea en el resto (`logstash-logback-encoder` 9.0) con `service.name`, `tenantDomain`, `tenant`, `trace_id` y `span_id`, y el appender OTLP (`opentelemetry-logback-appender-1.0` 2.15.0-alpha, desde INFO), que se conecta al SDK si la exportación de registros está encendida y se retira si no.
- `PersonalDataMask`, la única máscara: JWT, credencial tras `Bearer`, `Basic` o `DPoP`, correos (también con `%40`), contraseña, secreto, token, API key, OTP, PIN y `tx_code` por su clave, NIE, DNI y número de 9 dígitos. Corre en el texto, en cada valor del JSON y en el registro OTLP, también sobre el MDC, los argumentos y la excepción con sus causas y suprimidas. `eudistack.observability.mask.extra-patterns` añade patrones después de la base, que no se puede desactivar; un patrón que no compila para el arranque nombrando su índice.
- Starter Servlet: span JDBC con `datasource-micrometer` 1.5.0, solo si hay un bean `DataSource` y solo sobre el `TenantAwareDataSource`, por fuera de él. Un span por sentencia con `db.query.text` (la sentencia con sus `?`) y `tenantDomain`, sin valores ligados ni spans de conexión o de resultado, fijado en código. Cada conexión del pool Hikari arranca con `logServerErrorDetail=false` si el servicio no lo fija.
- Starter Servlet: cada bean `Executor` se envuelve para que la tarea lleve el `traceId`, el `spanId`, el MDC y el tenant del hilo que la envía, y no los deje a la siguiente. Cubre un executor que llama a `initialize()` dentro de su `@Bean` y conserva el tipo del bean. `@ExcludeFromContextPropagation` deja fuera un executor de infraestructura.
- Starter WebFlux: span R2DBC con `r2dbc-proxy` por fuera del `TenantAwareConnectionFactory`, con `db.query.text` (la sentencia con sus marcadores), `tenantDomain` del Reactor Context, sin valores ligados ni eventos por fila, y el error con su tipo y su primera línea enmascarada, sin el `Detail` del servidor. La observación R2DBC propia de Spring Boot queda fuera (`AutoConfigurationImportFilter`) para no duplicar el span.
- Starter WebFlux: el starter activa `Hooks.enableAutomaticContextPropagation()` y registra el accessor de `tenantDomain` con un bean, en lugar del bloque estático; el servicio ya no necesita `spring.reactor.context-propagation=auto`.
- Los dos filtros de tenant dejan el slug en el contexto de la observación del servidor, del que sale la etiqueta `tenant` del span raíz y de `http.server.requests`.
- El BOM restringe además `eudistack-observability-starter`, `logstash-logback-encoder` 9.0, `opentelemetry-logback-appender-1.0` 2.15.0-alpha, `opentelemetry-proto` 1.5.0-alpha, `datasource-micrometer-spring-boot` y `datasource-micrometer-opentelemetry` 1.5.0 y `r2dbc-proxy` 1.1.6.RELEASE. No importa el BOM de instrumentación de OpenTelemetry: `opentelemetry-api` sigue en la versión de Spring Boot.

### Changed

- Los dos starters de tenancy dependen de `eudistack-observability-starter`. El bean `DataSource` o `ConnectionFactory` que ven los repositorios es el proxy de observación, con la conexión de tenancy debajo y el pool debajo de esta.
- Los postprocesadores de tenancy son `Ordered` y corren antes que los de observación; no envuelven un bean que ya envuelve la conexión de tenancy.
- `verifyStackIsolation` falla también si un starter deja de traer el módulo de observabilidad, si el starter WebFlux trae `datasource-micrometer`, o si el módulo de observabilidad trae un stack web o un proxy de base de datos.

### Notas

- `logstash-logback-encoder` 9.0 usa Jackson 3 (`tools.jackson`), que convive con el Jackson 2 de Spring Boot 3.5.
- El span JDBC empieza al ejecutar la sentencia, y el `SET LOCAL` de la tenancy corre al prepararla: el span no incluye ese tiempo (EUD-379, pendiente del Tech Lead).

## [0.2.0]

EUD-378. Sin fecha: se fecha cuando EUD-378 publique la `0.2.0`.

### Added

- Repositorio multimódulo con Gradle Kotlin DSL, Java 25 y el BOM de Spring Boot 3.5.11: `eudistack-sdk-bom`, `eudistack-tenancy-core`, `eudistack-tenancy-web-starter` y `eudistack-tenancy-webflux-starter`, todos en la versión `0.2.0` (EUD-378). El POM publicado lleva las versiones resueltas y no importa el BOM de Spring Boot: el SDK no impone una línea de Boot al servicio.
- `eudistack-sdk-bom` (`java-platform`) restringe los módulos públicos a la versión del repositorio. No incluye `auditoria-spring-boot-starter`, que sigue en su repositorio privado con su propia versión.
- CI de PR con `./gradlew check` y publicación en GitHub Packages al subir un tag `v<versión>`, que comprueba que el tag coincide con la versión y que el commit está en `main`.
- `eudistack-tenancy-core`: `TenantSlug` (`^[a-z][a-z0-9_-]{0,50}$`, rol `role_tenant_<slug>`), `TenantContextKeys.TENANT = "tenantDomain"`, `TenantSessionSql` (`SET LOCAL ROLE` y `SET LOCAL search_path` con identificadores validados y entre comillas, en una sola ida y vuelta), `EudistackTenancyProperties` (`eudistack.tenancy.schema-suffix`, `fixed-tenant`, `schema-override`, `validate-registry` y `exclude-paths`), `TenantResolver` y `TenantSchemaFlywayMigrator`.
- `TenantSchemaFlywayMigrator` migra con las credenciales de Flyway cada tenant activo de `public.tenant_registry`, o el esquema fijo de un servicio de un solo tenant, y con `grantSchemaPrivileges` concede a `role_tenant_<slug>` de forma idempotente `USAGE`, DML sobre tablas y secuencias y los privilegios por defecto de `eudistack_flyway_user` en el esquema, y le retira todo privilegio sobre la tabla de historial de Flyway. Si existe `public.audit_outbox`, le concede solo `INSERT` sobre ella (nunca `DELETE`: la bandeja es compartida y el dispatcher corre como el usuario del pool). No concede `USAGE` sobre `public`, que viene del alta. Comprueba el rol antes de migrar. No crea el rol ni lo concede a `eudistack_app_user`: eso lo hace el alta del tenant, y si falta, el arranque falla.
- `eudistack-tenancy-web-starter`: `TenantContext` (`ScopedValue` y `runWithTenant`), `TenantAwareDataSource` (los dos `SET LOCAL` en el primer statement con autocommit desactivado, una vez por transacción; sin tenant, `SET LOCAL ROLE NONE` y `search_path` a `public`, para que un `SET ROLE` de sesión que quede en la conexión no llegue a esa transacción; si fallan, la conexión física se aborta y el pool la descarta) y `TenantDomainFilter`.
- `eudistack-tenancy-webflux-starter`: `TenantReactiveContext` (`runWithTenant`), `TenantAwareConnectionFactory` (los dos `SET LOCAL` al final de `beginTransaction`, y sin tenant los mismos que el starter Servlet; `create()` no toca la sesión) y `TenantDomainWebFilter`, con el tenant del Reactor Context propagado al MDC.
- Los dos filtros aplican `TenantResolver`: el slug sale de `fixed-tenant`, de `X-Tenant` o del subdominio del host; sin slug o con un slug mal formado responden 400, con un tenant que no existe o no está activo en `public.tenant_registry` (caché de 60 s, `validate-registry`) responden 404, y si el registro no se puede leer, 503, siempre con un `application/problem+json` fijo que no repite el valor recibido. Corren antes de Spring Security y no entran en `exclude-paths` (por defecto `/health/**`, `/info`, `/prometheus`, `/actuator/**` y `/.well-known/**`).
- Una transacción mantiene el tenant con el que empezó: si una sentencia posterior de la misma transacción corre con otro tenant en el contexto, o sin tenant, falla con `IllegalStateException` antes de llegar a la base (`TenantTransactions`). Así un `@Transactional` que recorre tenants con `runWithTenant` dentro falla en vez de escribir en el esquema del primero.
- Tests de arquitectura (ArchUnit) y de classpath: el starter Servlet no arrastra WebFlux ni R2DBC y el WebFlux no arrastra Servlet. Tests de integración con Testcontainers y PostgreSQL 17 con los roles de la plataforma.

No existe una `0.1.0` de este SDK: la primera versión es la `0.2.0`. La `0.1.0` que usan los servicios es la de `auditoria-spring-boot-starter`, en `eudistack-platform-audit-starter`.
