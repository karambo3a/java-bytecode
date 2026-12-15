package org.example;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

final class JarFixtures {
    private final Path root;

    JarFixtures(Path root) {
        this.root = root;
    }

    Path compile(String source) throws IOException {
        return compile(Map.of("Project.java", source));
    }

    Path compile(Map<String, String> sources) throws IOException {
        return compile(sources, name -> true);
    }

    Path compile(Map<String, String> sources, Predicate<String> include) throws IOException {
        Path directory = Files.createTempDirectory(root, "compile-");
        Path output = Files.createDirectory(directory.resolve("classes"));
        List<String> args = new ArrayList<>(List.of(
                "--release", "17", "-encoding", "UTF-8", "-d", output.toString()));
        for (var source : sources.entrySet()) {
            Path file = directory.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
            args.add(file.toString());
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Fixture compilation requires a JDK");
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(0, compiler.run(null, diagnostics, diagnostics, args.toArray(String[]::new)),
                diagnostics.toString(StandardCharsets.UTF_8));

        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (var files = Files.walk(output)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                String name = output.relativize(file).toString().replace('\\', '/');
                if (name.endsWith(".class") && include.test(name)) {
                    entries.put(name, Files.readAllBytes(file));
                }
            }
        }
        return jar(entries);
    }

    Path jar(Map<String, byte[]> entries) throws IOException {
        Path file = Files.createTempFile(root, "project-", ".jar");
        try (var output = new JarOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
        return file;
    }

    Map<String, byte[]> entries(Path archive) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (var jar = new JarFile(archive.toFile())) {
            var enumeration = jar.entries();
            while (enumeration.hasMoreElements()) {
                var entry = enumeration.nextElement();
                try (var stream = jar.getInputStream(entry)) {
                    entries.put(entry.getName(), stream.readAllBytes());
                }
            }
        }
        return entries;
    }
}
