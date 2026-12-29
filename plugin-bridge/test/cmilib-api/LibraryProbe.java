package example.soilprobe;

import net.Zrips.CMILib.CMILib;
import net.Zrips.CMILib.ActionBar.CMIActionBar;
import net.Zrips.CMILib.NBT.CMINBT;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** External consumer of the public CMILib API. Test server only. */
public final class LibraryProbe extends JavaPlugin {
    private static void require(boolean ok,String feature) {
        if (!ok) throw new IllegalStateException("CMILib check failed: "+feature);
    }
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args) {
        if (!(sender instanceof Player player) || args.length!=1) return false;
        var library=CMILib.getInstance();
        require(library!=null && library.isEnabled(),"lifecycle");
        var reflections=library.getReflectionManager();
        var stone=new ItemStack(Material.STONE,3);
        switch(args[0]) {
            case "resolve" -> {
                var result=library.getItemManager().getItem("stone").getItemStack();
                require(result.getType()==Material.STONE,"item resolution");
                require("Stone".equals(reflections.getItemMinecraftName(stone)),"localized name");
            }
            case "player" -> {
                require(reflections.getPlayerHandle(player)!=null,"player handle");
                require(reflections.getPlayerConnection(player)!=null,"connection");
            }
            case "tags" -> {
                var original=new CMINBT(stone);
                var copy=(ItemStack)original.setString("SoilProbe","verified");
                require(copy.getType()==Material.STONE && copy.getAmount()==3,"stack survives tag change");
                var nbt=new CMINBT(copy);
                require("verified".equals(nbt.getString("SoilProbe")),"tag write and read");
                require(new CMINBT(stone).getString("SoilProbe")==null ||
                        new CMINBT(stone).getString("SoilProbe").isEmpty(),"detached stack");
            }
            case "texture" -> {
                var head=new ItemStack(Material.PLAYER_HEAD);
                var tagged=reflections.setSkullTexture(head,"SoilProbe","e30=");
                require(tagged!=null && tagged.getType()==Material.PLAYER_HEAD &&
                        new CMINBT(tagged).hasNBT("SkullOwner"),"skull tag");
            }
            case "overlay" -> {
                // 1.6 uses the CMILib raw message parser for overlays. In 1.5
                // action bars take plain text.
                boolean tagged=library.getDescription().getVersion().startsWith("1.6.");
                CMIActionBar.send(player,tagged?"<T>SoilLibraryOverlay</T>":"SoilLibraryOverlay");
            }
            default -> { return false; }
        }
        sender.sendMessage("SoilLibraryOK "+args[0]);
        return true;
    }
}
