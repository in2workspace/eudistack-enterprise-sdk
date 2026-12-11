# eudistack-enterprise-sdk

SDK público de plataforma de EUDIStack. Publica la tenancy por rol de PostgreSQL: cada transacción de negocio ejecuta `SET LOCAL ROLE "role_tenant_<slug>"` y `SET LOCAL search_path` al esquema del servicio, y al confirmar o deshacer la conexión vuelve al usuario del pool. Desde la `0.3.0` publica también la observabilidad común: exportación OTLP gRPC de trazas, métricas y registros, Logback con máscara de datos personales y un span por sentencia SQL.

| Módulo | Coordenada | Para qué |
|--------|------------|----------|
| BOM | `com.eudistack:eudistack-sdk-bom` | Una versión para todos los módulos públicos |
| Tenancy core | `com.eudistack:eudistack-tenancy-core` | Slug, SQL de `SET LOCAL`, propiedades y migrador Flyway |
| Observabilidad | `com.eudistack:eudistack-observability-starter` | Exportador OTLP gRPC, defaults de Actuator, Logback base y máscara |
| Starter Servlet | `com.eudistack:eudistack-tenancy-web-starter` | Servlet/JDBC: `ScopedValue`, filtro, `DataSource`, span JDBC y propagación a executores |
| Starter WebFlux | `com.eudistack:eudistack-tenancy-webflux-starter` | WebFlux/R2DBC: Reactor Context, filtro, `ConnectionFactory` y span R2DBC |

Un servicio usa uno solo de los dos starters, y el starter trae el módulo de observabilidad: el servicio no lo declara. La auditoría no forma parte de este SDK: se declara aparte `com.eudistack:auditoria-spring-boot-starter`, del repositorio privado `eudistack-platform-audit-starter`.

## Consumo

El SDK se publica en GitHub Packages. El repositorio es público, pero GitHub Packages pide autenticación también para leer: vale cualquier token de GitHub con `read:packages`, sin permisos sobre este repositorio. Se declara igual que el starter de auditoría (`eudistack-platform-audit-starter`) en issuer, verifier y wallet-ebw:

```groovy
repositories {
    mavenCentral()
    maven {
        name = 'EudistackSdk'
        url = uri('https://maven.pkg.github.com/in2workspace/eudistack-enterprise-sdk')
        credentials {
            username = System.getenv('GITHUB_ACTOR') ?: findProperty('gpr.user')
            password = System.getenv('GITHUB_TOKEN') ?: findProperty('gpr.token')
        }
    }
}

dependencies {
    implementation platform('com.eudistack:eudistack-sdk-bom:0.3.0')
    implementation 'com.eudistack:eudistack-tenancy-webflux-starter'
}
```

- **CI:** el flujo compartido de `eudistack-devops-workflows` ya pasa `GITHUB_TOKEN: ${{ secrets.PACKAGES_READ_TOKEN || github.token }}` a Gradle. El mismo `PACKAGES_READ_TOKEN` del starter de auditoría lee también el SDK.
- **En local:** `gpr.user` y `gpr.token` en `~/.gradle/gradle.properties`, nunca en el repositorio. El token, un PAT clásico con solo `read:packages`.
- **Vulnerabilidades aceptadas:** el starter WebFlux trae `spring-webflux` en la versión del BOM de Boot del servicio. En la 6.2.19 (Boot 3.5.16), CVE-2026-47890 (SSE renderizado con vistas) y CVE-2026-47892 (predicados de cabecera en *functional endpoints*) solo se corrigen en Spring Framework 7. El SDK no usa ninguna de las dos funciones y los acepta en su `.trivyignore`. Un servicio que las use tiene que evaluarlos él.

## Configuración

| Propiedad | Quién la pone | Valor |
|-----------|---------------|-------|
| `eudistack.tenancy.schema-suffix` | Servicio multitenant | `_issuer`, `_business_wallet`, `_verifier`, `_issuance_portal` |
| `eudistack.tenancy.fixed-tenant` | Servicio de un solo tenant, junto con `schema-override` | Slug del tenant, por ejemplo `cgcom` |
| `eudistack.tenancy.schema-override` | Servicio de un solo tenant, junto con `fixed-tenant` | Esquema fijo, por ejemplo `cgcom_adapter` |
| `eudistack.tenancy.validate-registry` | Opcional | `true` por defecto: los filtros comprueban que el tenant existe y está activo en `public.tenant_registry` (caché de 60 s). Con `false` entra cualquier slug bien formado, y la etiqueta `tenant` de las métricas deja de estar acotada por el registro: cada slug inventado abre series nuevas. Solo para un servicio al que no se llega sin pasar por un ingress de confianza |
| `eudistack.tenancy.exclude-paths` | Opcional | Rutas que los filtros no tocan. Por defecto `/health/**`, `/info`, `/prometheus`, `/actuator/**`, `/.well-known/**` |
| `spring.flyway.url`, `user` y `password` | Todos | El usuario de Flyway (`eudistack_flyway_user`), no el del pool |
| `spring.flyway.locations` | Todos | Migraciones de los esquemas de tenant, por ejemplo `classpath:db/tenant` |
| Resto de `spring.flyway.*` | Opcional | Se aplican a cada esquema de tenant (*placeholders*, `baseline-*`, `out-of-order`, `validate-on-migrate`...), salvo `schemas`, `default-schema` y `create-schemas`, que fija el migrador, y las opciones propias de otra base de datos o de Flyway Teams |

Toda lectura o escritura de negocio va dentro de una transacción: fuera de ella el pool no asume el rol y PostgreSQL la rechaza. Un trabajo sin petición abre `TenantContext.runWithTenant(slug, ...)` (Servlet) o `TenantReactiveContext.runWithTenant(slug, ...)` (WebFlux) y dentro abre la transacción. Una transacción es de un solo tenant: si dentro de ella cambia el tenant del contexto, la siguiente sentencia falla con `IllegalStateException`.

### Migración de los esquemas de tenant

`TenantSchemaFlywayMigrator` migra al arrancar, con el usuario de Flyway, el esquema de cada tenant activo de `public.tenant_registry` (o el esquema fijo de un servicio de un solo tenant), y después concede al rol del tenant el uso del esquema y el DML de sus tablas y secuencias. Los privilegios por defecto son los del usuario que migra, el de `spring.flyway.user`: las tablas que cree en una migración posterior ya llegan concedidas.

- Es un `ApplicationRunner`: el servidor web ya escucha mientras migra, pero Spring Boot no publica `ReadinessState.ACCEPTING_TRAFFIC` hasta que termina. La comprobación de salud del balanceador debe ser la de disponibilidad (`/health/readiness`, con `management.endpoint.health.probes.enabled=true`), no la de vida, para no recibir peticiones de un tenant cuyo esquema aún no está migrado.
- Falla cerrado: si a un tenant activo le falta el rol, o el usuario del pool no es miembro de él, el arranque de todo el servicio falla. El alta del tenant crea el rol y lo concede antes de marcarlo activo.

### Qué aísla el rol del tenant

El rol aísla los datos de un tenant frente a un error de la aplicación: una consulta sin tenant, con el esquema equivocado o fuera de transacción. No es una frontera frente a la inyección SQL. `eudistack_app_user` es miembro de todos los `role_tenant_*` y PostgreSQL comprueba la pertenencia del usuario de la sesión, no la del rol activo, así que un SQL inyectado bajo el tenant A puede ejecutar `SET LOCAL ROLE "role_tenant_b"` o `RESET ROLE`. El aislamiento supone que la aplicación solo ejecuta consultas parametrizadas (SEC-12).

## Observabilidad

| Propiedad o variable | Valor |
|----------------------|-------|
| `OTEL_COLLECTOR_GRPC_URL` | URL del colector. Por defecto `http://127.0.0.1:4317`. Con `https` el canal usa TLS; sin puerto, el 4317 |
| `MANAGEMENT_OTLP_TRACING_EXPORT_ENABLED` | `false` por defecto. Enciende la exportación de trazas |
| `MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED` | `false` por defecto. Enciende la de métricas, cada 5 s |
| `MANAGEMENT_OTLP_LOGGING_EXPORT_ENABLED` | `false` por defecto. Enciende la de registros, desde INFO |
| `OTEL_SAMPLING_PROBABILITY` | Muestreo de trazas. Por defecto `1.0` |
| `eudistack.observability.mask.extra-patterns` | Expresiones regulares que se enmascaran además de la base. Una que no compile para el arranque |
| `spring.application.name` | Es el `service.name` |

Las tres señales salen por un solo canal gRPC, que se abre solo si una está encendida y se cierra con el contexto. El starter fija los defaults de Actuator (propagación `w3c`, `metrics.enable.all` con la denylist de JVM, percentiles de `http.server.requests`, `health` y `prometheus` en la raíz) con la precedencia más baja: un valor del servicio gana.

El `logback-spring.xml` del servicio solo incluye la base y no define appenders:

```xml
<configuration>
    <include resource="eudistack-logback-base.xml"/>
</configuration>
```

En el perfil `local` la línea sale en texto; en el resto, un objeto JSON por línea con `service.name`, `tenantDomain`, `tenant` (`platform` sin tenant), `trace_id` y `span_id`. El texto, el JSON y el registro OTLP pasan por la misma máscara: JWT, credencial tras `Bearer`, `Basic` o `DPoP`, correos (también con `%40`), contraseña, secreto, token, API key, OTP, PIN y `tx_code` por su clave, NIE, DNI y número de 9 dígitos (colegiado). La base no se puede desactivar.

Una clave de secreto enmascara su valor entero, sea cual sea su tipo: un número, un booleano, una lista, un mapa o un `byte[]` salen como `***`, en el JSON y en OTLP. Un texto de más de 64 KiB se corta antes de enmascararlo y termina en `...[cut]`; el corte retrocede al principio de la palabra en la que cae, así que no deja el principio de un JWT, un correo o un DNI.

Cada starter abre un span por sentencia de negocio, por fuera de la conexión de tenancy: `db.query.text` con la sentencia y sus marcadores, nunca los valores ligados, y `tenantDomain` (`platform` sin tenant). No hay span de conexión ni de lectura del resultado. Si la sentencia falla, el span lleva solo el tipo de la excepción y el SQLSTATE, nunca el mensaje del servidor, que puede traer el valor ligado; el servicio sigue recibiendo la excepción original. El starter Servlet arranca cada conexión del pool con `logServerErrorDetail=false`, para que el `Detail` de un error de PostgreSQL no lleve valores de la fila. El starter WebFlux deja fuera la observación R2DBC propia de Spring Boot, que duplicaría el span.

## Contexto entre hilos

En WebFlux, el starter activa `Hooks.enableAutomaticContextPropagation()` y el MDC lleva `tenantDomain`, `traceId` y `spanId` al cambiar de scheduler; el servicio no necesita `spring.reactor.context-propagation=auto`.

En Servlet, el tenant vive en un `ScopedValue` del hilo de la petición. El starter envuelve cada bean `Executor`: una tarea enviada lleva el `traceId`, el `spanId`, el MDC y el tenant del hilo que la envía, y no se los deja a la tarea siguiente del mismo hilo. Funciona también con un executor que llama a `initialize()` dentro de su método `@Bean`. El envoltorio es un proxy: una subclase del executor si su clase lo permite, y entonces el bean conserva su tipo; si la clase es `final` o tiene métodos públicos `final`, como `SimpleAsyncTaskExecutor` (el de virtual threads), un proxy de sus interfaces, y el bean solo se inyecta por ellas (`Executor`, `AsyncTaskExecutor`, `TaskExecutor`), no por su clase. Por el mismo motivo, `ThreadPoolTaskExecutor.getThreadPoolExecutor()` devuelve el pool sin envoltorio: lo que se le envíe directamente corre sin tenant. Un executor de infraestructura que no deba heredar el contexto se marca con `@ExcludeFromContextPropagation`, en el método `@Bean` o en la clase. Un despacho asíncrono o de error, o un executor que no sea un bean, corre sin tenant y tiene que volver a entrar por `TenantContext.runWithTenant`.

## Resolución del tenant

Los dos filtros aplican la misma regla (`TenantResolver`) y corren en `Ordered.HIGHEST_PRECEDENCE + 10`, antes de Spring Security:

1. El slug sale de `eudistack.tenancy.fixed-tenant`, si tiene valor; si no, de la cabecera `X-Tenant`; si no, de la primera etiqueta del host cuando tiene subdominio (no una IP ni un dominio raíz como `eudistack.net` o `localhost`).
2. Sin slug, o con un slug mal formado: `400 application/problem+json`.
3. Con `validate-registry=true`, un slug que no existe o no está activo: `404`. Si el registro no se puede leer: `503`.

`X-Tenant` gana al host y no se contrasta con él: el filtro confía en la cabecera. El modelo supone que el ingress la fija en cada petición (CloudFront la inyecta hacia el origen) y que al servicio no se llega sin pasar por él. Quien llegara por otro camino elegiría el tenant con la cabecera: uno activo del registro con `validate-registry=true`, cualquiera bien formado con `false`. Contrastar la cabecera con el host es una decisión de diseño (`design-sdk-multimodulo.md`): una llamada entre servicios puede llevar `X-Tenant` con el host interno del servicio, que no es el del tenant.

Los cuerpos de error son fijos y no repiten el valor recibido. Las rutas de `exclude-paths` no pasan por el filtro. Excluir una ruta del filtro de tenant no la protege: `/prometheus` y `/actuator/**` siguen necesitando la autenticación o la restricción de red que fije la seguridad del servicio, porque el SDK no la pone.

## Desarrollo

| Tarea | Comando |
|-------|---------|
| Tests de unidad (sin Docker) | `./gradlew test` |
| Todo: unidad, arquitectura, Testcontainers, checkstyle y cobertura | `./gradlew check` |
| Publicar en el repositorio Maven local | `./gradlew publishToMavenLocal` |

La publicación en GitHub Packages solo la hace el workflow `Publish`, al subir un tag `v<versión>` sobre un commit de `main`. La versión está en `build.gradle.kts` y es la misma para el BOM y los módulos.

Diseño: `design-sdk-multimodulo.md`, `aislamiento-base-de-datos-por-rol-de-tenant.md` y `design-sdk-observabilidad.md`, en la documentación de la plataforma.

## Licencia

Apache-2.0. Ver [`LICENSE`](LICENSE).
