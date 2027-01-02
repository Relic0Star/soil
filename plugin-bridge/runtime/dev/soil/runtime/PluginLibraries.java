package dev.soil.runtime;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Only reviewed plugin binaries can opt into a private, offline dependency closure. */
final class PluginLibraries {
    private static final String PATH="/META-INF/soil-profiles/";
    private PluginLibraries() {}
    static String sha(Path path) throws Exception {
        var hash=MessageDigest.getInstance("SHA-256");
        try (var in=new DigestInputStream(Files.newInputStream(path),hash)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static InputStream resource(String name) throws IOException {
        var input=PluginLibraries.class.getResourceAsStream(PATH+name);
        if (input==null) throw new IOException("Missing library profile "+name);
        return input;
    }
    static boolean required(Path root) {
        return Files.exists(root.resolve("soil-libs/authme"),LinkOption.NOFOLLOW_LINKS);
    }
    static URL[] classPath(Descriptor plugin) throws Exception {
        var jar=plugin.jar();
        var urls=new ArrayList<URL>();
        urls.add(jar.toUri().toURL());
        if (CmiNms.candidate(plugin)) {
            var parent=jar.toAbsolutePath().getParent().getParent().resolve("soil-libs");
            var folder=parent.resolve("cmi");
            // Use only the existing AuthMe profile's pinned SQLite artifact, in CMI's own loader.
            if (Files.exists(folder,LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS) ||
                        !Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS) || !CmiNms.verifiedBinding(plugin))
                    throw new IOException("Unverified CMI SQLite binding or library directory");
                var file=folder.resolve("sqlite-jdbc-3.55.0.0.jar");
                if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) ||
                        !sha(file).equals("e3c658125a6faf6399baa84bb4418c739f4eab8266be9648c0c1a0df97ec2c0f"))
                    throw new IOException("Missing or altered CMI library "+file.getFileName());
                urls.add(file.toUri().toURL());
            }
        }
        if (!plugin.key().equals("authme")) return urls.toArray(URL[]::new);
        var profiles=new Properties();
        try (var in=resource("authme.properties")) { profiles.load(in); }
        String profile=profiles.getProperty(sha(jar));
        if (profile==null || !profile.matches("authme-[a-z.0-9-]+[.]lock"))
            throw new IOException("Unrecognized AuthMe JAR. Use a supported original release");
        var parent=jar.toAbsolutePath().getParent().getParent().resolve("soil-libs");
        var folder=parent.resolve("authme");
        if (!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Install the AuthMe libraries first with --authme");
        var expected=new HashSet<String>();
        try (var reader=new BufferedReader(new InputStreamReader(resource(profile),StandardCharsets.UTF_8))) {
            for (String line:reader.lines().toList()) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] fields=line.split(" ",-1);
                if (fields.length!=4 || !fields[0].equals("runtime") ||
                        !fields[2].matches("[A-Za-z0-9._+-]+[.]jar") || !expected.add(fields[2]))
                    throw new IOException("Malformed plugin library profile");
                var file=folder.resolve(fields[2]);
                if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !sha(file).equals(fields[1]))
                    throw new IOException("Missing or altered AuthMe library "+fields[2]);
                urls.add(file.toUri().toURL());
            }
        }
        try (var contents=Files.list(folder)) {
            for (var file:contents.toList()) {
                String name=file.getFileName().toString();
                if (name.toLowerCase(Locale.ROOT).endsWith(".jar") && !expected.contains(name))
                    throw new IOException("Unexpected AuthMe library "+name);
            }
        }
        if (expected.isEmpty()) throw new IOException("Empty plugin library profile");
        return urls.toArray(URL[]::new);
    }
}
