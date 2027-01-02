package dev.soil.runtime;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.bukkit.plugin.*;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Read descriptors before opening any plugin classes. Never resolve remote plugin libraries. */
record Descriptor(Path jar, PluginDescriptionFile meta, boolean paper, String bootstrap,
                  Set<String> required, Set<String> after, Set<String> before, Set<String> imports,
                  Set<String> aliases, boolean early) {
    private static final String INJECTOR_SHA256="8a8ecd1d43ed45bbf7604ed05eb09adf4947469ff69cfd70ce1e416bc9295af9";
    static String key(String name) { return name.toLowerCase(Locale.ROOT); }
    String key() { return key(meta.getName()); }
    String name() { return meta.getName(); }
    boolean deferredInjector() {
        return !early && meta.getLoad()==PluginLoadOrder.STARTUP && name().equals("CMIEInjector");
    }
    private static String safeName(String raw) {
        if (!raw.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,95}") || raw.endsWith(".") ||
                key(raw).matches("(?:(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?|bukkit|spigot|paper|minecraft|soil|soilplugins|regionforge)"))
            throw new IllegalArgumentException("Invalid or reserved plugin name " + raw);
        return key(raw);
    }
    private static Map<?,?> map(Object input) {
        if (input==null) return Map.of();
        if (input instanceof Map<?,?> value) return value;
        throw new IllegalArgumentException("Expected a YAML mapping");
    }
    private static boolean flag(Map<?,?> map, String key, boolean fallback) {
        if (!map.containsKey(key)) return fallback;
        if (map.get(key) instanceof Boolean b) return b;
        throw new IllegalArgumentException("Expected a boolean for " + key);
    }
    private static String field(Map<?,?> raw, String name) {
        if (raw.get(name) instanceof String s && !s.isBlank()) return s;
        throw new IllegalArgumentException("Missing or invalid " + name);
    }
    static Descriptor read(Path path) throws Exception {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Only regular, non-link plugin JARs are allowed");
        byte[] bytes;
        boolean paper;
        try (var file = new JarFile(path.toFile(),true)) {
            var entry = file.getJarEntry("paper-plugin.yml");
            paper = entry!=null;
            if (entry==null) entry=file.getJarEntry("plugin.yml");
            if (entry==null) throw new IOException("No plugin.yml or paper-plugin.yml");
            try (var stream = file.getInputStream(entry)) { bytes = stream.readNBytes(1_048_577); }
            if (bytes.length>1_048_576) throw new IOException("Descriptor exceeds 1 MiB");
        }
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(32);
        options.setNestingDepthLimit(40);
        var yaml = new Yaml(new SafeConstructor(options));
        Map<?,?> raw = map(yaml.load(new ByteArrayInputStream(bytes)));
        var name = field(raw,"name");
        safeName(name);
        String main = field(raw,"main");
        if (!main.matches("[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*") ||
            main.startsWith("dev.soil.") || main.startsWith("org.bukkit.") || main.startsWith("net.minecraft."))
            throw new IllegalArgumentException("Invalid plugin main class");
        if (raw.containsKey("loader") || raw.containsKey("paper-plugin-loader") ||
                (raw.containsKey("libraries") && !key(name).equals("authme")) || raw.containsKey("class-loader-of"))
            throw new IllegalArgumentException("Custom loaders and external library resolution are unsupported");
        if (paper && raw.containsKey("commands"))
            throw new IllegalArgumentException("Paper-only commands must use the server command map");
        String boot = paper && raw.containsKey("bootstrapper") ? field(raw,"bootstrapper") : null;
        // Use the API's own permission and command parser for both descriptor formats.
        var description = new PluginDescriptionFile(new ByteArrayInputStream(bytes));
        if (!description.getName().equals(name)) throw new IllegalArgumentException("Ambiguous plugin name");
        String version=description.getAPIVersion();
        if ((version==null && paper) || (version!=null && !version.matches("1\\.(?:1[3-9]|20)")))
            throw new IllegalArgumentException("Unsupported api-version " + version + " on Minecraft 1.20.1");
        var required=new LinkedHashSet<String>();
        var after=new LinkedHashSet<String>();
        var before=new LinkedHashSet<String>();
        var imports=new LinkedHashSet<String>();
        var aliases=new LinkedHashSet<String>();
        for(String alias:description.getProvides()) aliases.add(safeName(alias));
        if (paper) {
            var dependencies=map(raw.get("dependencies"));
            for (var stage:dependencies.keySet()) if (!Set.of("bootstrap","server").contains(stage))
                throw new IllegalArgumentException("Unknown dependency phase " + stage);
            for (var stage:List.of("bootstrap","server")) {
                for (var entry:map(dependencies.get(stage)).entrySet()) {
                    String k=key(String.valueOf(entry.getKey()));
                    var rules=map(entry.getValue());
                    boolean hard=flag(rules,"required",true);
                    if (hard) required.add(k);
                    if (flag(rules,"join-classpath",true)) imports.add(k);
                    String order=rules.containsKey("load") ? field(rules,"load").toUpperCase(Locale.ROOT) : "OMIT";
                    switch(order) {
                        case "BEFORE" -> after.add(k);
                        case "AFTER" -> before.add(k);
                        case "OMIT" -> { if(hard) after.add(k); }
                        default -> throw new IllegalArgumentException("Invalid dependency order " + order);
                    }
                }
            }
        } else {
            for (String dep : description.getDepend()) required.add(key(dep));
            after.addAll(required);
            for (String dep : description.getSoftDepend()) after.add(key(dep));
            for (String dep : description.getLoadBefore()) before.add(key(dep));
            imports.addAll(after);
        }
        // This release declares STARTUP but requires CMI at POSTWORLD. Cache the effective
        // phase for ordering and enablement, preserving the published metadata and hard edges.
        boolean early=description.getLoad()==PluginLoadOrder.STARTUP;
        if (early && !paper && name.equals("CMIEInjector") && main.equals("com.Zrips.Injector") &&
                "1.0.2.3".equals(description.getVersion()) && description.getDepend().size()==2 &&
                description.getDepend().containsAll(List.of("Vault","CMI")) &&
                INJECTOR_SHA256.equals(PluginLibraries.sha(path))) early=false;
        return new Descriptor(path,description,paper,boot,Set.copyOf(required),Set.copyOf(after),
                Set.copyOf(before),Set.copyOf(imports),Set.copyOf(aliases),early);
    }
}
