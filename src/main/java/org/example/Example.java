package org.example;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import org.example.analysis.JarAnalyzer;
import org.example.analysis.Report;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.jar.JarFile;

public final class Example {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private Example() {
    }

    static void main(String[] args) {
        System.exit(run(args));
    }

    public static int run(String[] args) {
        Path input;
        Path output;
        try {
            if (args.length < 1 || args.length > 2) {
                throw new IllegalArgumentException("Expected a JAR path and optional report path.");
            }
            input = Path.of(args[0]);
            if (input.getFileName() == null) {
                throw new IllegalArgumentException("Expected a JAR file.");
            }
            output = args.length == 2 ? Path.of(args[1])
                    : Path.of(input.getFileName() + ".report.json");
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            return 2;
        }

        try {
            if (!Files.isRegularFile(input)) {
                throw new IOException("Input is not a readable JAR file: " + input);
            }
            Report report;
            try (JarFile jar = new JarFile(input.toFile())) {
                report = new JarAnalyzer().analyze(jar);
            }
            writeJson(report, output, input);
            report.print(System.out);
            System.out.println("JSON report: " + output.toAbsolutePath().normalize());
            return 0;
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            System.err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private static void writeJson(Report report, Path output, Path input) throws IOException {
        Path target = output.toAbsolutePath().normalize();
        if (target.equals(input.toAbsolutePath().normalize())
                || (Files.exists(target) && Files.isSameFile(target, input))) {
            throw new IOException("Report output must differ from the input JAR.");
        }
        Path temporary = Files.createTempFile(target.getParent(), ".bytecode-report-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(report) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
