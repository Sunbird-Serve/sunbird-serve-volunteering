# Identity module (`:identity`)

Reusable Gradle `java-library` module that manages common Users: the user registry (Serve RC `Users`), the
in-memory user snapshot, and login-account creation (Keycloak). It knows nothing about volunteers, agencies or
any other role. The first host is Serve Volunteering, which packages it in its WAR. See ADR
Sunbird-Serve/sunbird-serve-volunteering#104 and issue #109.

## Dependency direction

```
Volunteering  --->  :identity (org.sunbird.serve.identity.api)
```

- `:identity` has no dependency on the Volunteering project. Gradle and the ArchUnit tests
  (`IdentityArchitectureTest` here, `IdentityBoundaryArchitectureTest` in the root project) enforce this.
- Hosts use only `org.sunbird.serve.identity.api`. `internal` and `config` are not for hosts.

## Packages

| Package | Content |
|---|---|
| `api` | `IdentityCapability`, `IdentityUser` with `PersonDetails`, `ContactDetails`, `Address`, `AccountSpec`, `CreatedUser`, `AccountProvisioner`, `UserDeletionParticipant`, exceptions |
| `internal` | default implementation: registry client, windowed fetcher, user snapshot, Keycloak provisioner |
| `config` | Spring Boot auto-configuration (`META-INF/spring/...AutoConfiguration.imports`) |

## Contract

`IdentityCapability` offers only what the current implementation needs: `findById`, `findByEmail`, `findByMobile`,
`listUsers`, `createUser` (with an optional login account), `updateUser`, `deleteUser`.

- Registry types (RC JSON, Keycloak DTOs, JPA entities) never appear in the contract.
- Anything a host stores with the User that Identity does not define travels in `IdentityUser.attributes()` and
  `additionalProperties`. Identity stores and returns these values and never interprets them. The Volunteering
  compatibility layer uses them for `role`, `agencyId` and the legacy `status`.
- Mobile number is not assumed to be unique.
- A host joins the deletion of a User by registering a `UserDeletionParticipant` bean. A participant can remove
  its own data or refuse the deletion.
- Every default bean is `@ConditionalOnMissingBean`; a host or another module can supply its own
  `IdentityCapability` or `AccountProvisioner`.

## Properties (unchanged from the time this code lived in Volunteering)

`rc.service.base-url`, `rc.fetch.start`, `rc.fetch.window-size`, `rc.fetch.max-requests`,
`user.cache.refresh-interval-ms`, `keycloak.admin.url`, `keycloak.admin.realm`, `keycloak.admin.client-id`,
`keycloak.admin.client-secret`.

New (both optional): `identity.flyway.enabled` (default `true`), `identity.flyway.create-schema` (default `true`).

## Database

The module owns one PostgreSQL schema and migrates it with its own Flyway.

| Item | Value |
|---|---|
| Schema | `identity`. Fixed in code, not configurable. **Never rename it** after a deployment has migrated it. |
| History table | `identity.flyway_schema_history` |
| Scripts | `classpath:db/identity/migration` (outside `db/migration`, so a host's own Flyway never picks them up) |
| Host schema | The `public` schema is not read or changed. No baseline. Flyway `clean` is disabled. |
| Tables today | None. IdentityMapping tables arrive in issue #110 as new versioned scripts. |

Ordering: the migration runs before the host's JPA `EntityManagerFactory` starts, so Hibernate validation of the
host schema is unaffected.

### Required privileges

- Default (`identity.flyway.create-schema=true`): the application role needs `CREATE` on the database (to create
  the schema) and then owns it.
- Restricted production deployment: a DBA pre-creates the schema and the application role only owns it:

  ```sql
  CREATE SCHEMA identity AUTHORIZATION <application_role>;
  ```

  and the application sets `identity.flyway.create-schema=false`. The role then needs no `CREATE` on the database.
  Later versions of the module need `CREATE`, `USAGE` on the `identity` schema only.
- Without either, startup fails with a clear Flyway error and changes nothing.

### Hosts that run their own Flyway

Spring Boot's Flyway auto-configuration backs off when the module's `Flyway` bean exists, so the host's own Flyway
setup must declare its own `Flyway` bean (schema and history table different from the above) if it needs one.

## Tests

`./gradlew :identity:test`. The PostgreSQL migration tests use Testcontainers and are skipped when Docker is
unavailable.
