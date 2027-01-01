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
| `api` | `IdentityCapability`, `IdentityUser` with `PersonDetails`, `ContactDetails`, `Address`, `AccountSpec`, `CreatedUser`, `AccountProvisioner`, `UserDeletionParticipant`, exceptions; for mappings `IdentityResolver`, `IdentityMappingAdmin`, `ExternalIdentity`, `Resolution`, `IdentityMapping`, `MappingEvent`, `MappingActor` |
| `internal` | default implementation: registry client, windowed fetcher, user snapshot, Keycloak provisioner |
| `config` | Spring Boot auto-configuration (`META-INF/spring/...AutoConfiguration.imports`) |
| `tool` | `MappingMigrationTool`, the operator-run migration of existing Users to IdentityMappings (see docs/IDENTITY_MAPPING.md) |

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
| Tables | `identity_mapping` and `identity_mapping_event` (V2, issue #110). See [docs/IDENTITY_MAPPING.md](docs/IDENTITY_MAPPING.md). |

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

## Transitional host attributes (not part of the canonical Identity model)

`IdentityUser.attributes()` exists only so that Volunteering can keep its legacy API while role, organisation
membership and the volunteer lifecycle still live on the registry's User record (`role`, `agencyId`, `status`).

- Identity never reads or interprets these values. Its own logic does not branch on them.
- They are **not authoritative for authorisation**. Authorisation comes from the access token.
- Writes are limited by a host-supplied `HostAttributePolicy` (an allow-list of keys). Without one, no attribute
  can be written. Keys starting with `os` (registry-managed, for example `osid`, `osOwner`) are always rejected.
- New Identity workflows (IdentityMapping #110, registration #111, mobile OTP #106, account activation #112)
  must not depend on them.
- They are removed as the owning modules take over: roles and organisation membership with the Hub (#112, Hub #23),
  the volunteer lifecycle status with Volunteering's own data. The policy bean and the attribute pass-through are
  deleted once the last key is gone.

## Logging

Normal operation logs no email, mobile number, names, passwords, tokens or registry payloads. The registry HTTP
client's wire logging (`identity.registry.wiretap`, default `false`) prints every request and response body at
DEBUG. Turn it on only for short, controlled diagnosis, together with
`logging.level.reactor.netty.http.client.HttpClient=DEBUG`, and switch it off again.

## Account creation sequence

`createUser` with an `AccountSpec` runs: duplicate check, account creation, the optional host step
(`afterAccountCreated`), registry User creation. If the host step or the registry creation fails, the account is
deleted again (best effort). This is the order the service used before the extraction.
## IdentityMapping

The module stores the trusted link between an authenticated identity (issuer and subject) and the canonical User ID.
Schema, lifecycle, contract, migration of existing Users, cutover and rollback, and what #111 needs are in
[docs/IDENTITY_MAPPING.md](docs/IDENTITY_MAPPING.md). There is no HTTP endpoint for mapping writes.