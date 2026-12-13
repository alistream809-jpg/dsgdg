package com.mindcraft.ai;

import java.util.*;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** Survival/hardcore building: works out what a structure costs, what the NPC already carries and what must be gathered first. */
public final class Survival {
    public static final byte FREE = 0, ITEM = 1, WOOD = 2, STONE = 3, GLASS = 4;

    public static final class Analysis {
        public List<Build.Placement> list; public byte[] kind; public int[] units; public Item[] item;
        public int needLogs, needCobble, needSand, subs;
    }

    public static Analysis analyze(AiNpcEntity n, List<Build.Placement> in) {
        Map<Item, Integer> avail = new HashMap<>();
        for (ItemStack s : n.allStacks()) if (!s.isEmpty()) avail.merge(s.getItem(), s.getCount(), Integer::sum);
        Analysis a = new Analysis();
        int sz = in.size();
        a.list = new ArrayList<>(sz); a.kind = new byte[sz]; a.units = new int[sz]; a.item = new Item[sz];
        int wood = 0, cobble = 0, sand = 0;
        for (int i = 0; i < sz; i++) {
            Build.Placement p = in.get(i);
            BlockState s = p.state(); Block b = s.getBlock();
            byte k; int u = 1; Item it = null;
            if (s.isAir() || s.is(Blocks.WATER) || s.is(Blocks.LAVA) || b instanceof BushBlock || b instanceof FlowerPotBlock || b instanceof CarpetBlock
                    || (s.hasProperty(DoorBlock.HALF) && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER)
                    || (s.hasProperty(BedBlock.PART) && s.getValue(BedBlock.PART) == BedPart.HEAD)) k = FREE;
            else {
                Item bi = b.asItem(); Integer av = bi == Items.AIR ? null : avail.get(bi);
                if (av != null && av > 0) { avail.put(bi, av - 1); k = ITEM; it = bi; }
                else if (s.is(BlockTags.PLANKS)) { k = WOOD; u = 1; }
                else if (s.is(BlockTags.LOGS)) { k = WOOD; u = 4; }
                else if (s.is(BlockTags.WOODEN_STAIRS) || s.is(BlockTags.WOODEN_SLABS) || s.is(BlockTags.WOODEN_FENCES) || s.is(BlockTags.FENCE_GATES)) { k = WOOD; u = 1; }
                else if (s.is(BlockTags.WOODEN_DOORS)) { k = WOOD; u = 3; }
                else if (s.is(BlockTags.WOODEN_TRAPDOORS)) { k = WOOD; u = 2; }
                else if (s.is(BlockTags.BEDS)) { k = WOOD; u = 6; }
                else if (s.is(Blocks.CHEST) || s.is(Blocks.BOOKSHELF)) { k = WOOD; u = 8; }
                else if (s.is(Blocks.CRAFTING_TABLE)) { k = WOOD; u = 4; }
                else if (s.is(Blocks.TORCH) || s.is(Blocks.WALL_TORCH) || s.is(Blocks.LANTERN) || s.is(Blocks.LADDER) || s.is(Blocks.SOUL_LANTERN)) { k = WOOD; u = 1; }
                else if (s.is(Blocks.FURNACE)) { k = STONE; u = 8; }
                else if (String.valueOf(net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(b)).contains("glass")) { k = GLASS; u = 1; }
                else if (s.getSoundType() == SoundType.STONE || s.getSoundType() == SoundType.DEEPSLATE || s.getSoundType() == SoundType.DEEPSLATE_BRICKS) { k = STONE; u = 1; }
                else { // not obtainable: use a wooden stand-in of the same shape
                    k = WOOD; a.subs++;
                    if (b instanceof StairBlock) s = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, s.getValue(StairBlock.FACING)).setValue(StairBlock.HALF, s.getValue(StairBlock.HALF));
                    else if (b instanceof SlabBlock) s = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, s.getValue(SlabBlock.TYPE));
                    else s = Blocks.OAK_PLANKS.defaultBlockState();
                }
            }
            a.list.add(s == p.state() ? p : new Build.Placement(p.pos(), s));
            a.kind[i] = k; a.units[i] = u; a.item[i] = it;
            if (k == WOOD) wood += u; else if (k == STONE) cobble += u; else if (k == GLASS) sand += u;
        }
        int haveWood = 0, haveCobble = 0, haveSand = 0;
        for (var e : avail.entrySet()) {
            ItemStack st = new ItemStack(e.getKey());
            if (st.is(ItemTags.PLANKS)) haveWood += e.getValue(); else if (st.is(ItemTags.LOGS)) haveWood += e.getValue() * 4;
            else if (st.is(Items.COBBLESTONE)) haveCobble += e.getValue(); else if (st.is(ItemTags.SAND)) haveSand += e.getValue();
        }
        a.needLogs = Math.max(0, (int) Math.ceil((wood - haveWood) / 4.0));
        a.needCobble = Math.max(0, cobble - haveCobble);
        a.needSand = Math.max(0, sand - haveSand);
        return a;
    }
    private Survival() {}
}
