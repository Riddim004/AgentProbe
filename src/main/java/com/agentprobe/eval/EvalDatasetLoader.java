package com.agentprobe.eval;

import com.agentprobe.config.EvalProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Component
public class EvalDatasetLoader {

    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9_-]+$");

    private final ResourceLoader resourceLoader;
    private final EvalProperties properties;
    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final Map<String, EvalDataset> cache = new ConcurrentHashMap<>();

    public EvalDatasetLoader(ResourceLoader resourceLoader, EvalProperties properties) {
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    public EvalDataset load(String version) {
        String resolved = version == null || version.isBlank() ? "v1" : version;
        if (!VERSION.matcher(resolved).matches()) {
            throw new IllegalArgumentException("Invalid dataset version: " + resolved);
        }
        return cache.computeIfAbsent(resolved, this::read);
    }

    private EvalDataset read(String version) {
        Resource resource = resourceLoader.getResource("classpath:eval/cases-" + version + ".yaml");
        if (!resource.exists()) {
            throw new IllegalArgumentException("Eval dataset not found: " + version);
        }
        try (InputStream input = resource.getInputStream()) {
            EvalDataset dataset = yaml.readValue(input, EvalDataset.class);
            if (dataset == null || dataset.cases() == null || dataset.cases().isEmpty()) {
                throw new IllegalArgumentException("Eval dataset is empty: " + version);
            }
            validate(dataset);
            List<EvalCase> cases = dataset.cases();
            if (properties.maxCases() > 0 && cases.size() > properties.maxCases()) {
                cases = cases.subList(0, properties.maxCases());
            }
            return new EvalDataset(dataset.version() == null ? version : dataset.version(), List.copyOf(cases));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read eval dataset " + version, e);
        }
    }

    private void validate(EvalDataset dataset) {
        Set<String> ids = new HashSet<>();
        for (EvalCase evalCase : dataset.cases()) {
            if (evalCase.id() == null || evalCase.id().isBlank()) {
                throw new IllegalArgumentException("Eval case id is required");
            }
            if (!ids.add(evalCase.id())) {
                throw new IllegalArgumentException("Duplicate eval case id: " + evalCase.id());
            }
            if (evalCase.sql() == null || evalCase.sql().isBlank()) {
                throw new IllegalArgumentException("Eval case sql is required: " + evalCase.id());
            }
            if (evalCase.minSpeedup() <= 0) {
                throw new IllegalArgumentException("minSpeedup must be positive: " + evalCase.id());
            }
        }
    }
}
