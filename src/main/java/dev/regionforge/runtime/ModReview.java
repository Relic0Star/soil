package dev.regionforge.runtime;

import dev.regionforge.RegionForge;
import dev.regionforge.core.Compatibility;
import dev.regionforge.core.Settings;
import net.minecraftforge.fml.ModList;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

final class ModReview {
    private ModReview() {}

    static Compatibility evaluate(Settings settings) {
        var mods=ModList.get();
        var ids=mods.getMods().stream().map(info->info.getModId()).toList();
        if (!settings.review().utility()) return new Compatibility(settings,ids,Map.of());
        var files=new HashMap<String,String>();
        for (var id:Compatibility.profileIds()) {
            if (!ids.contains(id)) continue;
            try {
                var info=mods.getModFileById(id);
                var file=info.getFile().getFilePath();
                // Bound startup work even if a profile ID is supplied by a
                // completely different mod. No extraction, cache or network.
                if (!Files.isRegularFile(file) || Files.size(file)>4_194_304L) continue;
                try (var stream=Files.newInputStream(file)) {
                    var bytes=stream.readNBytes(4_194_305);
                    if (bytes.length==4_194_305) continue;
                    files.put(id, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
                }
            } catch (IOException | GeneralSecurityException | RuntimeException ex) {
                RegionForge.LOG.warn("Cannot read {} for compatibility review. Keeping its guards.",id);
            }
        }
        return new Compatibility(settings,ids,files);
    }
}
