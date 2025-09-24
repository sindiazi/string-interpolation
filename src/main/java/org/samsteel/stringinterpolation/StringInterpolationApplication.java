package org.samsteel.stringinterpolation;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.yaml.snakeyaml.Yaml;
import reactor.core.publisher.Mono;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SpringBootApplication
public class StringInterpolationApplication implements CommandLineRunner {

    public static void main(String[] args) {
        SpringApplication.run(StringInterpolationApplication.class, args);
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

    private static final Yaml YAML = new Yaml();

    public static Mono<String> render(File templateYamlPath, File valuesYamlPath) {
        return Mono.fromCallable(() -> {
                    InputStream in = new FileInputStream(valuesYamlPath);
                    return YAML.<Map<String, Object>>load(in);
                })
                .zipWith(Mono.fromCallable(() -> {
                    InputStream in = new FileInputStream(templateYamlPath);
                    return YAML.load(in);
                })).map(tuple -> {
                    Map<String, Object> valuesRoot = tuple.getT1();
                    Object templateRoot = tuple.getT2();
                    Object resolved = resolveNode(templateRoot, valuesRoot);
                    return YAML.dump(resolved);
                });
    }

    // ===== Core traversal =====

    @SuppressWarnings("unchecked")
    private static Object resolveNode(Object node, Map<String, Object> valuesRoot) {
        if (node instanceof Map<?, ?> map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(e.getKey(), resolveNode(e.getValue(), valuesRoot));
            }
            return out;
        } else if (node instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(resolveNode(item, valuesRoot));
            }
            return out;
        } else if (node instanceof String s) {
            return resolveString(s, valuesRoot);
        } else {
            // number, boolean, null
            return node;
        }
    }

    /**
     * If the whole string is exactly one placeholder (e.g. "${app.port}"),
     * return the looked-up value as its native type (Integer/Boolean/List/Map).
     * Otherwise, replace each placeholder inline with its string value.
     */
    private static Object resolveString(String s, Map<String, Object> valuesRoot) {
        Matcher m = PLACEHOLDER.matcher(s);

        // Detect exact single placeholder
        if (isExactSinglePlaceholder(s)) {
            String path = extractSinglePath(s);
            Object value = lookupPath(valuesRoot, path);
            // If missing, you can either throw or return the original. Here we throw for safety.
            if (value == null) {
                throw new IllegalArgumentException("Missing value for placeholder: " + path);
            }
            return value; // Preserve type!
        }

        // Otherwise, interpolate within the string
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String path = m.group(1).trim();
            Object value = lookupPath(valuesRoot, path);
            if (value == null) {
                throw new IllegalArgumentException("Missing value for placeholder: " + path);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(value)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isExactSinglePlaceholder(String s) {
        Matcher m = PLACEHOLDER.matcher(s);
        return m.matches();
    }

    private static String extractSinglePath(String s) {
        Matcher m = PLACEHOLDER.matcher(s);
        if (m.matches()) {
            return m.group(1).trim();
        }
        return null;
    }

    // ===== Map lookup by dot-path: a.b.c (basic, map-only for clarity) =====
    @SuppressWarnings("unchecked")
    private static Object lookupPath(Map<String, Object> root, String dotPath) {
        String[] parts = dotPath.split("\\.");
        Object cur = root;
        for (String p : parts) {
            if (cur instanceof Map<?, ?> m) {
                cur = ((Map<String, Object>) m).get(p);
            } else if (cur instanceof List<?> list) {
                // Optional: allow numeric indices like "arr.0.name"
                Integer idx = tryParseInt(p);
                if (idx == null || idx < 0 || idx >= list.size()) return null;
                cur = list.get(idx);
            } else {
                return null;
            }
            if (cur == null) return null;
        }
        return cur;
    }

    private static Integer tryParseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    // Ensure the root is a map (values.yml should be). If not, wrap.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(Object obj) {
        if (obj instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        return Map.of("root", obj);
    }

    @Override
    public void run(String... args) throws Exception {
        Resource template = new ClassPathResource("files/template.yml");
        Resource values = new ClassPathResource("files/values.yml");

        render(template.getFile(), values.getFile())
                .doOnError(err -> System.err.println("ERROR: " + err.getMessage()))
                .subscribe(yaml -> {
                    System.out.println("---- RENDERED YAML ----");
                    System.out.println(yaml);
                });
    }
}
