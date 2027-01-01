package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.stream.Collectors;

/**
 * Writes migration reports. Reports describe real accounts, so the writer refuses to write inside a Git
 * working tree. Emails are masked. Files are readable by the owner only where the file system supports it.
 */
public class MigrationReportWriter {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public static Path assertOutsideGit(Path directory) {
        Path p = directory.toAbsolutePath().normalize();
        for (Path d = p; d != null; d = d.getParent()) {
            if (Files.exists(d.resolve(".git"))) {
                throw new IllegalArgumentException("Refusing to write reports inside a Git working tree: " + d);
            }
        }
        return p;
    }

    public Path writeReport(Path directory, MigrationReport report) throws IOException {
        Path dir = prepare(directory);
        Path json = dir.resolve("report-" + report.mode() + "-" + report.runId() + ".json");
        Files.writeString(json, JSON.writeValueAsString(report), StandardCharsets.UTF_8);
        restrict(json);
        Path csv = dir.resolve("report-" + report.mode() + "-" + report.runId() + ".csv");
        String rows = report.items().stream()
                .map(i -> String.join(",", q(i.classification()), q(i.keycloakId()), q(i.userId()), q(i.maskedEmail()), q(i.note())))
                .collect(Collectors.joining("\n"));
        Files.writeString(csv, "classification,keycloakId,userId,maskedEmail,note\n" + rows + "\n", StandardCharsets.UTF_8);
        restrict(csv);
        return json;
    }

    public Path writeApprovalTemplate(Path directory, String runId, MigrationApprovals template) throws IOException {
        Path dir = prepare(directory);
        Path file = dir.resolve("approvals-template-" + runId + ".json");
        Files.writeString(file, JSON.writeValueAsString(template), StandardCharsets.UTF_8);
        restrict(file);
        return file;
    }

    public static MigrationApprovals readApprovals(Path file) throws IOException {
        return new ObjectMapper().readValue(Files.readString(file, StandardCharsets.UTF_8), MigrationApprovals.class);
    }

    private Path prepare(Path directory) throws IOException {
        Path dir = assertOutsideGit(directory);
        Files.createDirectories(dir);
        return dir;
    }

    private static void restrict(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system: rely on the directory's permissions
        }
    }

    private static String q(String v) {
        return v == null ? "" : "\"" + v.replace("\"", "\"\"") + "\"";
    }
}