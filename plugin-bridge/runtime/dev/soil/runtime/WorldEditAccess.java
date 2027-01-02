package dev.soil.runtime;

import dev.soil.contract.Bridge.*;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.inventory.*;
import org.bukkit.plugin.SimplePluginManager;

/** Narrow access for the optional, separately compiled WorldEdit 7.2.20 implementation. */
public final class WorldEditAccess {
    private final GameApi api;
    public WorldEditAccess() {
        var manager=(SimplePluginManager)Bukkit.getPluginManager();
        api=((PluginRuntime)manager.paperPluginManager).api;
    }
    private Position at(Location l) { return api.position(l); }
    public Map<String,List<String>> properties(String key) { return api.host.properties(key); }
    public int id(String state) { return api.host.stateId(state); }
    public String fixKey(String type,String input,int version) { return api.host.fixKey(type,input,version); }
    public byte[] fixNbt(String type,byte[] input,int version) { return api.host.fixNbt(type,input,version); }
    public byte[] tile(Location l) { return api.host.tile(at(l)); }
    public boolean write(Location pos,String state,byte[] tag,boolean physics) {
        return api.host.writeBlock(at(pos),state,tag,physics);
    }
    public boolean canPlace(Location pos,String state) { return api.host.canPlace(at(pos),state); }
    public void notify(Location pos,boolean physics) { api.host.updateBlock(at(pos),physics); }
    public byte[] item(ItemStack item) { return api.host.binaryTag(api.items.tag(item)); }
    public ItemStack item(ItemStack item,byte[] data) {
        if (data!=null) item.setItemMeta(api.items.meta(api.host.textTag(data)));
        return item;
    }
}
