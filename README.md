# eudistack-enterprise-sdk

SDK público de plataforma de EUDIStack. Publica la tenancy por rol de PostgreSQL: cada transacción de negocio ejecuta `SET LOCAL ROLE "role_tenant_<slug>"` y `SET LOCAL search_path` al esquema del servicio, y al confirmar o deshacer la conexión vuelve al usuario del pool.

| Módulo | Coordenada | Para qué |
|--------|------------|----------|
| BOM | `com.eudistack:eudistack-sdk-bom` | Una versión para todos los módulos públicos |
| Tenancy core | `com.eudistack:eudistack-tenancy-core` | Slug, SQL de `SET LOCAL`, propiedades y migrador Flyway |
| Starter Servlet | `com.eudistack:eudistack-tenancy-web-starter` | Servlet/JDBC: `ScopedValue`, filtro y `DataSource` |
| Starter WebFlux | `com.eudistack:eudistack-tenancy-webflux-starter` | WebFlux/R2DBC: Reactor Context, filtro y `ConnectionFactory` |

Un servicio usa uno solo de los dos starters. La auditoría no forma parte de este SDK: se declara aparte `com.eudistack:auditoria-spring-boot-starter`, del repositorio privado `eudistack-platform-audit-starter`.

## Consumo

GitHub Packages pide autenticación también para leer.

```kotlin
repositories {
    maven {
        url = uri("https://maven.pkg.github.com/in2workspace/eudistack-enterprise-sdk")
        credentials {
            username = System.getenv("GITHUB_ACTOR")
            password = System.getenv("GITHUB_TOKEN")
        }
    }
}

dependencies {
    implementation(platform("com.eudistack:eudistack-sdk-bom:0.2.0"))
    implementation("com.eudistack:eudistack-tenancy-webflux-starter")
}
```

## Configuración

| Propiedad | Quién la pone | Valor |
|-----------|---------------|-------|
| `eudistack.tenancy.schema-suffix` | Servicio multitenant | `_issuer`, `_business_wallet`, `_verifier`, `_issuance_portal` |
| `eudistack.tenancy.fixed-tenant` | Servicio de un solo tenant, junto con `schema-override` | Slug del tenant, por ejemplo `cgcom` |
| `eudistack.tenancy.schema-override` | Servicio de un solo tenant, junto con `fixed-tenant` | Esquema fijo, por ejemplo `cgcom_adapter` |
| `eudistack.tenancy.validate-registry` | Opcional | `true` por defecto: los filtros comprueban que el tenant existe y está activo en `public.tenant_registry` (caché de 60 s) |
| `eudistack.tenancy.exclude-paths` | Opcional | Rutas que los filtros no tocan. Por defecto `/health/**`, `/info`, `/prometheus`, `/actuator/**`, `/.well-known/**` |
| `spring.flyway.url`, `user` y `password` | Todos | El usuario de Flyway (`eudistack_flyway_user`), no el del pool |
| `spring.flyway.locations` | Todos | Migraciones de los esquemas de tenant, por ejemplo `classpath:db/tenant` |

Toda lectura o escritura de negocio va dentro de una transacción: fuera de ella el pool no asume el rol y PostgreSQL la rechaza. Un trabajo sin petición abre `TenantContext.runWithTenant(slug, ...)` (Servlet) o `TenantReactiveContext.runWithTenant(slug, ...)` (WebFlux) y dentro abre la transacción. Una transacción es de un solo tenant: si dentro de ella cambia el tenant del contexto, la siguiente sentencia falla con `IllegalStateException`.

En WebFlux, el MDC lleva `tenantDomain` si el servicio tiene `spring.reactor.context-propagation=auto`. En Servlet, el tenant vive en un `ScopedValue` del hilo de la petición: un despacho asíncrono o de error, o un executor propio, corre sin tenant (la base rechaza sus consultas de negocio) y tiene que volver a entrar por `TenantContext.runWithTenant`.

## Resolución del tenant

Los dos filtros aplican la misma regla (`TenantResolver`) y corren en `Ordered.HIGHEST_PRECEDENCE + 10`, antes de Spring Security:

1. El slug sale de `eudistack.tenancy.fixed-tenant`, si tiene valor; si no, de la cabecera `X-Tenant`; si no, de la primera etiqueta del host cuando tiene subdominio (no una IP ni un dominio raíz como `eudistack.net` o `localhost`).
2. Sin slug, o con un slug mal formado: `400 application/problem+json`.
3. Con `validate-registry=true`, un slug que no existe o no está activo: `404`. Si el registro no se puede leer: `503`.

Los cuerpos de error son fijos y no repiten el valor recibido. Las rutas de `exclude-paths` no pasan por el filtro. Excluir una ruta del filtro de tenant no la protege: `/prometheus` y `/actuator/**` siguen necesitando la autenticación o la restricción de red que fije la seguridad del servicio, porque el SDK no la pone.

## Desarrollo

| Tarea | Comando |
|-------|---------|
| Tests de unidad (sin Docker) | `./gradlew test` |
| Todo: unidad, arquitectura, Testcontainers, checkstyle y cobertura | `./gradlew check` |
| Publicar en el repositorio Maven local | `./gradlew publishToMavenLocal` |

La publicación en GitHub Packages solo la hace el workflow `Publish`, al subir un tag `v<versión>` sobre un commit de `main`. La versión está en `build.gradle.kts` y es la misma para el BOM y los módulos.

Diseño: `design-sdk-multimodulo.md` y `aislamiento-base-de-datos-por-rol-de-tenant.md`, en la documentación de la plataforma.

## Licencia

Apache-2.0. Ver [`LICENSE`](LICENSE).
