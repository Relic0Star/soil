package dev.soil.forge;

import dev.soil.contract.Bridge;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Only the pinned API class path and bridge implementation are in this loader. */
final class RuntimeRealm extends URLClassLoader {
    private RuntimeRealm(URL[] urls) { super("Soil-Plugin-API",urls,Bridge.class.getClassLoader()); }
    static RuntimeRealm open(Path root) throws Exception {
        Path dir=root.resolve("soil-libs");
        if (!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing or linked soil-libs directory");
        var files=new LinkedHashSet<String>();
        List<URL> urls=new ArrayList<>();
        try (var in=Objects.requireNonNull(RuntimeRealm.class.getResourceAsStream("/soil-classpath.sha256"),"Missing classpath manifest")) {
            for (String line:new String(in.readAllBytes(),StandardCharsets.US_ASCII).lines().toList()) {
                if (!line.matches("[a-f0-9]{64} [A-Za-z0-9_.+\\-]+\\.jar")) throw new IOException("Invalid classpath manifest");
                String name=line.substring(65);
                Path path=dir.resolve(name);
                if (!files.add(name) || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Missing, linked or repeated library "+name);
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                try (var stream=new DigestInputStream(Files.newInputStream(path),digest)) {
                    stream.transferTo(OutputStream.nullOutputStream());
                }
                if (!HexFormat.of().formatHex(digest.digest()).equals(line.substring(0,64)))
                    throw new IOException("Wrong SHA-256 for "+name);
                urls.add(path.toUri().toURL());
            }
        }
        if (urls.isEmpty()) throw new IOException("Empty classpath manifest");
        try (var entries=Files.list(dir)) {
            for (Path entry:entries.toList()) {
                String name=entry.getFileName().toString();
                if (name.toLowerCase(Locale.ROOT).endsWith(".jar") && !files.contains(name))
                    throw new IOException("Unexpected JAR in soil-libs: "+name);
            }
        }
        return new RuntimeRealm(urls.toArray(URL[]::new));
    }
    @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
        // Forge mods may include a different YAML or Adventure version.
        if (name.startsWith("org.bukkit.") || name.startsWith("io.papermc.") || name.startsWith("net.kyori.") ||
            name.startsWith("org.yaml.") || name.startsWith("dev.soil.runtime.") || name.startsWith("net.md_5.") ||
            name.startsWith("com.destroystokyo.paper.") || name.startsWith("org.spigotmc.")) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> type=findLoadedClass(name);
                if (type==null) type=findClass(name);
                if (resolve) resolveClass(type);
                return type;
            }
        }
        return super.loadClass(name,resolve);
    }
    Bridge create() throws Exception {
        return Class.forName("dev.soil.runtime.PluginRuntime",true,this).asSubclass(Bridge.class).getConstructor().newInstance();
    }
}
