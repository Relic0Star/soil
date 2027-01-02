package dev.regionforgeprobe;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;

/** A real furnace recipe for explicitly marked, disposable rf-recipes worlds only. */
final class RecipeProbe {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("regionforgeprobe", "observed_smelting");
    private Round round;

    private static final class Observed extends SmeltingRecipe {
        final Thread owner = Thread.currentThread();
        final AtomicInteger matches = new AtomicInteger(), assemblies = new AtomicInteger();
        final AtomicInteger wrongMatches = new AtomicInteger(), wrongAssemblies = new AtomicInteger();
        volatile boolean armed;
        Observed() {
            super(ID, "", CookingBookCategory.MISC, Ingredient.of(Items.APPLE), new ItemStack(Items.GOLD_NUGGET), 0, 1200);
        }
        @Override public boolean matches(Container input, Level world) {
            boolean ok = super.matches(input, world);
            if (armed && ok && input instanceof FurnaceBlockEntity) {
                matches.incrementAndGet();
                if (Thread.currentThread() != owner) wrongMatches.incrementAndGet();
            }
            return ok;
        }
        @Override public ItemStack assemble(Container input, RegistryAccess access) {
            if (armed && input instanceof FurnaceBlockEntity) {
                assemblies.incrementAndGet();
                if (Thread.currentThread() != owner) wrongAssemblies.incrementAndGet();
            }
            return super.assemble(input, access);
        }
    }

    // Valid for the active serverTick lookup, without a vanilla cooking superclass.
    // Used only in the middle of a burn, in a server with no connected clients.
    private record Wrapped(Observed delegate) implements Recipe<Container> {
        @Override public boolean matches(Container input, Level level) { return delegate.matches(input, level); }
        @Override public ItemStack assemble(Container input, RegistryAccess access) { return delegate.assemble(input, access); }
        @Override public boolean canCraftInDimensions(int x, int y) { return delegate.canCraftInDimensions(x, y); }
        @Override public ItemStack getResultItem(RegistryAccess access) { return delegate.getResultItem(access); }
        @Override public ResourceLocation getId() { return ID; }
        @Override public RecipeSerializer<?> getSerializer() { return delegate.getSerializer(); }
        @Override public RecipeType<?> getType() { return delegate.getType(); }
    }

    private static final class Round {
        final RecipeManager manager;
        final List<Recipe<?>> original;
        final Observed observed = new Observed();
        final List<FurnaceBlockEntity> ovens = new ArrayList<>();
        long start, invalidatedAt = -1;
        int firstProgress = -1;
        Round(ServerLevel level) {
            manager = level.getRecipeManager();
            if (manager.byKey(ID).isPresent()) throw new IllegalStateException("Recipe already present");
            original = List.copyOf(manager.getRecipes());
        }
        void install(Recipe<?> recipe) {
            var list = new ArrayList<>(original);
            list.add(recipe);
            manager.replaceRecipes(list);
            if (manager.byKey(ID).orElseThrow() != recipe) throw new IllegalStateException("Recipe not installed");
        }
        void build(ServerLevel level) {
            install(observed);
            for (int x : new int[]{-384,384}) for (int z : new int[]{-384,384}) for (int i=0;i<8;i++) {
                var pos = new BlockPos(x+2+i,80,z+2);
                if (!level.isLoaded(pos) || !level.isEmptyBlock(pos)) throw new IllegalStateException("Unexpected test site");
                level.setBlock(pos, Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.LIT,true), 3);
                var oven = (FurnaceBlockEntity) level.getBlockEntity(pos);
                oven.setItem(0,new ItemStack(Items.APPLE));
                var tag = oven.saveWithoutMetadata();
                tag.putShort("BurnTime",(short)1600);
                tag.putShort("CookTime",(short)1);
                tag.putShort("CookTimeTotal",(short)1200);
                oven.load(tag);
                ovens.add(oven);
            }
        }
        int maxProgress() {
            int max = 0;
            for (var oven : ovens) max = Math.max(max,oven.saveWithoutMetadata().getShort("CookTime"));
            return max;
        }
        void report(ServerLevel level) {
            int invalid = 0, min = Integer.MAX_VALUE, max = 0;
            for (var oven : ovens) {
                var in = oven.getItem(0);
                if (oven.isRemoved() || !in.is(Items.APPLE) || in.getCount()!=1
                        || !oven.getItem(1).isEmpty() || !oven.getItem(2).isEmpty()) invalid++;
                int progress = oven.saveWithoutMetadata().getShort("CookTime");
                min = Math.min(min, progress);
                max = Math.max(max, progress);
            }
            System.out.println("RF_RECIPE_RESULT ovens="+ovens.size()+" invalid="+invalid+" minProgress="+min
                    +" maxProgress="+max+" measuredTicks="+(level.getGameTime()-start)+" matches="+observed.matches
                    +" assemblies="+observed.assemblies+" wrongMatches="+observed.wrongMatches
                    +" wrongAssemblies="+observed.wrongAssemblies+" firstProgress="+firstProgress);
        }
    }

    RecipeProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::commands);
        MinecraftForge.EVENT_BUS.addListener(this::frame);
    }
    private void frame(TickEvent.ServerTickEvent event) {
        if (round == null || event.phase != TickEvent.Phase.END || round.invalidatedAt < 0 || round.firstProgress >= 0) return;
        if (event.getServer().overworld().getGameTime() > round.invalidatedAt) round.firstProgress = round.maxProgress();
    }
    private void commands(RegisterCommandsEvent event) {
        var root = Commands.literal("rfrecipe").requires(s -> s.hasPermission(4));
        for (String op : List.of("build","arm","wrap","plain","empty","remove","report","restore"))
            root.then(Commands.literal(op).executes(c -> act(c.getSource().getServer().overworld(),op)));
        event.getDispatcher().register(root);
    }
    private int act(ServerLevel level, String op) {
        var root = level.getServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        if (!root.getFileName().toString().startsWith("rf-recipes-")
                || !Files.isRegularFile(Path.of(".regionforge-test-only"),LinkOption.NOFOLLOW_LINKS)) return 0;
        if (op.equals("build") && round == null) {
            round = new Round(level);
            round.build(level);
        } else {
            var r = round;
            if (r == null || r.manager != level.getRecipeManager()) return 0;
            switch (op) {
                case "arm" -> { r.start = level.getGameTime(); r.observed.armed = true; }
                case "wrap" -> r.install(new Wrapped(r.observed));
                case "plain" -> {
                    r.observed.armed = false;
                    r.invalidatedAt = -1;
                    r.firstProgress = -1;
                    r.install(new SmeltingRecipe(ID, "", CookingBookCategory.MISC, Ingredient.of(Items.APPLE),
                            new ItemStack(Items.GOLD_NUGGET), 0, 1200));
                }
                case "empty" -> {
                    var recipe = r.manager.byKey(ID).orElseThrow();
                    if (recipe.getClass() != SmeltingRecipe.class) throw new IllegalStateException("Not our plain recipe");
                    recipe.getResultItem(level.registryAccess()).setCount(0);
                    if (!recipe.getResultItem(level.registryAccess()).isEmpty()) throw new IllegalStateException("Expected mutable result");
                    r.invalidatedAt = level.getGameTime();
                }
                case "remove" -> {
                    r.manager.replaceRecipes(r.original);
                    if (r.manager.byKey(ID).isPresent()) throw new IllegalStateException("Recipe still present");
                    r.invalidatedAt = level.getGameTime();
                }
                case "report" -> r.report(level);
                case "restore" -> {
                    if (r.manager.byKey(ID).isPresent()) r.manager.replaceRecipes(r.original);
                    round = null;
                }
                default -> { return 0; }
            }
        }
        System.out.println("RF_RECIPE_OK "+op);
        return 1;
    }
}
