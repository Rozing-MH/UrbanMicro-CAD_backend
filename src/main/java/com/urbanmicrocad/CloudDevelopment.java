package com.urbanmicrocad;

import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/** Opt-in Windows workspace configuration for the IDEA and command-line main entry point. */
final class CloudDevelopment {
    private CloudDevelopment() {}

    static void configure(ConfigurableEnvironment env, Path cwd) {
        var profiles = Arrays.asList(env.getActiveProfiles());
        boolean explicit = profiles.contains("cloud");
        if (!profiles.isEmpty() && !explicit) return;
        if (explicit && profiles.size() != 1) {
            throw new IllegalStateException("Run cloud as a standalone profile");
        }
        Path root = Files.isDirectory(cwd.resolve("Backend")) ? cwd : cwd.getParent();
        Path dir = root == null ? null : root.resolve(".local/cloud");
        if (!explicit && (dir == null || Files.notExists(dir))) return;
        if (dir == null || !Files.isDirectory(dir)) {
            throw new IllegalStateException("Missing .local/cloud workspace configuration");
        }
        try {
            var properties = unlock(dir.resolve("connection.dpapi"));
            Path cert = dir.resolve("root.crt");
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(cert)));
            if (!digest.equalsIgnoreCase(properties.getProperty("caSha256"))) {
                throw new IllegalStateException("Cloud CA changed");
            }
            apply(env, properties, cert);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Cloud startup interrupted");
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot load .local/cloud with the current Windows account", e);
        }
    }

    // The encrypted file also binds the credentials to the intended TLS host and CA.
    private static Properties unlock(Path file) throws IOException, InterruptedException {
        if (!Files.isRegularFile(file)) throw new IOException("Missing connection.dpapi");
        Path shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var builder = new ProcessBuilder(shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", """
                $ErrorActionPreference = 'Stop'
                Add-Type -AssemblyName System.Security
                $blob = [IO.File]::ReadAllBytes($env:URBANMICRO_CLOUD_FILE)
                $data = [Security.Cryptography.ProtectedData]::Unprotect($blob,$null,'CurrentUser')
                [Console]::OpenStandardOutput().Write($data,0,$data.Length)
                """);
        builder.environment().put("URBANMICRO_CLOUD_FILE", file.toString());
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process child = builder.start();
        try {
            if (!child.waitFor(15, TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw new IOException("Cannot unlock cloud settings");
            }
            try (var stream = child.getInputStream()) {
                var properties = new Properties();
                properties.load(stream);
                return properties;
            }
        } finally {
            child.destroyForcibly();
        }
    }

    static void apply(ConfigurableEnvironment env, Properties settings, Path cert) {
        String host = settings.getProperty("pool", "");
        String project = settings.getProperty("project", "");
        String password = settings.getProperty("password", "");
        String jwt = settings.getProperty("jwt", "");
        if (!host.matches("aws-\\d+-[a-z0-9-]+\\.pooler\\.supabase\\.com") || !project.matches("[a-z0-9]{20}")
                || !password.matches("[A-F0-9]{64}") || !jwt.matches("[A-F0-9]{96}")) {
            throw new IllegalStateException("Invalid cloud settings");
        }
        String ca = URLEncoder.encode(cert.toString().replace('\\', '/'), StandardCharsets.UTF_8);
        String url = "jdbc:postgresql://" + host + ":6543/postgres?sslmode=verify-full&sslrootcert=" + ca
                + "&prepareThreshold=0&ApplicationName=UrbanMicro-Dev&connectTimeout=12&socketTimeout=45&tcpKeepAlive=true";
        env.getPropertySources().addFirst(new MapPropertySource("cloudDevelopment", Map.ofEntries(
                Map.entry("spring.datasource.url", url),
                Map.entry("spring.datasource.username", "urbanmicro_manual." + project),
                Map.entry("spring.datasource.password", password),
                Map.entry("spring.datasource.hikari.maximum-pool-size", 4),
                Map.entry("spring.datasource.hikari.minimum-idle", 1),
                Map.entry("app.jwt.secret", jwt),
                Map.entry("server.address", "127.0.0.1"),
                Map.entry("server.port", 58439),
                Map.entry("app.cors.allowed-origins", "http://127.0.0.1:5177"),
                Map.entry("springdoc.api-docs.enabled", false),
                Map.entry("springdoc.swagger-ui.enabled", false),
                Map.entry("management.endpoint.health.show-components", "always"),
                Map.entry("app.cloud-development", true))));
    }
}
