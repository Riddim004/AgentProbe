package com.agentprobe.diagnosis;

import com.agentprobe.util.Hashes;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

@Component
public class PromptLoader {

    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9_-]+$");

    private final ResourceLoader resourceLoader;

    public PromptLoader(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    public String load(String name, String version) {
        if (!VERSION.matcher(version).matches()) {
            throw new IllegalArgumentException("Invalid prompt version: " + version);
        }
        Resource resource = resourceLoader.getResource("classpath:prompts/" + name + "-" + version + ".md");
        if (!resource.exists()) {
            throw new IllegalArgumentException("Prompt not found: " + name + "-" + version);
        }
        try (InputStream input = resource.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read prompt " + name + "-" + version, e);
        }
    }

    public String hash(String prompt) {
        return Hashes.sha256Hex(prompt);
    }
}
