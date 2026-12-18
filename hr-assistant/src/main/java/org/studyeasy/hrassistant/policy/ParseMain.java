package org.studyeasy.hrassistant.policy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads one stored file and prints the chunks as JSON. Runs in its own JVM (a small heap, killed after a
 * time limit by {@link PolicyReading}), so a hostile or huge file ends with that process and never
 * touches the service. Arguments: path, kind, original file name.
 */
public final class ParseMain {

    private ParseMain() {}

    public static void main(String[] args) throws Exception {
        Object result;
        try {
            result = PolicyFiles.parse(Path.of(args[0]), args[1], args[2]);
        } catch (BadFile e) {
            result = Map.of("error", e.getMessage());
        } catch (Throwable e) { // any parser crash is a failed document, never a service crash
            result = Map.of("error", "This file could not be read (" + e.getClass().getSimpleName() + ").");
        }
        System.out.write(JsonMapper.builder().build().writeValueAsString(result).getBytes(StandardCharsets.UTF_8));
        System.out.flush();
        System.exit(0);
    }
}
