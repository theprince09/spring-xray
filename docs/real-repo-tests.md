# Real repos Spring X-Ray is tested on

Twenty public repos, from a 4-file guide to 1,100+ files, picked to cover the ways real projects differ:
multi-module builds with several apps, MyBatis instead of JPA, Apache Shiro instead of Spring Security,
custom annotations, WebFlux routes, generated API interfaces, a Kotlin repo and one that is too big.

`docs/real-repos.json` holds the results below and the facts that must stay true for each repo.
`scripts/check_real_repos.py` scans them all and checks those facts:

```
python3 scripts/check_real_repos.py                 # against http://localhost:8080
python3 scripts/check_real_repos.py --only mall,halo
```

Results from 2026-12-10 (default branch, 512 MB heap; the largest scan took under 4 seconds):

| Repo | Java files | Why it is in the set | Result |
|---|---:|---|---|
| [spring-guides/gs-rest-service](https://github.com/spring-guides/gs-rest-service) | 4 | Smallest case: one controller, two apps (initial and complete) | 1 endpoints, 2 apps, grade A (97) |
| [hmcts/spring-boot-template](https://github.com/hmcts/spring-boot-template) | 7 | Government template, no security | 1 endpoints, grade A (96) |
| [bezkoder/spring-boot-spring-security-jwt-authentication](https://github.com/bezkoder/spring-boot-spring-security-jwt-authentication) | 18 | Popular JWT tutorial, MySQL | 6 endpoints, grade D (64) |
| [spring-projects/spring-petclinic](https://github.com/spring-projects/spring-petclinic) | 30 | The classic: MVC, Thymeleaf, JPA, profiles per database | 17 endpoints, grade C (70) |
| [ali-bouali/spring-boot-3-jwt-security](https://github.com/ali-bouali/spring-boot-3-jwt-security) | 31 | Popular JWT tutorial, roles and permissions | 15 endpoints, grade C (72) |
| [callicoder/spring-security-react-ant-design-polls-app](https://github.com/callicoder/spring-security-react-ant-design-polls-app) | 46 | JWT with React frontend in the same repo | 12 endpoints, grade F (58) |
| [spring-petclinic/spring-petclinic-microservices](https://github.com/spring-petclinic/spring-petclinic-microservices) | 53 | Spring Cloud microservices, 8 apps | 16 endpoints, 8 apps, grade D (68) |
| [sqshq/piggymetrics](https://github.com/sqshq/piggymetrics) | 72 | Microservices, 9 apps, Mongo, OAuth2 (old style) | 11 endpoints, 9 apps, grade F (35) |
| [jhipster/jhipster-sample-app](https://github.com/jhipster/jhipster-sample-app) | 86 | Generated app: OAuth2 resource server, many profiles | 37 endpoints, grade F (53) |
| [spring-petclinic/spring-petclinic-rest](https://github.com/spring-petclinic/spring-petclinic-rest) | 88 | Controllers implement interfaces generated from OpenAPI at build time | 1 endpoints, grade F (51) |
| [gothinkster/spring-boot-realworld-example-app](https://github.com/gothinkster/spring-boot-realworld-example-app) | 93 | MyBatis, JWT, SQLite, Gradle | 19 endpoints, grade B (89) |
| [codecentric/spring-boot-admin](https://github.com/codecentric/spring-boot-admin) | 250 | Library with its own `@AdminController`, 8 sample apps | 49 endpoints, 8 apps, grade F (46) |
| [linlinjava/litemall](https://github.com/linlinjava/litemall) | 304 | Multi-module, MyBatis mappers, Apache Shiro instead of Spring Security | 219 endpoints, 4 apps, grade F (46) |
| [elunez/eladmin](https://github.com/elunez/eladmin) | 308 | Admin panel, JPA, custom `@AnonymousPostMapping` style annotations, `@PreAuthorize("@el.check(..)")` | 142 endpoints, grade F (30) |
| [ityouknow/spring-boot-examples](https://github.com/ityouknow/spring-boot-examples) | 432 | 82 small sample apps in one repo, one of them with Shiro | 199 endpoints, 82 apps, grade F (0) |
| [macrozheng/mall](https://github.com/macrozheng/mall) | 519 | 4 apps in one repo, each with its own security, MyBatis, Mongo, Elasticsearch | 246 endpoints, 4 apps, grade F (8) |
| [halo-dev/halo](https://github.com/halo-dev/halo) | 1022 | 1,000+ files, WebFlux, routes declared with RouterFunction, Gradle | 0 endpoints, grade F (41) |
| [shopizer-ecommerce/shopizer](https://github.com/shopizer-ecommerce/shopizer) | 1167 | 1,100+ files, custom argument resolvers, `@ControllerAdvice` with `@RequestMapping` | 324 endpoints, grade F (6) |
| [spring-projects/spring-data-examples](https://github.com/spring-projects/spring-data-examples) | – | Too big on purpose (6,700 Java files) | Refused: "more than 3000 Java files" |
| [spring-guides/tut-spring-boot-kotlin](https://github.com/spring-guides/tut-spring-boot-kotlin) | – | Not Java on purpose (Kotlin) | Refused: "written in Kotlin" |

Low grades on the big repos are real: hundreds of field injections, committed passwords and entities
returned from the API. Every finding in them was read by hand while fixing the list below.

## What the first run got wrong, and what changed

**False findings**

- Constants that name a key, such as `JOB_KEY = "JOB_KEY"`, `LOGIN_TOKEN_KEY = "X-Litemall-Token"` or
  `EMAIL_ADMIN_PASSWORD = "EMAIL_ADMIN_PASSWORD"`, were reported as hardcoded secrets (eladmin, halo, litemall,
  shopizer). Names ending in `_KEY` now count only after a secret word (`API_KEY`, `SECRET_KEY`, `ACCESS_KEY`),
  and values that are themselves setting names, prefixes (`online-token-`), `Bearer` or property paths are skipped.
  Real ones still show: `DEFAULT_INITIAL_PASSWORD = "password"`, a JWT signing key of `X-Litemall-Token`.
- Frontend `.env.development` files with only `VUE_APP_*`/`VITE_*` settings were flagged as committed `.env` files.
- 266 "form binds straight onto an entity" findings in shopizer were parameters filled by the app's own
  `HandlerMethodArgumentResolver`. Types and annotations named in a resolver are now skipped.
- "Request body isn't validated" fired for bodies with no constraints at all (mall: 46). It now needs a
  `@NotNull`/`@Size`/... on the body type, record components included.
- Entities from Mongo or Elasticsearch were described with JPA-only wording.

**Wrong access levels**

- In repos with several apps, one app's `permitAll("/**")` made every app's endpoints public (mall: 246 public).
  Rules now apply only to the app they belong to, following module dependencies in the build files.
  A module without Spring Security in its build is shown as open; a shared module says the including app decides.
- eladmin's `@AnonymousPostMapping("/login")` endpoints were missing entirely and later shown as needing a login.
  Project annotations now count as the annotations they stand for (Spring's meta-annotations), and handlers carrying
  a project's "anonymous" annotation are public when the config permits them.
- Apache Shiro and Sa-Token apps were called "no security, every endpoint open". Shiro's filter map
  (`anon`, `authc`, `perms[...]`) and `@RequiresPermissions`/`@SaCheckLogin` are now read.
- A handler taking `@LoginUser Integer userId` checks the login itself; it is no longer called open.

**Wrong or missing layers and endpoints**

- MyBatis mappers (`@MapperScan` packages, MyBatis `@Mapper`, `BaseMapper`) were "other classes", so traces stopped
  at the service. They are repositories now (mall: 4 → 108). MapStruct's `@Mapper` stays out.
- Controllers registered by a custom handler mapping (spring-boot-admin's `@AdminController`) had no endpoints.
- `@ExceptionHandler` methods in a `@ControllerAdvice` with `@RequestMapping` were listed as `ANY /` endpoints.
- Routes from generated OpenAPI interfaces and from RouterFunction beans can't be listed; the Endpoints tab and the
  overview now say so instead of showing an empty or short list without explanation.

**Overview**

- In multi-app repos the name, port and active profile came from whichever app was read first. The overview now
  lists every app with its module, name and port, and says which app uses which login style.
- "H2, set up by Spring Boot" was claimed when H2 was only a test dependency or another profile was switched on.
- Connection URLs built from `${DB_HOST:localhost}` placeholders are shown with their defaults.
- `<name>${project.artifactId}</name>` was shown as the project name; Spring Boot versions set through a
  `spring-boot.version` property were missed; cron placeholders were shown raw.

**Clear refusals**

- A Kotlin-only repo used to "succeed" with an empty map and grade A. It now stops with
  "This repo is written in Kotlin (8 .kt files). Spring X-Ray reads Java code only for now."
