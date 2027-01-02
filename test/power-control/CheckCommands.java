import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Read the two remapped command classes without loading or extracting either JAR. */
final class CheckCommands {
    private static final String PREFIX = "dev/regionforgeprobe/";

    private static byte[] command(ZipFile jar, String name) throws IOException {
        String path = PREFIX + name + ".class";
        var entry = jar.getEntry(path);
        if (entry == null || entry.getSize() <= 0 || entry.getSize() > 1024 * 1024
                || jar.stream().filter(e -> e.getName().equals(path)).count() != 1)
            throw new IOException("Missing or invalid command " + name);
        try (var in = jar.getInputStream(entry)) {
            byte[] bytes = in.readNBytes((int)entry.getSize() + 1);
            if (bytes.length != entry.getSize()) throw new IOException("Incorrect size for " + name);
            return bytes;
        }
    }

    public static void main(String[] args) throws Exception {
        var names = List.of("MachinePowerProbe", "StorageNetworkProbe");
        try (var installed = new ZipFile(args[0]); var current = new ZipFile(args[1])) {
            if (args[2].equals("baseline")) {
                var expected = new HashSet<>(List.of("META-INF/MANIFEST.MF", "META-INF/mods.toml",
                        PREFIX + "PowerControl.class"));
                names.forEach(n -> expected.add(PREFIX + n + ".class"));
                var files = installed.stream().filter(e -> !e.isDirectory()).map(ZipEntry::getName).toList();
                if (files.size() != expected.size() || !expected.equals(new HashSet<>(files)))
                    throw new IOException("Unexpected contents in the control JAR");
            }
            var proof = new StringJoiner(",", "{", "}");
            for (var name : names) {
                var bytes = command(installed, name);
                if (!Arrays.equals(bytes, command(current, name))) throw new IOException("Stale command " + name);
                var hash = MessageDigest.getInstance("SHA-256").digest(bytes);
                proof.add("\"" + name + "\":\"" + HexFormat.of().formatHex(hash) + "\"");
            }
            System.out.println(proof);
        }
    }
}
