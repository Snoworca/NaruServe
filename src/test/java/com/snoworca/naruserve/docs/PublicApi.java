package com.snoworca.naruserve.docs;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads compiled classes without loading them, because some modules use types that are not on the class path of the
 * root tests. Gives the public API of a module and tells which classes use a part of it. A part is written as
 * {@code com/example/Type} or {@code com/example/Type.name(J)V}.
 */
final class PublicApi {

    private static final int SYNTHETIC = 0x1000;
    private static final Map<String, String> PRIMITIVES = new LinkedHashMap<>();

    static {
        String[] names = {"B", "byte", "C", "char", "D", "double", "F", "float", "I", "int", "J", "long", "S", "short",
            "Z", "boolean"};
        for (int i = 0; i < names.length; i += 2) {
            PRIMITIVES.put(names[i], names[i + 1]);
        }
    }

    /** One class file. */
    static final class Type {
        String name = "";
        int access;
        final List<String> supertypes = new ArrayList<>();
        /** {@code name + descriptor} to access flags, of fields and methods. */
        final Map<String, Integer> members = new LinkedHashMap<>();
        /** The classes and the {@code owner.name + descriptor} members that the code refers to. */
        final TreeSet<String> references = new TreeSet<>();
        /** {@code interface.name} of each lambda. */
        final TreeSet<String> lambdas = new TreeSet<>();
    }

    private PublicApi() {
    }

    /** The class files below {@code dirs} by class name; a directory that does not exist has none. */
    static Map<String, Type> read(File... dirs) throws IOException {
        Map<String, Type> types = new LinkedHashMap<>();
        for (File dir : dirs) {
            readInto(types, dir);
        }
        return types;
    }

    private static void readInto(Map<String, Type> types, File file) throws IOException {
        File[] files = file.listFiles();
        if (files != null) {
            for (File f : files) {
                readInto(types, f);
            }
        } else if (file.getName().endsWith(".class")) {
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                Type type = parse(new DataInputStream(in));
                types.put(type.name, type);
            }
        }
    }

    private static Type parse(DataInputStream in) throws IOException {
        in.readInt(); // magic
        in.readInt(); // version
        Object[] pool = new Object[in.readUnsignedShort()];
        for (int i = 1; i < pool.length; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1: pool[i] = in.readUTF(); break;
                case 3: case 4: in.readInt(); break;
                case 5: case 6: in.readLong(); i++; break;
                case 7: case 8: case 16: pool[i] = new int[] {tag, in.readUnsignedShort()}; break;
                case 9: case 10: case 11: case 12: case 18:
                    pool[i] = new int[] {tag, in.readUnsignedShort(), in.readUnsignedShort()};
                    break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                default: throw new IOException("constant pool tag " + tag);
            }
        }
        Type type = new Type();
        type.access = in.readUnsignedShort();
        type.name = name(pool, in.readUnsignedShort());
        int superclass = in.readUnsignedShort();
        if (superclass != 0) {
            type.supertypes.add(name(pool, superclass));
        }
        for (int n = in.readUnsignedShort(); n > 0; n--) {
            type.supertypes.add(name(pool, in.readUnsignedShort()));
        }
        for (int kind = 0; kind < 2; kind++) { // fields, then methods
            for (int n = in.readUnsignedShort(); n > 0; n--) {
                int access = in.readUnsignedShort();
                String member = (String) pool[in.readUnsignedShort()];
                String descriptor = (String) pool[in.readUnsignedShort()];
                type.members.put(kind == 0 ? member + ":" + descriptor : member + descriptor, access);
                for (int attributes = in.readUnsignedShort(); attributes > 0; attributes--) {
                    in.readUnsignedShort();
                    for (int left = in.readInt(); left > 0; ) {
                        left -= in.skipBytes(left);
                    }
                }
            }
        }
        readReferences(type, pool);
        return type;
    }

    private static void readReferences(Type type, Object[] pool) {
        for (int i = 1; i < pool.length; i++) {
            if (!(pool[i] instanceof int[])) {
                continue;
            }
            int[] entry = (int[]) pool[i];
            if (entry[0] == 7) {
                type.references.add(name(pool, i));
            } else if (entry[0] >= 9 && entry[0] <= 11) {
                int[] member = (int[]) pool[entry[2]];
                type.references.add(name(pool, entry[1]) + "." + pool[member[1]] + (entry[0] == 9 ? ":" : "")
                        + pool[member[2]]);
            } else if (entry[0] == 18) {
                int[] member = (int[]) pool[entry[2]];
                String descriptor = (String) pool[member[2]];
                String made = descriptor.substring(descriptor.indexOf(')') + 1);
                if (made.startsWith("L")) {
                    type.lambdas.add(made.substring(1, made.length() - 1) + "." + pool[member[1]]);
                }
            }
        }
    }

    private static String name(Object[] pool, int index) {
        return (String) pool[((int[]) pool[index])[1]];
    }

    /**
     * The public and protected types and members of {@code own}, without the packages named {@code internal} and
     * without members that a type of {@code all} above the declaring one has already.
     */
    static TreeSet<String> of(Map<String, Type> own, Map<String, Type> all) {
        TreeSet<String> api = new TreeSet<>();
        for (Type type : own.values()) {
            if (!isPublic(type.name, all)) {
                continue;
            }
            api.add(type.name);
            for (Map.Entry<String, Integer> member : type.members.entrySet()) {
                int access = member.getValue();
                if ((Modifier.isPublic(access) || Modifier.isProtected(access)) && (access & SYNTHETIC) == 0
                        && !member.getKey().startsWith("<clinit>") && !isInherited(type, member.getKey(), all)) {
                    api.add(type.name + "." + member.getKey());
                }
            }
        }
        return api;
    }

    private static boolean isPublic(String name, Map<String, Type> all) {
        if (name.contains("/internal/")) {
            return false;
        }
        for (int end = name.length(); end > 0; end = name.lastIndexOf('$', end - 1)) {
            Type type = all.get(name.substring(0, end));
            if (type != null && !Modifier.isPublic(type.access)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInherited(Type type, String member, Map<String, Type> all) {
        if (member.startsWith("<init>")) {
            return false;
        }
        String signature = member.substring(0, member.indexOf(')') + 1); // an override may narrow the return type
        for (String name : type.supertypes) {
            Type above = all.get(name);
            if (above == null) {
                continue;
            }
            for (String inherited : above.members.keySet()) {
                if (!signature.isEmpty() && inherited.startsWith(signature)) {
                    return true;
                }
            }
            if (isInherited(above, member, all)) {
                return true;
            }
        }
        return false;
    }

    /** The compiled main classes of every module, each source set directory below its module's name. */
    static Map<String, Map<String, Type>> modules(File root) throws IOException {
        Map<String, Map<String, Type>> modules = new TreeMap<>();
        for (File module : root.listFiles()) {
            File classes = new File(module, "build/classes");
            Map<String, Type> types = module.getName().startsWith("NaruServe")
                    ? read(new File(classes, "java/main"), new File(classes, "kotlin/main")) : new TreeMap<>();
            if (!types.isEmpty()) {
                modules.put(module.getName(), types);
            }
        }
        return modules;
    }

    /** The parts of the public API that the modules below {@code root} have and 0.12.0 did not have. */
    static TreeSet<String> addedSince012(File root) throws IOException {
        Map<String, Type> all = new LinkedHashMap<>();
        for (Map<String, Type> module : modules(root).values()) {
            all.putAll(module);
        }
        TreeSet<String> added = of(all, all);
        added.removeAll(Arrays.asList(
                ReadmeDocsTest.read("src/test/resources/release-readiness/public-api-0.12.0.txt").split("\n")));
        return added;
    }

    /** {@code part} as a guide writes it, such as {@code Response.file(ContentSource, String)}. */
    static String written(String part) {
        int dot = part.indexOf('.');
        String owner = simple(dot < 0 ? part : part.substring(0, dot));
        int open = part.indexOf('(');
        if (open < 0) {
            return dot < 0 ? owner : owner + part.substring(dot, part.indexOf(':'));
        }
        StringBuilder parameters = new StringBuilder();
        Matcher m = Pattern.compile("(\\[*)(?:L([^;]+);|([BCDFIJSZ]))").matcher(part.substring(open, part.indexOf(')')));
        while (m.find()) {
            parameters.append(parameters.length() == 0 ? "" : ", ")
                    .append(m.group(2) != null ? simple(m.group(2)) : PRIMITIVES.get(m.group(3)))
                    .append(m.group(1).isEmpty() ? "" : "...");
        }
        String name = part.substring(dot, open);
        return owner + (name.equals(".<init>") ? "" : name) + "(" + parameters + ")";
    }

    private static String simple(String type) {
        return type.substring(type.lastIndexOf('/') + 1).replace('$', '.');
    }

    /** Whether {@code name} is {@code type} or has it among its supertypes. */
    static boolean isA(String name, String type, Map<String, Type> all) {
        if (name.equals(type)) {
            return true;
        }
        Type known = all.get(name);
        if (known != null) {
            for (String above : known.supertypes) {
                if (isA(above, type, all)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether one of {@code users} names the type {@code part}, or calls the member {@code part}, also through a
     * subtype. An abstract method is also used by a class or a lambda that implements it.
     */
    static boolean isUsed(String part, Collection<Type> users, Map<String, Type> all) {
        int dot = part.indexOf('.');
        String owner = dot < 0 ? part : part.substring(0, dot);
        String member = part.substring(dot + 1);
        Type declaring = all.get(owner);
        Integer access = declaring == null ? null : declaring.members.get(member);
        boolean isAbstract = access != null && Modifier.isAbstract(access);
        for (Type user : users) {
            if (dot < 0 ? user.references.contains(owner) : calls(user, owner, member, all)
                    || isAbstract && implementsIt(user, owner, member, all)) {
                return true;
            }
        }
        return false;
    }

    private static boolean calls(Type user, String owner, String member, Map<String, Type> all) {
        for (String reference : user.references) {
            int dot = reference.indexOf('.');
            if (dot > 0 && reference.substring(dot + 1).equals(member)
                    && (member.startsWith("<init>") ? reference.substring(0, dot).equals(owner)
                            : isA(reference.substring(0, dot), owner, all))) {
                return true;
            }
        }
        return false;
    }

    private static boolean implementsIt(Type user, String owner, String member, Map<String, Type> all) {
        return user.members.containsKey(member) && isA(user.name, owner, all)
                || user.lambdas.contains(owner + "." + member.substring(0, member.indexOf('(')));
    }
}
