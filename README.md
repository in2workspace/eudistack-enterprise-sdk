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

## Desarrollo

| Tarea | Comando |
|-------|---------|
| Tests de unidad (sin Docker) | `./gradlew test` |
| Todo: unidad, arquitectura, Testcontainers, checkstyle y cobertura | `./gradlew check` |
| Publicar en el repositorio Maven local | `./gradlew publishToMavenLocal` |

La publicación en GitHub Packages solo la hace el workflow `Publish`, al subir un tag `v<versión>` sobre un commit de `main`. La versión está en `build.gradle.kts` y es la misma para el BOM y los módulos.

Diseño: `design-sdk-multimodulo.md` y `aislamiento-base-de-datos-por-rol-de-tenant.md`, en la documentación de la plataforma.
