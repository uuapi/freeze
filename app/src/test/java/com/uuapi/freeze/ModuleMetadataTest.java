package com.uuapi.freeze;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Guards the two files that make the framework load the module at all.
 *
 * <p>They are not compiled, so a rename of the entry class or a typo in a property key produces an
 * APK that installs cleanly and silently does nothing - the worst possible failure for a module.
 * These assertions run on every pull request.
 *
 * <p>The paths are resolved relative to the module directory, which is the working directory Gradle
 * uses for unit tests.
 */
public final class ModuleMetadataTest {

    private static final String ENTRY_CLASS = "com.uuapi.freeze.ModuleMain";

    private static File resolve(String relative) {
        File file = new File(relative);
        if (file.exists()) {
            return file;
        }
        // When the working directory is the repository root instead of the module.
        return new File("app/" + relative);
    }

    private static File metadata(String name) {
        return resolve("src/main/resources/META-INF/xposed/" + name);
    }

    @Test
    public void declaresTheEntryClassExactlyOnce() throws IOException {
        File list = metadata("java_init.list");
        assertTrue("java_init.list is missing at " + list.getAbsolutePath(), list.exists());

        String content = new String(Files.readAllBytes(list.toPath()), StandardCharsets.UTF_8);
        String[] lines = content.split("\\R");
        int entries = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            entries++;
            assertEquals(ENTRY_CLASS, trimmed);
        }
        assertEquals("java_init.list must name exactly one entry class", 1, entries);
    }

    @Test
    public void entryClassExistsInTheSources() {
        File source = resolve("src/main/java/" + ENTRY_CLASS.replace('.', '/') + ".java");
        assertTrue("entry class source is missing: " + source.getAbsolutePath(), source.exists());
    }

    @Test
    public void entryClassIsPublic() throws IOException {
        // A package-private entry class cannot be instantiated by the framework.
        File source = resolve("src/main/java/" + ENTRY_CLASS.replace('.', '/') + ".java");
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        assertTrue("entry class must be public",
                text.contains("public class " + simpleName() + " ")
                        || text.contains("public final class " + simpleName() + " "));
    }

    private static String simpleName() {
        return ENTRY_CLASS.substring(ENTRY_CLASS.lastIndexOf('.') + 1);
    }

    @Test
    public void declaresConsistentApiVersions() throws IOException {
        Map<String, String> properties = properties();
        int min = integer(properties, "minApiVersion");
        int target = integer(properties, "targetApiVersion");

        assertTrue("minApiVersion must be positive, was " + min, min > 0);
        assertTrue("minApiVersion " + min + " must not exceed targetApiVersion " + target, min <= target);
        // The module only uses Chain#getArg/getArgs/getThisObject/proceed and XposedModule callbacks,
        // all of which exist at API 101; claiming a higher minimum would exclude working frameworks.
        assertTrue("targetApiVersion must be at least 101, was " + target, target >= 101);
    }

    @Test
    public void declaresScopeAndProp() throws IOException {
        Map<String, String> properties = properties();
        assertTrue("staticScope is required", properties.containsKey("staticScope"));
        assertFalse("this module must not declare a static scope",
                Boolean.parseBoolean(properties.get("staticScope")));
    }

    private static Map<String, String> properties() throws IOException {
        File file = metadata("module.prop");
        assertTrue("module.prop is missing at " + file.getAbsolutePath(), file.exists());

        Map<String, String> values = new LinkedHashMap<>();
        for (String line : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                .split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            assertTrue("module.prop line is not key=value: " + trimmed, equals > 0);
            values.put(trimmed.substring(0, equals).trim(), trimmed.substring(equals + 1).trim());
        }
        return values;
    }

    private static int integer(Map<String, String> values, String key) {
        String value = values.get(key);
        assertTrue(key + " is missing from module.prop", value != null);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new AssertionError(key + " is not an integer: " + value);
        }
    }
}
