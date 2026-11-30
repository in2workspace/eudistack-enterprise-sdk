# Changelog

Todos los cambios relevantes de este repositorio se anotan aquí. El formato sigue [Keep a Changelog 1.1.0](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto usa [SemVer 2.0.0](https://semver.org/lang/es/). La versión es una sola para el BOM y todos los módulos públicos.

## [Unreleased]

### Added

- Repositorio multimódulo con Gradle Kotlin DSL, Java 25 y el BOM de Spring Boot 3.5.11: `eudistack-sdk-bom`, `eudistack-tenancy-core`, `eudistack-tenancy-web-starter` y `eudistack-tenancy-webflux-starter`, todos en la versión `0.2.0` (EUD-378). El POM publicado lleva las versiones resueltas y no importa el BOM de Spring Boot: el SDK no impone una línea de Boot al servicio.
- `eudistack-sdk-bom` (`java-platform`) restringe los módulos públicos a la versión del repositorio. No incluye `auditoria-spring-boot-starter`, que sigue en su repositorio privado con su propia versión.
- CI de PR con `./gradlew check` y publicación en GitHub Packages al subir un tag `v<versión>`, que comprueba que el tag coincide con la versión y que el commit está en `main`.
- `eudistack-tenancy-core`: `TenantSlug` (`^[a-z][a-z0-9_-]{0,50}$`, rol `role_tenant_<slug>`), `TenantContextKeys.TENANT = "tenantDomain"`, `TenantSessionSql` (`SET LOCAL ROLE` y `SET LOCAL search_path` con identificadores validados y entre comillas, en una sola ida y vuelta), `EudistackTenancyProperties` (`eudistack.tenancy.schema-suffix`, `fixed-tenant`, `schema-override` y `filter-order`) y `TenantSchemaFlywayMigrator`.
- `TenantSchemaFlywayMigrator` migra con las credenciales de Flyway cada tenant activo de `public.tenant_registry`, o el esquema fijo de un servicio de un solo tenant, y concede a `role_tenant_<slug>` de forma idempotente `USAGE`, DML sobre tablas y secuencias y los privilegios por defecto del esquema, y le retira todo privilegio sobre la tabla de historial de Flyway. Comprueba el rol antes de migrar. No crea el rol ni lo concede a `eudistack_app_user`: eso lo hace el alta del tenant, y si falta, el arranque falla.
- `eudistack-tenancy-web-starter`: `TenantContext` (`ScopedValue` y `runWithTenant`), `TenantAwareDataSource` (los dos `SET LOCAL` en el primer statement con autocommit desactivado, una vez por transacción; sin tenant, solo `search_path` a `public`; si fallan, la conexión física se aborta y el pool la descarta) y `TenantDomainFilter`.
- `eudistack-tenancy-webflux-starter`: `TenantReactiveContext` (`runWithTenant`), `TenantAwareConnectionFactory` (los dos `SET LOCAL` al final de `beginTransaction`; `create()` no toca la sesión) y `TenantDomainWebFilter`, con el tenant del Reactor Context propagado al MDC.
- Los dos filtros leen `X-Tenant` y, si no viene, el primer segmento del host; validan el tenant contra los activos de `public.tenant_registry` (caché de 60 s); responden 404 `application/problem+json` sin repetir el valor recibido si el tenant está mal formado o no está activo, y 503 si el registro no se puede leer; no filtran `/health`, `/info` ni `/prometheus`.
- Una transacción mantiene el tenant con el que empezó: si una sentencia posterior de la misma transacción corre con otro tenant en el contexto, o sin tenant, falla con `IllegalStateException` antes de llegar a la base (`TenantTransactions`). Así un `@Transactional` que recorre tenants con `runWithTenant` dentro falla en vez de escribir en el esquema del primero.
- Tests de arquitectura (ArchUnit) y de classpath: el starter Servlet no arrastra WebFlux ni R2DBC y el WebFlux no arrastra Servlet. Tests de integración con Testcontainers y PostgreSQL 17 con los roles de la plataforma.

No existe una `0.1.0` de este SDK: la primera versión es la `0.2.0`. La `0.1.0` que usan los servicios es la de `auditoria-spring-boot-starter`, en `eudistack-platform-audit-starter`.
