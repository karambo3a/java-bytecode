package org.example.analysis;

import org.objectweb.asm.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.Stream;

public final class JarAnalyzer {
    private final Map<String, ClassInfo> types = new TreeMap<>();

    public Report analyze(JarFile jar) throws IOException {
        types.clear();
        var entries = jar.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory() || !name.endsWith(".class")
                    || name.startsWith("META-INF/versions/")
                    || name.equals("module-info.class") || name.endsWith("/module-info.class")
                    || name.equals("package-info.class") || name.endsWith("/package-info.class")) {
                continue;
            }
            try (var stream = jar.getInputStream(entry)) {
                ClassInfo info = new ClassInfo();
                new ClassReader(stream).accept(info, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                if (is(info.access, Opcodes.ACC_MODULE) || info.name.equals("package-info")
                        || info.name.endsWith("/package-info")) {
                    continue;
                }
                if (types.putIfAbsent(info.name, info) != null) {
                    throw new IOException("Duplicate class: " + info.name);
                }
            } catch (RuntimeException e) {
                throw new IOException("Cannot analyze entry " + name + ": " + e.getMessage(), e);
            }
        }

        for (ClassInfo type : topologicalOrder()) {
            calculateMetrics(type);
        }

        return new Report(
            Path.of(jar.getName()).getFileName().toString(),
            types.values().stream().map(type -> type.metrics).toList()
        );
    }

    private List<ClassInfo> topologicalOrder() throws IOException {
        List<ClassInfo> order = new ArrayList<>();
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (ClassInfo type : types.values()) {
            dfs(type, visiting, visited, order);
        }
        return order;
    }

    private void dfs(ClassInfo type, Set<String> visiting, Set<String> visited, List<ClassInfo> order) throws IOException {
        if (visited.contains(type.name)) {
            return;
        }
        if (!visiting.add(type.name)) {
            throw new IOException("Cyclic inheritance: " + type.name);
        }
        for (ClassInfo parent : type.parents().toList()) {
            dfs(parent, visiting, visited, order);
        }
        visiting.remove(type.name);
        visited.add(type.name);
        order.add(type);
    }

    private void calculateMetrics(ClassInfo type) {
        type.allMethods.clear();

        int depth = type.superName
                .filter(types::containsKey)
                .map(types::get)
                .map(ClassInfo::depth)
                .orElse(-1) + 1;


        type.parents()
                .flatMap(parent -> parent.allMethods.entrySet().stream())
                .forEach(
                        entry -> type.allMethods.computeIfAbsent(entry.getKey(), _ -> new HashSet<>()).addAll(entry.getValue())
                );
        var eligibleMethods = type.methods.stream().filter(MethodInfo::eligible).toList();
        int overriddenMethods = (int) eligibleMethods.stream()
                .filter(method -> method.signatures()
                        .flatMap(signature -> type.allMethods.getOrDefault(signature, Set.of()).stream())
                        .anyMatch(inherited -> inherited.accessibleFrom(type)))
                .count();
        type.setMetrics(depth, overriddenMethods);
        eligibleMethods.stream()
                .filter(method -> !is(method.access, Opcodes.ACC_FINAL))
                .forEach(
                    method -> method.signatures().forEach(
                            signature -> type.allMethods.computeIfAbsent(signature, key -> new HashSet<>()).add(method)
                        )
                );
    }

    private static boolean is(int access, int flag) {
        return (access & flag) != 0;
    }

    private record MethodInfo(ClassInfo owner, int access, String name, String descriptor) {
        private static String key(String name, String descriptor) {
            return name + descriptor;
        }

        private String key() {
            return key(name, descriptor);
        }

        String signature() {
            return name + descriptor.substring(0, descriptor.indexOf(')') + 1);
        }

        Stream<String> signatures() {
            return Stream.concat(Stream.of(signature()),
                    owner.bridgeSignatures.getOrDefault(key(), Set.of()).stream()).distinct();
        }

        boolean accessibleFrom(ClassInfo child) {
            return is(access, Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)
                    || owner.packageName().equals(child.packageName());
        }

        boolean eligible() {
            return !name.equals("<init>") && !name.equals("<clinit>")
                    && !is(access, Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE);
        }
    }

    private final class ClassInfo extends ClassVisitor {
        int access;
        String name;
        Optional<String> superName = Optional.empty();
        List<String> interfaces = List.of();
        final List<MethodInfo> methods = new ArrayList<>();
        final Map<String, Set<String>> bridgeSignatures = new HashMap<>();
        final Map<String, Set<MethodInfo>> allMethods = new HashMap<>();
        Report.TypeMetrics metrics;
        int fields;
        long assignments;
        long branches;
        long conditions;

        ClassInfo() {
            super(Opcodes.ASM9);
        }

        int depth() {
            return switch (metrics) {
                case Report.ClassMetrics classMetrics -> classMetrics.inheritanceDepth();
                case Report.InterfaceMetrics ignored -> throw new IllegalStateException(
                        "Inheritance depth is not defined for interface: " + prettyName());
            };
        }

        void setMetrics(int depth, int overriddenMethods) {
            var abc = new Report.Abc(assignments, branches, conditions);
            metrics = is(access, Opcodes.ACC_INTERFACE)
                    ? new Report.InterfaceMetrics(prettyName(), abc)
                    : new Report.ClassMetrics(prettyName(), depth, overriddenMethods, fields, abc);
        }

        String packageName() {
            int slash = name.lastIndexOf('/');
            return slash < 0 ? "" : name.substring(0, slash);
        }

        String prettyName() {
            return name.replace('/', '.');
        }

        Stream<ClassInfo> parents() {
            return Stream.concat(interfaces.stream(), superName.stream())
                .distinct()
                .filter(types::containsKey)
                .map(types::get);
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            this.access = access;
            this.name = name;
            this.superName = Optional.ofNullable(superName);
            this.interfaces = List.of(interfaces);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            fields++;
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            var method = new MethodInfo(this, access, name, descriptor);
            methods.add(method);
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitVarInsn(int opcode, int varIndex) {
                    if (opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE) {
                        assignments++;
                    }
                }

                @Override
                public void visitMethodInsn(int opcode, String owner, String name,
                                            String descriptor, boolean isInterface) {
                    branches++;
                    if (is(method.access, Opcodes.ACC_BRIDGE)
                            && owner.equals(ClassInfo.this.name) && name.equals(method.name)
                            && opcode != Opcodes.INVOKESTATIC) {
                        bridgeSignatures.computeIfAbsent(MethodInfo.key(name, descriptor), _ -> new HashSet<>())
                                .add(method.signature());
                    }
                }

                @Override
                public void visitInvokeDynamicInsn(String name, String descriptor,
                                                   Handle bootstrap, Object... arguments) {
                    branches++;
                }

                @Override
                public void visitJumpInsn(int opcode, Label label) {
                    if ((opcode >= Opcodes.IFEQ && opcode <= Opcodes.IF_ACMPNE)
                            || opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL) {
                        conditions++;
                    }
                }

                @Override
                public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
                    conditions++;
                }

                @Override
                public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
                    conditions++;
                }
            };
        }
    }
}
