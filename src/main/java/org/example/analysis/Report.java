package org.example.analysis;

import java.io.PrintStream;
import java.util.List;
import java.util.stream.Stream;

public record Report(
        String jar,
        ProjectMetrics project,
        List<ClassMetrics> classes,
        List<InterfaceMetrics> interfaces
) {
    public Report(String jar, List<? extends TypeMetrics> metrics) {
        this(jar,
                metrics.stream().filter(ClassMetrics.class::isInstance).map(ClassMetrics.class::cast).toList(),
                metrics.stream().filter(InterfaceMetrics.class::isInstance).map(InterfaceMetrics.class::cast).toList()
        );
    }

    public Report(String jar, List<ClassMetrics> classes, List<InterfaceMetrics> interfaces) {
        this(jar, summarize(classes, interfaces), classes, interfaces);
    }

    public Report {
        classes = List.copyOf(classes);
        interfaces = List.copyOf(interfaces);
    }

    public record Abc(long assignments, long branches, long conditions, double value) {
        public Abc(long assignments, long branches, long conditions) {
            this(assignments, branches, conditions,
                    Math.hypot(Math.hypot(assignments, branches), conditions));
        }

        public List<?> print() {
            return List.of(assignments, branches, conditions, value);
        }

        public void printSummary(PrintStream out) {
            out.printf("A=%d B=%d C=%d ABC=%.6f%n", assignments, branches, conditions, value);
        }
    }

    public sealed interface TypeMetrics permits ClassMetrics, InterfaceMetrics {
        String name();

        Abc abc();

        List<?> print();
    }

    public record ClassMetrics(
            String name,
            int inheritanceDepth,
            int overriddenMethods,
            int fields,
            Abc abc
    ) implements TypeMetrics {
        public ClassMetrics(String name, int inheritanceDepth, int overriddenMethods, int fields,
                            long assignments, long branches, long conditions) {
            this(name, inheritanceDepth, overriddenMethods, fields, new Abc(assignments, branches, conditions));
        }

        @Override
        public List<?> print() {
            return Stream.concat(List.of(name, inheritanceDepth, overriddenMethods, fields).stream(), abc.print().stream()).toList();
        }
    }

    public record InterfaceMetrics(String name, Abc abc) implements TypeMetrics {
        public InterfaceMetrics(String name, long assignments, long branches, long conditions) {
            this(name, new Abc(assignments, branches, conditions));
        }

        @Override
        public List<?> print() {
            return Stream.concat(List.of(name + " (interface)", "", "", "").stream(), abc.print().stream()).toList();
        }
    }

    public record ProjectMetrics(
            int classCount,
            int maxInheritanceDepth,
            double averageInheritanceDepth,
            double averageOverriddenMethods,
            double averageFields,
            Abc abc
    ) {
        public ProjectMetrics(int classCount, int maxInheritanceDepth, double averageInheritanceDepth,
                              double averageOverriddenMethods, double averageFields,
                              long assignments, long branches, long conditions) {
            this(classCount, maxInheritanceDepth, averageInheritanceDepth, averageOverriddenMethods,
                    averageFields, new Abc(assignments, branches, conditions));
        }

        public void print(PrintStream out) {
            out.printf(
                    """
                                Classes: %d
                                Maximum inheritance depth: %d
                                Average inheritance depth: %.6f
                                Average overridden methods: %.6f
                                Average fields: %.6f
                            """,
                    classCount, maxInheritanceDepth, averageInheritanceDepth, averageOverriddenMethods, averageFields
            );
            abc.printSummary(out);
        }
    }

    private static ProjectMetrics summarize(List<ClassMetrics> classes,
                                            List<InterfaceMetrics> interfaces) {
        var abc = Stream.concat(
                classes.stream().map(ClassMetrics::abc),
                interfaces.stream().map(InterfaceMetrics::abc)
        ).toList();
        return new ProjectMetrics(
                classes.size(),
                classes.stream().mapToInt(ClassMetrics::inheritanceDepth).max().orElse(0),
                classes.stream().mapToInt(ClassMetrics::inheritanceDepth).average().orElse(0),
                classes.stream().mapToInt(ClassMetrics::overriddenMethods).average().orElse(0),
                classes.stream().mapToInt(ClassMetrics::fields).average().orElse(0),
                new Abc(
                        abc.stream().mapToLong(Abc::assignments).sum(),
                        abc.stream().mapToLong(Abc::branches).sum(),
                        abc.stream().mapToLong(Abc::conditions).sum()
                )
        );
    }

    public void print(PrintStream out) {
        out.println("JAR: " + jar);
        project.print(out);
        out.println();

        var rows = new java.util.ArrayList<List<String>>();
        rows.add(List.of(
                "Class", "Depth", "Overrides", "Fields", "A", "B", "C", "ABC"
        ));

        Stream.concat(classes.stream(), interfaces.stream())
                .map(TypeMetrics::print)
                .map(row -> row.stream().map(value -> {
                    if (value instanceof Double number) {
                        return String.format(java.util.Locale.ROOT, "%f", number);
                    }
                    return value.toString().isEmpty() ? "-" : value.toString();
                }).toList())
                .forEach(rows::add);

        int[] widths = new int[8];
        for (var row : rows) {
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(widths[i], row.get(i).length());
            }
        }

        String format = "%-" + widths[0] + "s";
        for (int i = 1; i < widths.length; i++) {
            format += "  %" + widths[i] + "s";
        }
        format += "%n";

        for (var row : rows) {
            out.printf(java.util.Locale.ROOT, format, row.toArray());
        }
    }
}
