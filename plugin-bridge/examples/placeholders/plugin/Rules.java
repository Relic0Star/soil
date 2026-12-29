package example.placeholders;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import java.util.regex.Pattern;

/** No Bukkit or Forge types here. Never read a player or wait for the owner on a worker. */
final class Rules implements AutoCloseable {
    private static final Pattern KEY=Pattern.compile("[a-z][a-z0-9_-]{0,31}");
    private static final Pattern NODE=Pattern.compile("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final String DEFAULTS="""
            # Format: display_name=permission.node (one entry per line)
            # %soil_where% checks the optional SoilWhere example's permission.
            where=soilwhere.position
            """;
    private final Thread owner=Thread.currentThread();
    private final Map<String,String> aliases;
    private final BiPredicate<UUID,String> query;
    private final Consumer<Throwable> warning;
    private boolean active=true,reported;
    Rules(Map<String,String> aliases,BiPredicate<UUID,String> query,Consumer<Throwable> warning) {
        this.aliases=Map.copyOf(aliases);
        this.query=Objects.requireNonNull(query);
        this.warning=Objects.requireNonNull(warning);
    }
    static Map<String,String> read(Path directory) throws IOException {
        if (Files.notExists(directory,LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(directory);
        if (!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a data directory");
        Path file=directory.resolve("permissions.properties");
        if (Files.notExists(file,LinkOption.NOFOLLOW_LINKS))
            Files.writeString(file,DEFAULTS,StandardOpenOption.CREATE_NEW);
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>16384)
            throw new IOException("Expected a regular permissions.properties up to 16384 bytes");
        return parse(Files.readAllLines(file));
    }
    static Map<String,String> parse(List<String> lines) throws IOException {
        Map<String,String> aliases=new HashMap<>();
        int row=0;
        for (String raw:lines) {
            row++;
            String line=raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int split=line.indexOf('=');
            String name=split>0?line.substring(0,split).strip():"";
            String node=line.substring(split+1).strip();
            if (!KEY.matcher(name).matches() || node.length()>192 || !NODE.matcher(node).matches()
                    || aliases.size()>=64 || aliases.putIfAbsent(name,node)!=null)
                throw new IOException("Invalid or duplicate permission alias at line "+row+" (maximum 64)");
        }
        return Map.copyOf(aliases);
    }
    int size() { return aliases.size(); }
    String display(String params,Supplier<UUID> onlineId) {
        if (params==null || params.length()>32) return null;
        String node=aliases.get(params.toLowerCase(Locale.ROOT));
        if (node==null) return null; // Leave unknown tokens for PlaceholderAPI.
        if (Thread.currentThread()!=owner || !active) return "false";
        try {
            UUID id=onlineId.get();
            return Boolean.toString(id!=null && query.test(id,node));
        } catch (RuntimeException | LinkageError failure) {
            if (!reported) { reported=true;warning.accept(failure); }
            return "false";
        }
    }
    @Override public void close() { active=false; }
}
