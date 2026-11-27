# Changelog

Todos los cambios relevantes de este repositorio se anotan aquí. El formato sigue [Keep a Changelog 1.1.0](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto usa [SemVer 2.0.0](https://semver.org/lang/es/). La versión es una sola para el BOM y todos los módulos públicos.

## [Unreleased]

### Added

- Repositorio multimódulo con Gradle Kotlin DSL, Java 25 y el BOM de Spring Boot 3.5.11: `eudistack-sdk-bom`, `eudistack-tenancy-core`, `eudistack-tenancy-web-starter` y `eudistack-tenancy-webflux-starter`, todos en la versión `0.2.0` (EUD-378).
- `eudistack-sdk-bom` (`java-platform`) restringe los módulos públicos a la versión del repositorio. No incluye `auditoria-spring-boot-starter`, que sigue en su repositorio privado con su propia versión.
- CI de PR con `./gradlew check` y publicación en GitHub Packages al subir un tag `v<versión>`, que comprueba que el tag coincide con la versión y que el commit está en `main`.

No existe una `0.1.0` de este SDK: la primera versión es la `0.2.0`. La `0.1.0` que usan los servicios es la de `auditoria-spring-boot-starter`, en `eudistack-platform-audit-starter`.
