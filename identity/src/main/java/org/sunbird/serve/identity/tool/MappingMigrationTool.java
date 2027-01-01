package org.sunbird.serve.identity.tool;

import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.sunbird.serve.identity.internal.KeycloakAccountReader;
import org.sunbird.serve.identity.internal.JdbcIdentityMappingStore;
import org.sunbird.serve.identity.internal.MappingMigration;
import org.sunbird.serve.identity.internal.MigrationApprovals;
import org.sunbird.serve.identity.internal.MigrationReport;
import org.sunbird.serve.identity.internal.MigrationReportWriter;
import org.sunbird.serve.identity.internal.RcRegistryUsers;
import org.sunbird.serve.identity.internal.RcUserClient;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

/**
 * Command line entry point of the IdentityMapping migration. It is a separate program, never started by the
 * application, and it does not run database migrations.
 *
 * <pre>
 *   --mode dry-run  --issuer &lt;iss&gt; --out &lt;dir&gt;
 *   --mode apply    --issuer &lt;iss&gt; --out &lt;dir&gt; --approvals &lt;file&gt;
 * </pre>
 * Connections come from the environment: RC_SERVICE_URL, KEYCLOAK_URL, KEYCLOAK_REALM,
 * KEYCLOAK_ADMIN_CLIENT_ID, KEYCLOAK_ADMIN_CLIENT_SECRET, DB_URL, DB_USERNAME, DB_PASSWORD.
 * The dry run opens the database with a read-only session. Nothing is printed except counts.
 */
public final class MappingMigrationTool {

    private MappingMigrationTool() {
    }

    public static void main(String[] args) throws Exception {
        System.exit(run(args, System::getenv));
    }

    /** Runs the tool and returns the process exit code: 0 ok, 1 if any pair failed, 2 for bad usage. */
    public static int run(String[] args, Function<String, String> env) throws Exception {
        Map<String, String> a = parse(args);
        String mode = a.get("mode");
        if (mode == null || a.get("issuer") == null || a.get("out") == null
                || (mode.equals("apply") && a.get("approvals") == null)
                || !(mode.equals("dry-run") || mode.equals("apply"))) {
            System.err.println("Usage: --mode dry-run|apply --issuer <iss> --out <dir> [--approvals <file>]");
            return 2;
        }
        Path out = MigrationReportWriter.assertOutsideGit(Path.of(a.get("out")));

        boolean apply = mode.equals("apply");
        DriverManagerDataSource ds = new DriverManagerDataSource(env(env, "DB_URL"), env(env, "DB_USERNAME"), env(env, "DB_PASSWORD"));
        if (!apply) {
            Properties p = new Properties();
            p.setProperty("options", "-c default_transaction_read_only=on");
            ds.setConnectionProperties(p);
        }
        RcUserClient rc = new RcUserClient(env(env, "RC_SERVICE_URL"), "2023-08-01T00:00:00Z", 2000, 500, false);
        RcRegistryUsers registry = new RcRegistryUsers(rc);
        JdbcIdentityMappingStore store = new JdbcIdentityMappingStore(ds, id -> registry.find(id).isPresent());
        KeycloakAccountReader keycloak = new KeycloakAccountReader(env(env, "KEYCLOAK_URL"), env(env, "KEYCLOAK_REALM"),
                env(env, "KEYCLOAK_ADMIN_CLIENT_ID"), env(env, "KEYCLOAK_ADMIN_CLIENT_SECRET"));

        MappingMigration migration = new MappingMigration(a.get("issuer"), keycloak, registry, store, apply ? store : null);
        MigrationReportWriter writer = new MigrationReportWriter();
        MigrationReport report;
        if (apply) {
            MigrationApprovals approvals = MigrationReportWriter.readApprovals(Path.of(a.get("approvals")));
            report = migration.apply(approvals);
        } else {
            report = migration.dryRun();
            writer.writeApprovalTemplate(out, report.runId(), MappingMigration.template(report));
        }
        Path file = writer.writeReport(out, report);
        System.out.println("Run " + report.runId() + " (" + mode + ") wrote " + file);
        report.summary().forEach((k, v) -> System.out.println("  " + k + ": " + v));
        boolean failed = report.summary().getOrDefault("FAILED", 0L) > 0;
        return failed ? 1 : 0;
    }

    private static Map<String, String> parse(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (args[i].startsWith("--")) {
                m.put(args[i].substring(2), args[i + 1]);
            }
        }
        return m;
    }

    private static String env(Function<String, String> env, String name) {
        String v = env.apply(name);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is required");
        }
        return v;
    }
}