package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.SseClient;
import com.snoworca.naruserve.spi.ServerSettings;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.NullMarked;
import org.junit.Assert;

/** Small helpers the tests of every module repeat: settings, header lists, the SSE end cause and the request id mask. */
@NullMarked
public final class TestSupport {
    private TestSupport() {
    }

    /** Settings with the documented defaults, a recording logger and the fixed renderer {@code {}}; port and address are the caller's. */
    public static ServerSettings.Builder settings() {
        return ServerSettings.builder().logger(new RecordingLogger()).errorRenderer(status -> "{}");
    }

    /** Header name and value pairs as an entry list, in order. */
    public static List<Map.Entry<String, String>> headers(String... pairs) {
        List<Map.Entry<String, String>> out = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.add(new SimpleImmutableEntry<>(pairs[i], pairs[i + 1]));
        }
        return out;
    }

    /** The end reason the core recorded for {@code c}, read reflectively since the client class is internal. */
    public static String cause(SseClient c) throws Exception {
        Method m = c.getClass().getDeclaredMethod("cause");
        m.setAccessible(true);
        return (String) m.invoke(c);
    }

    /** {@code body} with the random request id of a standard error body replaced by {@code *}. */
    public static String maskRequestId(String body) {
        return body.replaceAll("\"requestId\":\"[^\"]*\"", "\"requestId\":\"*\"");
    }

    /** The major version in the class file of {@code type}: 52 is Java 8. */
    public static int classFileMajorVersion(Class<?> type) throws IOException {
        String name = type.getName();
        return classFileMajorVersion(name,
                type.getResourceAsStream(name.substring(name.lastIndexOf('.') + 1) + ".class"));
    }

    /** The major version in {@code classFile}, which is closed; anything else fails the test, naming {@code name}. */
    public static int classFileMajorVersion(String name, InputStream classFile) throws IOException {
        try (DataInputStream in = new DataInputStream(classFile)) {
            Assert.assertEquals("the magic number of the class file " + name, 0xCAFEBABE, in.readInt());
            in.readUnsignedShort(); // minor version
            return in.readUnsignedShort();
        }
    }

    /** Throws {@code failure} without declaring it, as a Kotlin lambda may do with a checked exception. */
    @SuppressWarnings("unchecked")
    public static <T extends Throwable> void raise(Throwable failure) throws T {
        throw (T) failure;
    }

    /** The value of every instance field {@code target}'s class declares, to show that a refused call changed none. */
    public static java.util.Map<String, Object> fieldsOf(Object target) throws IllegalAccessException {
        java.util.Map<String, Object> values = new java.util.TreeMap<>();
        for (java.lang.reflect.Field f : target.getClass().getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                Object value = f.get(target);
                values.put(f.getName(), f.getType().isPrimitive() ? value : System.identityHashCode(value));
            }
        }
        return values;
    }
}
