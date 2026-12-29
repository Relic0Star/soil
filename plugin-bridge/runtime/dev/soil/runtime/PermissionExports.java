package dev.soil.runtime;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Extra permission names are declarations only. They do not grant permissions.
 * Forge gathers nodes once, so a runtime-only plugin permission must be named
 * before the world's permission handler starts.
 */
final class PermissionExports {
    private PermissionExports() {}
    static Set<String> known(Descriptor plugin) {
        // The original EssentialsX does not declare every checked node in its YAML.
        if (plugin.key().equals("essentials") && plugin.meta().getMain().equals("com.earth2me.essentials.Essentials"))
            return Set.of("essentials.heal.cooldown.bypass","essentials.chat.color","essentials.chat.format",
                    "essentials.chat.magic","essentials.chat.url","essentials.chat.shout","essentials.chat.question",
                    "essentials.nick.color","essentials.nick.format","essentials.nick.magic","essentials.nick.changecolors",
                    "essentials.teleport.cooldown.bypass","essentials.teleport.timer.bypass");
        if (plugin.key().equals("cmilib") && plugin.meta().getMain().equals("net.Zrips.CMILib.CMILib"))
            return Set.of("cmil.command","cmil.command.reload","cmil.command.clearcache");
        return Set.of();
    }
    static Map<String,Set<String>> read(Path file) throws IOException {
        if (!Files.exists(file,LinkOption.NOFOLLOW_LINKS)) return Map.of();
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>262144)
            throw new IOException("Invalid plugin permission list");
        var result=new TreeMap<String,Set<String>>();
        int lineNumber=0;
        for (String raw:Files.readAllLines(file)) {
            ++lineNumber;
            String line=raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts=line.split("\\s+");
            if (parts.length!=2 || !parts[0].matches("[A-Za-z0-9_.-]{1,96}") || parts[1].length()>192 ||
                    !parts[1].matches("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+") || parts[1].startsWith("soilplugins.") ||
                    parts[1].startsWith("bukkit.") || parts[1].equals("soil.plugins") ||
                    !result.computeIfAbsent(Descriptor.key(parts[0]),k->new TreeSet<>()).add(parts[1]))
                throw new IOException("Invalid or duplicate plugin permission at line "+lineNumber);
        }
        return result;
    }
}
