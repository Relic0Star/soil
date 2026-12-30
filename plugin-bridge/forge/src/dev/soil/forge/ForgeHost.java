package dev.soil.forge;

import dev.soil.api.Soil.Decision;
import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.fixes.References;
import com.mojang.serialization.Dynamic;
import com.mojang.datafixers.DSL;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fml.ModList;

final class ForgeHost implements Bridge.Host {
    final MinecraftServer server;
    final PluginChunks chunks;
    private final Path root;
    private final Consumer<Set<String>> registration;
    private final ForgePermissions permissions;
    private Set<String> itemKeys=Set.of(),blockKeys=Set.of();
    private final Map<UUID,Boolean> priorLogins=new HashMap<>();
    private final Set<ServerPlayer> closingChests=Collections.newSetFromMap(new IdentityHashMap<>());
    private int pluginDispatchDepth;
    ForgeHost(MinecraftServer server,Path root,ForgePermissions permissions,Consumer<Set<String>> registration) {
        this.server=server;
        chunks=new PluginChunks(server);
        this.root=root;
        this.registration=registration;
        this.permissions=permissions;
    }
    public boolean primary() { return server.isSameThread(); }
    private void owner() {
        if (!primary()) throw new IllegalStateException("Off-thread access to a Forge game object");
    }
    public Path root() { return root; }
    public boolean loadedMod(String id) { return ModList.get().isLoaded(id); }
    public Decision forgePermission(UUID player,String node) { owner();return permissions.resolve(player,node); }
    public boolean forgeNode(String node) { return permissions.defined(node); }
    public boolean nativeRoute(String node) { owner();return permissions.nativeRoute(node); }
    public List<dev.soil.api.Soil.PermissionLink> permissionLinks() { owner();return permissions.links(); }
    public String permissionTarget(String node) { owner();return permissions.target(node); }
    public String permissionHandler() { owner();return permissions.handler(); }
    public String permissionName(String node) { return permissions.canonical(node); }
    public String mappedPermission(String key) { owner();return permissions.mapped(key); }
    public ServerInfo info() {
        owner();
        var list=server.getPlayerList();
        return new ServerInfo(server.getMotd(),server.getLocalIp(),server.getPort(),list==null ? 0 : server.getMaxPlayers(),
                list==null ? 0 : list.getViewDistance(),list==null ? 0 : list.getSimulationDistance(),
                server.usesAuthentication(),server.isHardcore(),server.getDefaultGameType().getName());
    }
    public List<UUID> online() {
        owner();
        var list=server.getPlayerList();
        return list==null ? List.of() : list.getPlayers().stream().map(ServerPlayer::getUUID).toList();
    }
    ServerPlayer find(UUID id) {
        owner();
        var list=server.getPlayerList();
        return list==null ? null : list.getPlayer(id);
    }
    private ServerPlayer player(UUID id) { return Objects.requireNonNull(find(id),"Player offline"); }
    public User user(UUID id) {
        var p=find(id);
        if (p==null) return null;
        var position=new Position(key(p.serverLevel()),p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot());
        return new User(id,p.getGameProfile().getName(),server.getPlayerList().isOp(p.getGameProfile()),position,
                p.latency,p.experienceLevel,p.getHealth(),p.getFoodData().getFoodLevel(),
                p.gameMode.getGameModeForPlayer().getName(),p.getIpAddress());
    }
    public ObjectiveInfo objective(String name) {
        owner();
        var criteria=net.minecraft.world.scores.criteria.ObjectiveCriteria.byName(name)
                .orElse(net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY);
        return new ObjectiveInfo(criteria.isReadOnly(),criteria.getDefaultRenderType()==
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.HEARTS);
    }
    private static TeamInfo teamInfo(net.minecraft.world.scores.PlayerTeam team) {
        return new TeamInfo(team.getName(),Component.Serializer.toJson(team.getDisplayName()),
                Component.Serializer.toJson(team.getPlayerPrefix()),Component.Serializer.toJson(team.getPlayerSuffix()),
                team.getColor().getName(),Set.copyOf(team.getPlayers()));
    }
    public TeamInfo team(String key,boolean byEntry) {
        owner();
        var board=server.getScoreboard();
        var selected=byEntry ? board.getPlayersTeam(key) : board.getPlayerTeam(key);
        return selected==null ? null : teamInfo(selected);
    }
    public List<TeamInfo> teams() {
        owner();
        return server.getScoreboard().getPlayerTeams().stream().map(ForgeHost::teamInfo).toList();
    }
    public String language(UUID id) { return player(id).getLanguage(); }
    void login(UUID id) {
        owner();
        priorLogins.put(id,Files.isRegularFile(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id+".dat")));
    }
    void logout(UUID id) { owner();priorLogins.remove(id); }
    public boolean playedBefore(UUID id) { owner();return priorLogins.getOrDefault(id,false); }
    static String key(ServerLevel level) { return level.dimension().location().toString(); }
    static Position at(ServerLevel level,BlockPos pos) {
        return new Position(key(level),pos.getX(),pos.getY(),pos.getZ(),0,0);
    }
    private ServerLevel level(String key) {
        owner();
        var id=ResourceKey.create(Registries.DIMENSION,Objects.requireNonNull(ResourceLocation.tryParse(key),"Invalid dimension"));
        return Objects.requireNonNull(server.getLevel(id),"World not loaded: "+key);
    }
    private String name(String key) {
        String base=server.getWorldPath(LevelResource.ROOT).normalize().getFileName().toString();
        return switch(key) {
            case "minecraft:overworld" -> base;
            case "minecraft:the_nether" -> base+"_nether";
            case "minecraft:the_end" -> base+"_the_end";
            default -> key;
        };
    }
    public List<Level> levels() {
        owner();
        var result=new ArrayList<Level>();
        for (ServerLevel level:server.getAllLevels()) {
            var key=key(level);
            UUID id=UUID.nameUUIDFromBytes((name("minecraft:overworld")+"/"+key+"/"+level.getSeed()).getBytes(StandardCharsets.UTF_8));
            var spawn=level.getSharedSpawnPos();
            result.add(new Level(key,name(key),id,level.getGameTime(),level.getDayTime(),level.getSeed(),
                    level.getMinBuildHeight(),level.getMaxBuildHeight(),
                    new Position(key,spawn.getX(),spawn.getY(),spawn.getZ(),level.getSharedSpawnAngle(),0),
                    level.getDifficulty().getKey()));
        }
        return result;
    }
    public Border border(String world) {
        owner();
        var b=level(world).getWorldBorder();
        return new Border(b.getCenterX(),b.getCenterZ(),b.getSize(),b.getDamageSafeZone(),b.getDamagePerBlock(),
                b.getWarningTime(),b.getWarningBlocks(),net.minecraft.world.level.border.WorldBorder.MAX_SIZE,
                net.minecraft.world.level.border.WorldBorder.MAX_CENTER_COORDINATE);
    }
    public boolean insideBorder(Position p) {
        owner();
        return level(p.world()).getWorldBorder().isWithinBounds(p.x(),p.z());
    }
    public Map<String,String> registry(String path) {
        owner();
        var result=new HashMap<String,String>();
        if (path.equals("worldgen/structure")) {
            var structures=server.registryAccess().registryOrThrow(Registries.STRUCTURE);
            for (var entry:structures.entrySet()) {
                var type=BuiltInRegistries.STRUCTURE_TYPE.getKey(entry.getValue().type());
                result.put(entry.getKey().location().toString(),type==null ? "" : type.toString());
            }
        } else {
            Registry<?> registry=switch(path) {
                case "instrument" -> server.registryAccess().registryOrThrow(Registries.INSTRUMENT);
                case "game_event" -> BuiltInRegistries.GAME_EVENT;
                case "worldgen/structure_type" -> BuiltInRegistries.STRUCTURE_TYPE;
                case "trim_material" -> server.registryAccess().registryOrThrow(Registries.TRIM_MATERIAL);
                case "trim_pattern" -> server.registryAccess().registryOrThrow(Registries.TRIM_PATTERN);
                default -> throw new IllegalArgumentException("Unknown registry "+path);
            };
            for (var key:registry.keySet()) result.put(key.toString(),"");
        }
        return result;
    }
    public Map<String,Set<String>> tags(String registry) {
        owner();
        Registry<?> entries=switch(registry) {
            case "blocks" -> BuiltInRegistries.BLOCK;
            case "items" -> BuiltInRegistries.ITEM;
            case "fluids" -> BuiltInRegistries.FLUID;
            case "entity_types" -> BuiltInRegistries.ENTITY_TYPE;
            case "game_events" -> BuiltInRegistries.GAME_EVENT;
            default -> throw new IllegalArgumentException("Unknown tag registry "+registry);
        };
        return snapshotTags(entries);
    }
    private static <T> Map<String,Set<String>> snapshotTags(Registry<T> entries) {
        Map<String,Set<String>> result=new LinkedHashMap<>();
        entries.getTags().forEach(pair->{
            var members=new TreeSet<String>();
            // Forge may retain a named set from a removed datapack. Each holder's
            // reverse tag membership is rebuilt from the current bindings.
            for (var holder:pair.getSecond()) if (holder.is(pair.getFirst()))
                holder.unwrapKey().ifPresent(key->members.add(key.location().toString()));
            if (!members.isEmpty() || pair.getSecond().size()==0)
                result.put(pair.getFirst().location().toString(),Set.copyOf(members));
        });
        return Map.copyOf(result);
    }
    public int tick() { return server.getTickCount(); }
    public long[] tickTimes() { return server.tickTimes.clone(); }
    private static Component text(String json) { return Objects.requireNonNull(Component.Serializer.fromJson(json)); }
    public void message(UUID id,String json,boolean overlay) {
        var p=find(id);
        if (p!=null) p.sendSystemMessage(text(json),overlay);
    }
    public void console(String line) { server.sendSystemMessage(Component.literal(line)); }
    public void kick(UUID id,String json) { player(id).connection.disconnect(text(json)); }
    public Vitals vitals(UUID id) {
        var p=player(id);
        var food=p.getFoodData();
        var list=server.getPlayerList();
        var profile=p.getGameProfile();
        return new Vitals(p.getMaxHealth(),food.getSaturationLevel(),food.getExhaustionLevel(),p.getRemainingFireTicks(),
                p.getAirSupply(),p.getMaxAirSupply(),p.experienceProgress,p.totalExperience,
                p.getStats().getValue(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.PLAY_TIME)),
                list.getWhiteList().isWhiteListed(profile),list.getBans().isBanned(profile));
    }
    public void saturation(UUID id,float value) {
        if (!Float.isFinite(value) || value<0) throw new IllegalArgumentException("Invalid saturation");
        player(id).getFoodData().setSaturation(value);
    }
    public void exhaustion(UUID id,float value) {
        if (!Float.isFinite(value) || value<0) throw new IllegalArgumentException("Invalid exhaustion");
        player(id).getFoodData().setExhaustion(value);
    }
    public void air(UUID id,int ticks) { player(id).setAirSupply(ticks); }
    public void fire(UUID id,int ticks) { player(id).setRemainingFireTicks(ticks); }
    public List<EffectType> effectTypes() {
        owner();
        var registry=BuiltInRegistries.MOB_EFFECT;
        return registry.stream().filter(e->registry.getKey(e).getNamespace().equals("minecraft"))
                .map(e->new EffectType(registry.getId(e),registry.getKey(e).toString(),e.getDescriptionId(),
                        e.isInstantenous(),e.getColor(),e.getCategory().name())).toList();
    }
    public List<Effect> effects(UUID id) {
        return player(id).getActiveEffects().stream().map(e->new Effect(BuiltInRegistries.MOB_EFFECT.getKey(e.getEffect()).toString(),
                e.getDuration(),e.getAmplifier(),e.isAmbient(),e.isVisible(),e.showIcon())).toList();
    }
    public boolean addEffect(UUID id,Effect effect) {
        var p=player(id);
        var type=BuiltInRegistries.MOB_EFFECT.getOptional(new ResourceLocation(effect.key())).orElseThrow();
        return p.addEffect(new net.minecraft.world.effect.MobEffectInstance(type,effect.duration(),effect.amplifier(),
                effect.ambient(),effect.particles(),effect.icon()));
    }
    public boolean removeEffect(UUID id,String key) {
        return player(id).removeEffect(BuiltInRegistries.MOB_EFFECT.getOptional(new ResourceLocation(key)).orElseThrow());
    }
    public void operator(UUID id,boolean value) {
        var profile=player(id).getGameProfile();
        var list=server.getPlayerList();
        if (list.isOp(profile)==value) return;
        if (value) list.op(profile);
        else list.deop(profile);
    }
    public int invulnerableTicks(UUID id) { return player(id).invulnerableTime; }
    public void invulnerableTicks(UUID id,int ticks) { player(id).invulnerableTime=Math.max(0,ticks); }
    public boolean hasPassengers(UUID id) { return player(id).isVehicle(); }
    public boolean passenger(UUID id) { return player(id).isPassenger(); }
    public boolean dismount(UUID id) {
        var p=player(id);
        if (!p.isPassenger()) return false;
        p.stopRiding();
        return !p.isPassenger();
    }
    private static EntityInfo snapshot(net.minecraft.world.entity.Entity entity) {
        var d=entity.getDeltaMovement();
        var location=new Position(key((ServerLevel)entity.level()),entity.getX(),entity.getY(),entity.getZ(),
                entity.getYRot(),entity.getXRot());
        var shooter=entity instanceof net.minecraft.world.entity.projectile.Projectile p ? p.getOwner() : null;
        return new EntityInfo(entity.getUUID(),BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(),
                entity.getId(),location,shooter==null ? null : shooter.getUUID(),d.x,d.y,d.z);
    }
    public EntityInfo vehicle(UUID id) {
        var vehicle=player(id).getVehicle();
        return vehicle==null ? null : snapshot(vehicle);
    }
    public boolean eject(UUID id) {
        owner();
        for (var world:server.getAllLevels()) {
            var entity=world.getEntity(id);
            if (entity!=null && entity.isVehicle()) { entity.ejectPassengers();return !entity.isVehicle(); }
        }
        return false;
    }
    public List<EntityInfo> projectiles(String world) {
        owner();
        return level(world).getEntities(net.minecraft.world.entity.EntityType.ENDER_PEARL,p->!p.isRemoved())
                .stream().map(ForgeHost::snapshot).toList();
    }
    public float fallDistance(UUID id) { return player(id).fallDistance; }
    public void fallDistance(UUID id,float distance) {
        if (!Float.isFinite(distance)) throw new IllegalArgumentException("Non-finite fall distance");
        player(id).fallDistance=distance;
    }
    public java.util.concurrent.CompletableFuture<Boolean> requestChunk(String world,int x,int z,boolean generate) {
        owner();
        return chunks.load(level(world),x,z,generate,false);
    }
    public java.util.concurrent.CompletableFuture<Boolean> prepareTeleport(Position target) {
        owner();
        validateDestination(target);
        return chunks.load(level(target.world()),(int)Math.floor(target.x())>>4,(int)Math.floor(target.z())>>4,true,true);
    }
    public String chunkStatus() {
        owner();
        return chunks.describe();
    }
    public void compass(UUID id,Position p) {
        var player=player(id);
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetDefaultSpawnPositionPacket(pos(p),p.yaw()));
    }
    private static void validateDestination(Position p) {
        if (!Double.isFinite(p.x()) || !Double.isFinite(p.y()) || !Double.isFinite(p.z()) ||
                !Float.isFinite(p.yaw()) || !Float.isFinite(p.pitch()) ||
                Math.abs(p.x())>=30_000_000 || Math.abs(p.z())>=30_000_000 || Math.abs(p.y())>20_000_000)
            throw new IllegalArgumentException("Invalid teleport destination");
    }
    public void teleport(UUID id,Position p) {
        validateDestination(p);
        var world=level(p.world());
        player(id).teleportTo(world,p.x(),p.y(),p.z(),p.yaw(),p.pitch());
    }
    public void gameMode(UUID id,String mode) {
        player(id).setGameMode(Objects.requireNonNull(GameType.byName(mode,null),"Unknown game mode"));
    }
    public void health(UUID id,double value) {
        var p=player(id);
        if (!Double.isFinite(value) || value<0 || value>p.getMaxHealth()) throw new IllegalArgumentException("Invalid health");
        p.setHealth((float)value);
    }
    public void food(UUID id,int value) {
        if (value<0 || value>20) throw new IllegalArgumentException("Invalid food level");
        player(id).getFoodData().setFoodLevel(value);
    }
    public Abilities abilities(UUID id) {
        var a=player(id).getAbilities();
        return new Abilities(a.mayfly,a.flying,a.getWalkingSpeed()*2,a.getFlyingSpeed()*2);
    }
    public void abilities(UUID id,Abilities next) {
        var p=player(id);
        if (!Float.isFinite(next.walkingSpeed()) || !Float.isFinite(next.flyingSpeed()) ||
                Math.abs(next.walkingSpeed())>1 || Math.abs(next.flyingSpeed())>1 ||
                (next.flying() && !next.flight())) throw new IllegalArgumentException("Invalid player abilities");
        var a=p.getAbilities();
        a.mayfly=next.flight();
        a.flying=next.flying();
        a.setFlyingSpeed(next.flyingSpeed()/2);
        if (a.getWalkingSpeed()!=next.walkingSpeed()/2) {
            a.setWalkingSpeed(next.walkingSpeed()/2);
            var speed=p.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            if (speed!=null) speed.setBaseValue(a.getWalkingSpeed());
        }
        p.onUpdateAbilities();
    }
    public Position bed(UUID id) {
        var p=player(id);
        var at=p.getRespawnPosition();
        if (at==null || server.getLevel(p.getRespawnDimension())==null) return null;
        return new Position(p.getRespawnDimension().location().toString(),at.getX(),at.getY(),at.getZ(),p.getRespawnAngle(),0);
    }
    public int selected(UUID id) { return player(id).getInventory().selected; }
    public void selected(UUID id,int slot) {
        if (slot<0 || slot>8) throw new IndexOutOfBoundsException("Hotbar slot "+slot);
        var p=player(id);
        p.getInventory().selected=slot;
        p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket(slot));
    }
    public void materialKeys(Set<String> items,Set<String> blocks) {
        owner();
        itemKeys=Set.copyOf(items);
        blockKeys=Set.copyOf(blocks);
    }
    public StackData item(UUID id,int slot) {
        return stackData(player(id).getInventory().getItem(Objects.checkIndex(slot,41)));
    }
    // Inventory, containers and placement must use the same lossless boundary.
    StackData stackData(net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) return StackData.EMPTY;
        var item=stack.getItem();
        var key=BuiltInRegistries.ITEM.getKey(item);
        // Forge 47.4.32 can defer creating capabilities until first access; save()
        // may still omit their NBT at that point. A null dispatcher has no writers.
        // Forge compares against it without serializing or copying the native tag.
        if (!key.getNamespace().equals("minecraft") || !itemKeys.contains(key.getPath()) ||
                item.getClass().getModule()!=net.minecraft.world.item.Item.class.getModule() ||
                BuiltInRegistries.ITEM.getOptional(key).orElse(null)!=item ||
                !stack.areCapsCompatible((net.minecraftforge.common.capabilities.CapabilityDispatcher)null) ||
                (stack.hasTag() && nativePayload(stack.getTag())))
            return new StackData(key.toString(),stack.getCount(),"",true);
        String raw=stack.hasTag() ? stack.getTag().toString() : "";
        if (raw.length()>1_048_576) return new StackData(key.toString(),stack.getCount(),"",true);
        return new StackData(key.toString(),stack.getCount(),raw);
    }
    private net.minecraft.world.item.ItemStack stack(StackData data) {
        if (data.nativeOnly()) throw new UnsupportedOperationException("Cannot reconstruct Forge stack "+data.key());
        if (data.amount()<=0) return net.minecraft.world.item.ItemStack.EMPTY;
        var key=Objects.requireNonNull(ResourceLocation.tryParse(data.key()));
        if (!key.getNamespace().equals("minecraft")) throw new IllegalArgumentException("No native item adapter for "+key);
        var item=BuiltInRegistries.ITEM.getOptional(key).orElseThrow(()->new IllegalArgumentException("Unknown item "+key));
        var stack=new net.minecraft.world.item.ItemStack(item,data.amount());
        if (data.amount()>stack.getMaxStackSize()) throw new IllegalArgumentException("Oversized stack "+key);
        if (!data.tag().isEmpty()) {
            if (data.tag().length()>1_048_576) throw new IllegalArgumentException("Item data too large");
            try { stack.setTag(net.minecraft.nbt.TagParser.parseTag(data.tag())); }
            catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) { throw new IllegalArgumentException("Invalid item data",e); }
        }
        // A vanilla Material can acquire a new Forge capability on construction.
        // Refuse the entire pending write before an earlier slot is committed.
        if (stackData(stack).nativeOnly())
            throw new UnsupportedOperationException("Cannot create native item "+key+" from Bukkit");
        return stack;
    }
    public void items(UUID id,Map<Integer,StackData> changes) {
        var p=player(id);
        var inv=p.getInventory();
        // Validate every input before committing any slot. Never silently convert a modded stack to air.
        var ready=new LinkedHashMap<Integer,net.minecraft.world.item.ItemStack>();
        changes.forEach((slot,data)->{
            if (item(id,slot).nativeOnly()) throw new UnsupportedOperationException("Cannot overwrite Forge slot "+slot);
            ready.put(slot,stack(data));
        });
        ready.forEach(inv::setItem);
        inv.setChanged();
        p.inventoryMenu.broadcastChanges();
        if (p.containerMenu!=p.inventoryMenu) p.containerMenu.broadcastChanges();
    }
    public void inventorySync(UUID id) { player(id).containerMenu.sendAllDataToRemote(); }
    public void closeInventory(UUID id) {
        var p=player(id);
        if (closingChests.contains(p)) return;
        if (p.containerMenu!=p.inventoryMenu) p.closeContainer();
    }
    private static boolean readableChest(ChestBlockEntity tile) {
        // Reading an unopened container can generate its loot. Reject mod subclasses before accessing them.
        return (tile.getClass()==ChestBlockEntity.class || tile.getClass()==TrappedChestBlockEntity.class) &&
                vanillaTile(tile,tile.getBlockState()) && !tile.saveWithFullMetadata().contains("LootTable");
    }
    private static ChestBlockEntity loadedChest(ServerLevel level,BlockPos pos) {
        var chunk=level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
        if (chunk==null || !(chunk.getBlockEntities().get(pos) instanceof ChestBlockEntity tile) ||
                tile.isRemoved() || tile.getLevel()!=level) return null;
        var state=chunk.getBlockState(pos);
        if ((!state.is(Blocks.CHEST) && !state.is(Blocks.TRAPPED_CHEST)) || state!=tile.getBlockState()) return null;
        return tile;
    }
    private Bridge.ClosedChest closedChest(ServerPlayer player,AbstractContainerMenu menu,BlockPos target) {
        owner();
        if (player.containerMenu!=menu || !(menu instanceof ChestMenu chest) || menu.getClass()!=ChestMenu.class ||
                find(player.getUUID())!=player) return null;
        var top=chest.getContainer();
        int size=chest.getRowCount()*9;
        var level=player.serverLevel();
        Position location;
        Component title;
        if (size==27 && top instanceof ChestBlockEntity tile) {
            var pos=tile.getBlockPos();
            if (loadedChest(level,pos)!=tile || !readableChest(tile) ||
                    tile.getBlockState().getValue(ChestBlock.TYPE)!=ChestType.SINGLE) return null;
            location=at(level,pos);
            title=tile.getDisplayName();
        } else if (size==54 && top.getClass()==CompoundContainer.class && target!=null) {
            var pair=(CompoundContainer)top;
            var a=loadedChest(level,target);
            if (a==null || !pair.contains(a) || !readableChest(a)) return null;
            var state=a.getBlockState();
            var side=state.getValue(ChestBlock.TYPE);
            if (side==ChestType.SINGLE) return null;
            var other=target.relative(ChestBlock.getConnectedDirection(state));
            var b=loadedChest(level,other);
            if (b==null || b.getClass()!=a.getClass() || !pair.contains(b) || !readableChest(b) ||
                    b.getBlockState().getBlock()!=state.getBlock() ||
                    b.getBlockState().getValue(ChestBlock.FACING)!=state.getValue(ChestBlock.FACING) ||
                    b.getBlockState().getValue(ChestBlock.TYPE)!=side.getOpposite()) return null;
            var first=side==ChestType.RIGHT ? a : b;
            var second=first==a ? b : a;
            title=first.hasCustomName() ? first.getDisplayName() : second.hasCustomName() ? second.getDisplayName() :
                    Component.translatable("container.chestDouble");
            location=new Position(key(level),(target.getX()+other.getX())/2d,target.getY(),
                    (target.getZ()+other.getZ())/2d,0,0);
        } else return null;
        if (top.getContainerSize()!=size || menu.slots.size()!=size+36) return null;
        var items=new ArrayList<StackData>(size);
        for (int i=0;i<size;i++) {
            var slot=menu.getSlot(i);
            if (slot.container!=top || slot.getClass()!=net.minecraft.world.inventory.Slot.class ||
                    slot.getContainerSlot()!=i) return null;
            items.add(stackData(slot.getItem()));
        }
        return new Bridge.ClosedChest(player.getUUID(),menu.containerId,title.getString(),location,List.copyOf(items));
    }
    void fireChestClose(Bridge runtime,ServerPlayer player,AbstractContainerMenu menu,BlockPos target) {
        owner();
        if (!closingChests.add(player)) return;
        try {
            var chest=closedChest(player,menu,target);
            if (chest!=null) runtime.chestClosed(chest);
        } finally { closingChests.remove(player); }
    }
    private static net.minecraft.nbt.CompoundTag parse(String raw) {
        if (raw.isEmpty()) return new net.minecraft.nbt.CompoundTag();
        try { return net.minecraft.nbt.TagParser.parseTag(raw); }
        catch(com.mojang.brigadier.exceptions.CommandSyntaxException e) { throw new IllegalArgumentException(e); }
    }
    public ItemDetails details(String raw) { return details(parse(raw)); }
    private static ItemDetails details(CompoundTag tag) {
        var display=tag.getCompound("display");
        var lore=new ArrayList<String>();
        for (var line:display.getList("Lore",8)) lore.add(line.getAsString());
        return new ItemDetails(display.contains("Name",8)?display.getString("Name"):null,lore,
                tag.contains("CustomModelData")?tag.getInt("CustomModelData"):null,
                tag.getInt("Damage"),tag.getBoolean("Unbreakable"),tag.getInt("HideFlags"));
    }
    public String applyDetails(String raw,ItemDetails meta) {
        var tag=parse(raw);
        // ItemDetails loses NBT types and the distinction between absent and explicit defaults.
        // Only replace fields the plugin actually changed.
        var before=details(tag);
        boolean nameChanged=!Objects.equals(before.name(),meta.name());
        boolean loreChanged=!before.lore().equals(meta.lore());
        if (nameChanged || loreChanged) {
            var display=tag.getCompound("display");
            if (nameChanged) {
                if (meta.name()!=null) display.putString("Name",meta.name()); else display.remove("Name");
            }
            if (loreChanged) {
                if (!meta.lore().isEmpty()) {
                    var lines=new net.minecraft.nbt.ListTag();
                    for (var line:meta.lore()) lines.add(net.minecraft.nbt.StringTag.valueOf(line));
                    display.put("Lore",lines);
                } else display.remove("Lore");
            }
            if (display.isEmpty()) tag.remove("display");else tag.put("display",display);
        }
        if (!Objects.equals(before.model(),meta.model())) {
            if (meta.model()!=null) tag.putInt("CustomModelData",meta.model());else tag.remove("CustomModelData");
        }
        if (before.damage()!=meta.damage()) {
            if (meta.damage()!=0) tag.putInt("Damage",meta.damage());else tag.remove("Damage");
        }
        if (before.unbreakable()!=meta.unbreakable()) {
            if (meta.unbreakable()) tag.putBoolean("Unbreakable",true);else tag.remove("Unbreakable");
        }
        if (before.flags()!=meta.flags()) {
            if (meta.flags()!=0) tag.putInt("HideFlags",meta.flags());else tag.remove("HideFlags");
        }
        return tag.isEmpty() ? "" : tag.toString();
    }
    public void experience(UUID id,int value,boolean levels) {
        if (levels) player(id).giveExperienceLevels(value); else player(id).giveExperiencePoints(value);
    }
    public void time(String world,long ticks) { level(world).setDayTime(ticks); }
    private static BlockPos pos(Position p) { return BlockPos.containing(p.x(),p.y(),p.z()); }
    public boolean loaded(Position p) { return level(p.world()).hasChunkAt(pos(p)); }
    private net.minecraft.world.level.block.state.BlockState loadedState(Position p) {
        var world=level(p.world());
        var at=pos(p);
        if (!world.hasChunkAt(at)) throw new IllegalStateException("Plugin read outside loaded chunks");
        return world.getBlockState(at);
    }
    public String block(Position p) { return BuiltInRegistries.BLOCK.getKey(loadedState(p).getBlock()).toString(); }
    public boolean air(Position p) { return loadedState(p).isAir(); }
    public boolean liquid(Position p) {
        return loadedState(p).getBlock() instanceof net.minecraft.world.level.block.LiquidBlock;
    }
    private static net.minecraft.world.level.block.state.BlockState parseState(String text) {
        if (text.length()>2048) throw new IllegalArgumentException("Block state too long");
        try {
            return net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(
                    BuiltInRegistries.BLOCK.asLookup(),text,false).blockState();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalArgumentException("Invalid block data "+text,e);
        }
    }
    static State describe(net.minecraft.world.level.block.state.BlockState state) {
        return new State(net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(state),
                state.getLightEmission(),state.canOcclude(),state.requiresCorrectToolForDrops(),state.isRandomlyTicking());
    }
    public State state(String key) { return describe(parseState(key)); }
    public State blockState(Position p) { return describe(loadedState(p)); }
    public boolean setState(Position p,String state,boolean physics) {
        var world=level(p.world());
        var at=pos(p);
        if (!world.hasChunkAt(at) || !world.isInWorldBounds(at)) return false;
        return changeBlock(world,at,parseState(state),physics);
    }
    boolean vanillaBlock(net.minecraft.world.level.block.Block block) {
        var key=BuiltInRegistries.BLOCK.getKey(block);
        return key.getNamespace().equals("minecraft") && blockKeys.contains(key.getPath()) &&
                block.getClass().getModule()==net.minecraft.world.level.block.Block.class.getModule() &&
                BuiltInRegistries.BLOCK.getOptional(key).orElse(null)==block;
    }
    private static boolean vanillaTile(net.minecraft.world.level.block.entity.BlockEntity entity,
            net.minecraft.world.level.block.state.BlockState state) {
        var type=entity.getType();
        var id=BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        return id!=null && id.getNamespace().equals("minecraft") && type.isValid(state) &&
                entity.getClass().getModule()==net.minecraft.world.level.block.entity.BlockEntity.class.getModule() &&
                BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(id).orElse(null)==type;
    }
    // Ordinary Bukkit setters have no block entity payload or undo transaction.
    // Keep the native replacement rules separate from WorldEdit's writeBlock path.
    private boolean changeBlock(ServerLevel world,BlockPos at,
            net.minecraft.world.level.block.state.BlockState next,boolean physics) {
        var old=world.getBlockState(at);
        if (old==next) return true;
        var block=old.getBlock();
        if (!vanillaBlock(block))
            throw new UnsupportedOperationException("Cannot overwrite native block "+BuiltInRegistries.BLOCK.getKey(block)+" at "+at);
        if (old.hasBlockEntity()) {
            var entity=world.getBlockEntity(at);
            if (entity==null || entity.isRemoved())
                throw new UnsupportedOperationException("Missing block entity at "+at);
            if (!vanillaTile(entity,old))
                throw new UnsupportedOperationException("Cannot overwrite native block entity at "+at);
            // A property change on the same vanilla block keeps its live entity in
            // the chunk. Only a replacement needs to inspect the saved data.
            if (block!=next.getBlock() || !next.hasBlockEntity() || !entity.getType().isValid(next)) {
                var saved=entity.saveWithFullMetadata();
                if (nativePayload(saved) || nativeContents(entity,saved))
                    throw new UnsupportedOperationException("Cannot discard native block data or inventory at "+at);
            }
        }
        return world.setBlock(at,next,physics?3:2);
    }
    private boolean nativeContents(net.minecraft.world.level.block.entity.BlockEntity entity,CompoundTag saved) {
        // An unopened table is content. Scanning getItem can fill it and
        // clearContent alone does not disarm it before the removal callback.
        if (saved.contains("LootTable")) return true;
        // A freshly added capability can be lazy and absent from the serialized
        // item. Inspect the live stacks as well, without moving or clearing them.
        if (entity instanceof net.minecraft.world.Container inventory) {
            for (int i=0;i<inventory.getContainerSize();i++)
                if (stackData(inventory.getItem(i)).nativeOnly()) return true;
        } else if (entity instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity campfire) {
            for (var item:campfire.getItems()) if (stackData(item).nativeOnly()) return true;
        } else if (entity instanceof net.minecraft.world.level.block.entity.LecternBlockEntity lectern) {
            return stackData(lectern.getBook()).nativeOnly();
        } else if (entity instanceof net.minecraft.world.level.block.entity.BrushableBlockEntity brushable) {
            return stackData(brushable.getItem()).nativeOnly();
        }
        return false;
    }
    // Inspect nested serialized stacks too, e.g. a vanilla shulker box containing
    // a modded item. An empty ForgeData/ForgeCaps compound carries no payload.
    private boolean nativePayload(Tag value) {
        // Non-finite NBT numbers become strings in vanilla SNBT. In a numeric
        // list this can also make the login inventory impossible to parse.
        if (value instanceof net.minecraft.nbt.NumericTag number) return !Double.isFinite(number.getAsDouble());
        if (value instanceof CompoundTag data) {
            if (data.contains("LootTable") || hasPayload(data.get("ForgeData")) || hasPayload(data.get("ForgeCaps"))) return true;
            if (data.contains("id",8) && data.contains("Count",99)) {
                var key=ResourceLocation.tryParse(data.getString("id"));
                if (key==null || !key.getNamespace().equals("minecraft") || !itemKeys.contains(key.getPath())) return true;
                var item=BuiltInRegistries.ITEM.getOptional(key).orElse(null);
                if (item==null || item.getClass().getModule()!=net.minecraft.world.item.Item.class.getModule()) return true;
            }
            for (String field:data.getAllKeys()) if (nativePayload(data.get(field))) return true;
        } else if (value instanceof net.minecraft.nbt.ListTag list) {
            for (var element:list) if (nativePayload(element)) return true;
        }
        return false;
    }
    private static boolean hasPayload(Tag value) {
        return value!=null && (!(value instanceof CompoundTag fields) || !fields.isEmpty());
    }
    private static <T extends Comparable<T>> List<String> property(net.minecraft.world.level.block.state.properties.Property<T> prop) {
        var result=new ArrayList<String>();
        var kind=prop.getValueClass();
        result.add(kind==Boolean.class ? "boolean" : kind==Integer.class ? "integer" :
                kind==net.minecraft.core.Direction.class ? "direction" : "enum");
        for(var value:prop.getPossibleValues()) result.add(prop.getName(value));
        return List.copyOf(result);
    }
    public Map<String,List<String>> properties(String key) {
        var state=parseState(key);
        var result=new LinkedHashMap<String,List<String>>();
        for(var p:state.getProperties()) result.put(p.getName(),property(p));
        return result;
    }
    public int stateId(String state) { return net.minecraft.world.level.block.Block.getId(parseState(state)); }
    private static byte[] binary(CompoundTag tag) {
        if (tag==null) return null;
        var output=new ByteArrayOutputStream();
        try (var stream=new DataOutputStream(output)) { NbtIo.write(tag,stream); }
        catch(IOException e) { throw new UncheckedIOException(e); }
        if (output.size()>8*1024*1024) throw new IllegalArgumentException("Block entity exceeds 8 MiB");
        return output.toByteArray();
    }
    private static CompoundTag compound(byte[] input) {
        if (input==null) return null;
        if (input.length>8*1024*1024) throw new IllegalArgumentException("Block entity exceeds 8 MiB");
        try (var stream=new DataInputStream(new ByteArrayInputStream(input))) {
            var tag=NbtIo.read(stream,new net.minecraft.nbt.NbtAccounter(16L*1024*1024));
            if (stream.available()!=0) throw new IllegalArgumentException("Trailing block entity data");
            return tag;
        } catch(IOException e) { throw new UncheckedIOException(e); }
    }
    public byte[] binaryTag(String text) { return text==null || text.isEmpty() ? null : binary(parse(text)); }
    public String textTag(byte[] binary) { return binary==null ? "" : compound(binary).toString(); }
    private Tag convert(DSL.TypeReference type,Tag value,int version) {
        int target=net.minecraft.SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        if (version<0 || version>target) throw new IllegalArgumentException("Unsupported source data version "+version);
        return server.getFixerUpper().update(type,new Dynamic<>(NbtOps.INSTANCE,value),version,target).getValue();
    }
    public String fixKey(String type,String input,int version) {
        if (input.length()>2048) throw new IllegalArgumentException("Invalid identifier");
        if (type.equals("BLOCK_STATE")) {
            int split=input.indexOf('[');
            var block=new CompoundTag();
            block.putString("Name",split<0 ? input : input.substring(0,split));
            if (split>=0) {
                if (!input.endsWith("]")) throw new IllegalArgumentException("Malformed block state "+input);
                var props=new CompoundTag();
                String fields=input.substring(split+1,input.length()-1);
                if (!fields.isEmpty()) for (String field:fields.split(",",-1)) {
                    String[] kv=field.split("=",-1);
                    if (kv.length!=2 || kv[0].isEmpty() || kv[1].isEmpty() || props.contains(kv[0]))
                        throw new IllegalArgumentException("Invalid property "+field);
                    props.putString(kv[0],kv[1]);
                }
                block.put("Properties",props);
            }
            var fixed=(CompoundTag)convert(References.BLOCK_STATE,block,version);
            var props=fixed.getCompound("Properties");
            var suffix=new StringJoiner(",","[","]").setEmptyValue("");
            for (String name:new TreeSet<>(props.getAllKeys())) suffix.add(name+"="+props.getString(name));
            return fixed.getString("Name")+suffix;
        }
        return convert(switch(type) {
            case "ITEM_TYPE" -> References.ITEM_NAME;
            case "BIOME" -> References.BIOME;
            default -> throw new IllegalArgumentException(type);
        },StringTag.valueOf(input),version).getAsString();
    }
    public byte[] fixNbt(String type,byte[] input,int version) {
        return binary((CompoundTag)convert(switch(type) {
            case "CHUNK" -> References.CHUNK;
            case "BLOCK_ENTITY" -> References.BLOCK_ENTITY;
            case "ENTITY" -> References.ENTITY;
            default -> throw new IllegalArgumentException(type);
        },Objects.requireNonNull(compound(input)),version));
    }
    private void editable(ServerLevel level,BlockPos at) {
        if (!level.isInWorldBounds(at) || !level.hasChunkAt(at)) throw new IllegalStateException("Outside loaded world at "+at);
        var block=level.getBlockState(at).getBlock();
        if (!vanillaBlock(block)) throw new UnsupportedOperationException("No lossless adapter for "+BuiltInRegistries.BLOCK.getKey(block));
    }
    public byte[] tile(Position p) {
        var world=level(p.world());
        var at=pos(p);
        editable(world,at);
        var entity=world.getBlockEntity(at);
        return entity==null ? null : binary(entity.saveWithFullMetadata());
    }
    public boolean canPlace(Position p,String state) {
        var world=level(p.world());
        var at=pos(p);
        editable(world,at);
        return parseState(state).canSurvive(world,at);
    }
    public void updateBlock(Position p,boolean physics) {
        var world=level(p.world());
        var at=pos(p);
        editable(world,at);
        var current=world.getBlockState(at);
        world.sendBlockUpdated(at,current,current,2);
        if (physics) world.updateNeighborsAt(at,current.getBlock());
    }
    public boolean writeBlock(Position p,String state,byte[] data,boolean physics) {
        var world=level(p.world());
        var at=pos(p);
        editable(world,at);
        var next=parseState(state);
        if (!vanillaBlock(next.getBlock())) throw new UnsupportedOperationException("No lossless adapter for "+state);
        var old=world.getBlockState(at);
        var previous=world.getBlockEntity(at);
        if (old.hasBlockEntity() && previous==null) throw new IllegalStateException("Missing existing block entity");
        if (previous!=null && (previous.isRemoved() || !vanillaTile(previous,old))) return false;
        var saved=previous==null ? null : previous.saveWithFullMetadata();
        if (saved!=null) {
            binary(saved); // Validate the same size bound required to undo the edit.
            if (saved.contains("ForgeCaps") || saved.contains("ForgeData"))
                throw new UnsupportedOperationException("Cannot preserve Forge capabilities at "+at);
            // Do not clear a container whose inventory cannot survive a Bukkit
            // edit or undo. WorldEdit treats false as this position unchanged.
            if (nativePayload(saved) || nativeContents(previous,saved)) return false;
        }
        var payload=compound(data);
        if (payload!=null) {
            if (nativePayload(payload)) return false;
            if (!(next.getBlock() instanceof net.minecraft.world.level.block.EntityBlock provider))
                throw new IllegalArgumentException("NBT supplied for an ordinary block");
            var sample=provider.newBlockEntity(at,next);
            if (sample==null || !Objects.equals(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(sample.getType()).toString(),payload.getString("id")))
                throw new IllegalArgumentException("Block entity type mismatch");
            payload.putInt("x",at.getX());payload.putInt("y",at.getY());payload.putInt("z",at.getZ());
            if (!vanillaTile(sample,next)) return false;
            sample.load(payload.copy());
            if (nativeContents(sample,payload)) return false;
        }
        if (old==next && payload==null) return false;
        try {
            if (old.getBlock()!=next.getBlock() && previous instanceof net.minecraft.world.Clearable inventory)
                inventory.clearContent();
            if (old!=next && !world.setBlock(at,next,2)) throw new IllegalStateException("Block update refused at "+at);
            if (payload!=null) {
                var target=Objects.requireNonNull(world.getBlockEntity(at),"No block entity created at "+at);
                target.load(payload);
                target.setChanged();
                world.sendBlockUpdated(at,old,next,2);
            }
        } catch (RuntimeException failure) {
            if (world.getBlockState(at)!=old) world.setBlock(at,old,2);
            if (saved!=null) {
                var restore=Objects.requireNonNull(world.getBlockEntity(at),"Failed to restore "+at);
                restore.load(saved);
                restore.setChanged();
                world.sendBlockUpdated(at,next,old,2);
            }
            throw failure;
        }
        if (physics) world.updateNeighborsAt(at,next.getBlock());
        return true;
    }
    public boolean setBlock(Position p,String material,boolean physics) {
        var world=level(p.world());
        var at=pos(p);
        if (!world.hasChunkAt(at) || !world.isInWorldBounds(at)) return false;
        var key=Objects.requireNonNull(ResourceLocation.tryParse(material),"Invalid material");
        var block=BuiltInRegistries.BLOCK.getOptional(key).orElseThrow(()->new IllegalArgumentException("Unknown block "+key));
        return changeBlock(world,at,block.defaultBlockState(),physics);
    }
    boolean inPluginDispatch() { return primary() && pluginDispatchDepth>0; }
    public boolean dispatch(UUID id,String command) {
        owner();
        var source=id==null ? server.createCommandSourceStack() : player(id).createCommandSourceStack();
        pluginDispatchDepth++;
        try { return server.getCommands().performPrefixedCommand(source,command)>0; }
        finally { pluginDispatchDepth--; }
    }
    public void updateCommands(UUID id) { owner();server.getCommands().sendCommands(player(id)); }
    public void commands(Set<String> labels) { owner();registration.accept(labels); }
}
