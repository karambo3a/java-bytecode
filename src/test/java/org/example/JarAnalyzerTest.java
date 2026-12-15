package org.example;

import org.example.analysis.JarAnalyzer;
import org.example.analysis.Report;
import org.example.analysis.Report.Abc;
import org.example.analysis.Report.ClassMetrics;
import org.example.analysis.Report.InterfaceMetrics;
import org.example.analysis.Report.ProjectMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JarAnalyzerTest {
    @TempDir Path temporary;

    private JarFixtures fixtures() {
        return new JarFixtures(temporary);
    }

    @Test
    void reportsDeclaredFieldsOverridesAndClassHierarchyWithoutAveragingInterfaces() throws Exception {
        Report actual = analyze(fixtures().compile("""
                interface Contract { int CONSTANT = 42; void work(); }
                abstract class Base { int instance; static int shared; public abstract void work(); }
                abstract class Middle extends Base implements Contract {}
                class Leaf extends Middle {
                    int own;
                    public void work() {}
                    public void work(int argument) {}
                }
                """));
        var expectedProject = new ProjectMetrics(3, 2, 1.0, 0.3333333333333333, 1.0, 0, 3, 0);
        var expectedClasses = Set.of(
                new ClassMetrics("Base", 0, 0, 2, 0, 1, 0),
                new ClassMetrics("Middle", 1, 0, 0, 0, 1, 0),
                new ClassMetrics("Leaf", 2, 1, 1, 0, 1, 0));
        assertEquals(expectedProject, actual.project());
        assertEquals(expectedClasses, Set.copyOf(actual.classes()));
        assertEquals(List.of(new InterfaceMetrics("Contract", 0, 0, 0)), actual.interfaces());
    }

    @Test
    void missingAncestorsAreNotResolvedFromOutsideTheArchive() throws Exception {
        Path input = fixtures().compile(Map.of("Project.java", """
                class Dependency { public void work() {} }
                class Child extends Dependency {
                    public void work() {}
                    public String toString() { return "child"; }
                }
                """), name -> name.equals("Child.class"));
        Report actual = analyze(input);
        var expected = new ClassMetrics("Child", 0, 0, 0, 0, 1, 0);
        assertEquals(List.of(expected), actual.classes());
        assertEquals(new ProjectMetrics(1, 0, 0, 0, 0, 0, 1, 0), actual.project());
    }

    @Test
    void archiveOrderAndInterfaceDiamondDoNotChangeResultsOrDuplicateOverrides() throws Exception {
        Path input = fixtures().compile("""
                interface ZRoot { void work(); }
                interface Left extends ZRoot {}
                interface Right extends ZRoot {}
                abstract class ZBase implements Left, Right {}
                class AChild extends ZBase { public void work() {} }
                """);
        var entries = new ArrayList<>(fixtures().entries(input).entrySet());
        Collections.reverse(entries);
        Map<String, byte[]> reversed = new LinkedHashMap<>();
        entries.forEach(entry -> reversed.put(entry.getKey(), entry.getValue()));
        Report first = analyze(input);
        Report second = analyze(fixtures().jar(reversed));
        assertEquals(first.project(), second.project());
        assertEquals(new HashSet<>(first.classes()), new HashSet<>(second.classes()));
        assertEquals(new HashSet<>(first.interfaces()), new HashSet<>(second.interfaces()));
        assertEquals(new ClassMetrics("AChild", 1, 1, 0, 0, 1, 0), metrics(first, "AChild"));
    }

    @Test
    void honorsMethodAccessAndDoesNotCountOverloadsStaticOrPrivateMethods() throws Exception {
        Report actual = analyze(fixtures().compile(Map.of(
                "a/Parent.java", """
                        package a;
                        public class Parent {
                            void packageOnly() {}
                            protected void protectedMethod() {}
                            public void work() {}
                            public void overloaded(int value) {}
                            private void hidden() {}
                            public static void utility() {}
                        }
                        """,
                "a/SamePackage.java", """
                        package a;
                        public class SamePackage extends Parent { public void packageOnly() {} }
                        """,
                "b/OtherPackage.java", """
                        package b;
                        public class OtherPackage extends a.Parent {
                            public void packageOnly() {}
                            public void protectedMethod() {}
                            public void work() {}
                            public void overloaded(String value) {}
                            public void hidden() {}
                            public static void utility() {}
                        }
                        """)));
        assertEquals(new ClassMetrics("a.SamePackage", 1, 1, 0, 0, 1, 0), metrics(actual, "a.SamePackage"));
        assertEquals(new ClassMetrics("b.OtherPackage", 1, 2, 0, 0, 1, 0), metrics(actual, "b.OtherPackage"));
    }

    @Test
    void countsCovariantOverridesWithoutCountingTheirBridges() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Parent { public Object value() { return null; } }
                class Child extends Parent {
                    public String value() { return "child"; }
                }
                """));
        assertEquals(new ClassMetrics("Child", 1, 1, 0, 0, 2, 0), metrics(actual, "Child"));
        assertEquals(0.5, actual.project().averageOverriddenMethods());
    }

    @Test
    void countsGenericInterfaceImplementationWithCovariantReturn() throws Exception {
        Report actual = analyze(fixtures().compile("""
                interface Contract<T> { T value(); }
                class Implementation implements Contract<String> {
                    public String value() { return "value"; }
                }
                """));
        assertEquals(new ClassMetrics("Implementation", 0, 1, 0, 0, 2, 0),
                metrics(actual, "Implementation"));
        assertEquals(1.0, actual.project().averageOverriddenMethods());
    }

    @Test
    void countsGenericParameterImplementationWithoutCountingBridgeOrOverload() throws Exception {
        Report actual = analyze(fixtures().compile("""
                interface Contract<T> { void accept(T value); }
                class Implementation implements Contract<String> {
                    public void accept(String value) {}
                    public void accept(Integer value) {}
                }
                """));
        assertEquals(new ClassMetrics("Implementation", 0, 1, 0, 0, 2, 0),
                metrics(actual, "Implementation"));
        assertEquals(1.0, actual.project().averageOverriddenMethods());
    }

    @Test
    void countsGenericParameterOverrideThroughIntermediateClass() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Parent<T> { public void update(T value) {} }
                class Middle<T> extends Parent<T> {}
                class Child extends Middle<String> {
                    public void update(String value) {}
                }
                class Leaf extends Child {
                    public void update(String value) {}
                }
                """));
        assertEquals(new ClassMetrics("Child", 2, 1, 0, 0, 2, 0), metrics(actual, "Child"));
        assertEquals(new ClassMetrics("Leaf", 3, 1, 0, 0, 2, 0), metrics(actual, "Leaf"));
        assertEquals(0.5, actual.project().averageOverriddenMethods());
    }

    @Test
    void excludesCompilerGeneratedBridgeButIncludesItsBytecodeInAbc() throws Exception {
        Report actual = analyze(fixtures().compile("""
                interface Contract<T> { T value(); }
                class Parent { public String value() { return "parent"; } }
                class Child extends Parent implements Contract<String> {
                    public String value() { return "child"; }
                }
                """));
        var expected = new ClassMetrics("Child", 1, 1, 0, 0, 2, 0);
        assertEquals(expected, metrics(actual, "Child"));
    }

    @Test
    void includesAbstractClassesEnumsRecordsAndCompilerGeneratedFields() throws Exception {
        Report actual = analyze(fixtures().compile("""
                abstract class Base { static int value; }
                enum Choice { FIRST, SECOND }
                record Pair(int left, int right) {}
                interface Marker {}
                @interface Tag {}
                """));
        assertEquals(3, actual.project().classCount());
        assertEquals(2, actual.interfaces().size());
        var expectedFields = Map.of("Base", 1, "Choice", 3, "Pair", 2);
        var actualFields = actual.classes().stream().collect(Collectors.toMap(ClassMetrics::name, ClassMetrics::fields));
        assertEquals(expectedFields, actualFields);
        assertEquals(2.0, actual.project().averageFields());
    }

    @Test
    void interfaceCodeContributesToProjectAbcWithoutAddingClasses() throws Exception {
        Report actual = analyze(fixtures().compile("""
                interface Contract {
                    static void helper() { System.gc(); }
                    default void work() { helper(); }
                }
                """));
        var expectedProject = new ProjectMetrics(0, 0, 0, 0, 0, 0, 2, 0);
        assertEquals(expectedProject, actual.project());
        assertEquals(List.of(), actual.classes());
        assertEquals(List.of(new InterfaceMetrics("Contract", 0, 2, 0)), actual.interfaces());
    }

    @Test
    void countsLocalAssignmentsInMethodsAndInitializersButNotIncrements() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Assignments {
                    static { int x = 0; x++; consume(x); }
                    Assignments() { int x = 0; x++; consume(x); }
                    static void consume(int x) {}
                    static double count(int value, Object ref) {
                        int i = value; long l = value; float f = value;
                        double d = value; Object alias = ref;
                        i++;
                        return i + l + f + d + (alias == null ? 0 : 1);
                    }
                }
                """));
        assertEquals(new Abc(7, 3, 1), actual.project().abc());
    }

    @Test
    void countsConstructorStaticVirtualInterfaceAndDynamicCalls() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Calls {
                    static String invoke(Object value, Runnable task) {
                        task.run();
                        return value.toString() + System.nanoTime();
                    }
                }
                """));
        assertEquals(new Abc(0, 5, 0), actual.project().abc());
    }

    @Test
    void countsConditionsAndEachSwitchOnceButNotLoopBackJumps() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Conditions {
                    static int loop(int n) {
                        int result = 0;
                        for (int i = 0; i < n; i++) { result += i; }
                        return result;
                    }
                    static int dense(int n) {
                        switch (n) { case 0: return 0; case 1: return 1; case 2: return 2; default: return -1; }
                    }
                    static int sparse(int n, Object ref) {
                        if (ref == null) { return -1; }
                        switch (n) { case 1: return 1; case 100: return 2; default: return 0; }
                    }
                }
                """));
        assertEquals(new Abc(3, 1, 4), actual.project().abc());
    }

    @Test
    void ignoresFieldAndArrayWritesForTheAssignmentMetric() throws Exception {
        Report actual = analyze(fixtures().compile("""
                class Writes {
                    static int shared; int instance;
                    void write(int[] values) { shared = 1; instance = 2; values[0] = 3; }
                }
                """));
        assertEquals(new Abc(0, 1, 0), actual.project().abc());
    }

    @Test
    void skipsMetadataVersionedEntriesAndNonClassResources() throws Exception {
        Path compiled = fixtures().compile(Map.of(
                "module-info.java", "module fixture {}",
                "fixture/package-info.java", "@Deprecated package fixture;",
                "fixture/Ordinary.java", "package fixture; public class Ordinary {}"));
        var entries = fixtures().entries(compiled);
        entries.put("META-INF/versions/17/fixture/Ordinary.class", entries.get("fixture/Ordinary.class"));
        entries.put("resource.txt", new byte[0]);
        var expected = new ClassMetrics("fixture.Ordinary", 0, 0, 0, 0, 1, 0);
        assertEquals(List.of(expected), analyze(fixtures().jar(entries)).classes());
        Report empty = analyze(fixtures().compile(Map.of("Empty.java", "class Empty {}"), name -> false));
        assertTrue(empty.classes().isEmpty());
        assertTrue(empty.interfaces().isEmpty());
        assertEquals(new ProjectMetrics(0, 0, 0, 0, 0, 0, 0, 0), empty.project());
    }

    @Test
    void rejectsDuplicateClassDeclarations() throws Exception {
        Path compiled = fixtures().compile("class Same {}");
        byte[] bytes = fixtures().entries(compiled).get("Same.class");
        assertThrows(IOException.class, () -> analyze(fixtures().jar(Map.of("one.class", bytes, "two.class", bytes))));
    }

    @Test
    void analyzerCanBeReusedAfterADuplicateClassError() throws Exception {
        var analyzer = new JarAnalyzer();
        Path first = fixtures().compile("class First { int field; }");
        Path second = fixtures().compile("class Second {}");
        Report original = analyze(analyzer, first);
        byte[] bytes = fixtures().entries(first).get("First.class");
        assertThrows(IOException.class, () -> analyze(analyzer, fixtures().jar(Map.of("one.class", bytes, "two.class", bytes))));
        Report reused = analyze(analyzer, second);
        Report fresh = analyze(second);
        assertEquals(fresh.project(), reused.project());
        assertEquals(fresh.classes(), reused.classes());
        assertEquals(List.of(new ClassMetrics("First", 0, 0, 1, 0, 1, 0)), original.classes());
    }

    private Report analyze(Path input) throws IOException {
        return analyze(new JarAnalyzer(), input);
    }

    private Report analyze(JarAnalyzer analyzer, Path input) throws IOException {
        try (var jar = new JarFile(input.toFile())) {
            return analyzer.analyze(jar);
        }
    }

    private static Report.ClassMetrics metrics(Report actual, String name) {
        return actual.classes().stream().filter(metrics -> metrics.name().equals(name)).findFirst().orElseThrow();
    }
}
