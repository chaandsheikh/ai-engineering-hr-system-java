package org.studyeasy.hrassistant.policy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a stored file in a separate JVM: a small heap and a time limit, so a crash, a huge file or an endless
 * loop in a parser ends with that process and the service goes on.
 */
@Component
public class PolicyReading {

    /** The message is shown to the publisher. */
    public static class ParseFailed extends RuntimeException {
        public ParseFailed(String message) {
            super(message);
        }
    }

    private static final int MAX_OUTPUT = 50_000_000;

    private final PolicySettings settings;
    private final JsonMapper json;

    public PolicyReading(PolicySettings settings, JsonMapper json) {
        this.settings = settings;
        this.json = json;
    }

    public ParseResult read(Path file, String kind, String fileName) {
        List<String> command = command(file, kind, fileName);
        Process process;
        try {
            process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close();
        } catch (IOException e) {
            throw new ParseFailed("This file could not be read.");
        }
        try {
            byte[] output = process.getInputStream().readNBytes(MAX_OUTPUT + 1);
            if (!process.waitFor(settings.parseTimeoutSeconds(), TimeUnit.SECONDS) || output.length > MAX_OUTPUT) {
                process.destroyForcibly();
                throw new ParseFailed("Reading this file took too long.");
            }
            return result(new String(output, StandardCharsets.UTF_8));
        } catch (IOException e) {
            process.destroyForcibly();
            throw new ParseFailed("This file could not be read.");
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new ParseFailed("This file could not be read.");
        }
    }

    private ParseResult result(String text) {
        JsonNode node;
        try {
            node = json.readTree(text);
        } catch (RuntimeException e) {
            throw new ParseFailed("This file could not be read.");
        }
        if (node == null || node.has("error")) {
            throw new ParseFailed(node == null ? "This file could not be read." : node.path("error").asString());
        }
        try {
            List<Chunk> chunks = new ArrayList<>();
            for (JsonNode c : node.path("chunks")) {
                chunks.add(new Chunk(c.path("text").asString(), c.path("path").asString(), c.path("title").asString(),
                        c.path("section").isNull() ? null : c.path("section").asString(),
                        c.path("page").isNull() ? null : c.path("page").asInt(),
                        json.convertValue(c.path("offices"), new TypeReference<List<String>>() {}),
                        c.path("suspicious").asBoolean()));
            }
            return new ParseResult(chunks,
                    json.convertValue(node.path("warnings"), new TypeReference<List<String>>() {}),
                    json.convertValue(node.path("suggested"), new TypeReference<Map<String, Object>>() {}));
        } catch (RuntimeException e) {
            throw new ParseFailed("This file could not be read.");
        }
    }

    private List<String> command(Path file, String kind, String fileName) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> command = new ArrayList<>(List.of(java, "-Xmx" + settings.parseHeapMb() + "m",
                "-XX:+ExitOnOutOfMemoryError", "-Djava.awt.headless=true"));
        String main = ParseMain.class.getName();
        String classpath = System.getProperty("java.class.path");
        if (ClassUtils.isPresent("org.springframework.boot.loader.launch.PropertiesLauncher", null)) {
            // The packaged jar: its libraries are inside it, so start through Spring Boot's own launcher.
            command.addAll(List.of("-Dloader.main=" + main, "-cp", classpath,
                    "org.springframework.boot.loader.launch.PropertiesLauncher"));
        } else {
            command.addAll(List.of("-cp", classpath, main));
        }
        command.addAll(List.of(file.toString(), kind, fileName));
        return command;
    }
}
