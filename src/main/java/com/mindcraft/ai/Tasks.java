package com.mindcraft.ai;

import java.util.*;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ClipContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Task queue entries. tick() returns true when done, throws IllegalStateException to fail (queue is cleared and the owner is told). */
public final class Tasks {
    public static abstract class Task {
        public int age; public int limit = 6000;
        public abstract boolean tick(AiNpcEntity n);
        public abstract String describe();
    }

    /** Old name kept for the crafting planner and survival building. */
    public static class CollectTask extends MineTask { public CollectTask(String kind, int target) { super(kind, target); } }

    /** Mines/chops N of something (logs, stone, sand, any ore). Scans the area, walks, tunnels, digs down to the right depth, climbs trees. */
    public static class MineTask extends Task {
        static final int NONE = Integer.MIN_VALUE;
        static final Map<String, Integer> ORE_DEPTH = Map.of("coal", 48, "copper", 40, "iron", 16, "lapis", 0, "gold", -16, "redstone", -56, "diamond", -54);
        final String kind; final int target, digY;
        int start, have, prog, scanCd, fails, sinceMove, steps, danger, moveWait, goalY;
        BlockPos tgt, breakPos; Direction dir; Vec3 lastPos = Vec3.ZERO; boolean hover; final Set<BlockPos> bad = new HashSet<>();

        public MineTask(String kind, int target) { this(kind, target, NONE); }
        public MineTask(String kind, int target, int digY) { this.kind = norm(kind); this.target = target; this.digY = digY; limit = digY == NONE ? 9000 + target * 700 : 9000; }
        public String describe() { return digY != NONE ? "digging down to y=" + digY : "mining " + kind + " (" + Math.max(0, have) + "/" + target + ")"; }

        static boolean has(String s, String... w) { for (String x : w) if (s.contains(x)) return true; return false; }
        public static String norm(String w) {
            String s = w.toLowerCase().trim().replace(' ', '_');
            if (has(s, "elmas", "diamond")) return "diamond";
            if (has(s, "kömür", "komur", "coal")) return "coal";
            if (has(s, "demir", "iron")) return "iron";
            if (has(s, "altın", "altin", "gold")) return "gold";
            if (has(s, "bakır", "bakir", "copper")) return "copper";
            if (has(s, "kızıltaş", "kiziltas", "redstone")) return "redstone";
            if (has(s, "lapis")) return "lapis";
            if (has(s, "zümrüt", "zumrut", "emerald")) return "emerald";
            if (has(s, "odun", "wood", "log", "tree", "ağaç", "agac", "kütük", "kutuk")) return "log";
            if (has(s, "cobble", "taş", "tas", "stone")) return "cobblestone";
            if (has(s, "kum", "sand")) return "sand";
            if (has(s, "toprak", "dirt")) return "dirt";
            if (has(s, "çakıl", "cakil", "gravel")) return "gravel";
            return s;
        }
        public static int tier(String k) { return switch (k) { case "coal", "cobblestone" -> 0; case "copper", "iron", "lapis" -> 1; case "gold", "redstone", "diamond", "emerald" -> 2; default -> -1; }; }
        static String path(BlockState s) { var k = ForgeRegistries.BLOCKS.getKey(s.getBlock()); return k == null ? "" : k.getPath(); }
        static boolean blockMatches(String k, BlockState s) {
            if (s.isAir()) return false;
            return switch (k) {
                case "log" -> s.is(BlockTags.LOGS);
                case "cobblestone" -> s.is(Blocks.STONE) || s.is(Blocks.COBBLESTONE);
                case "sand" -> s.is(BlockTags.SAND);
                case "dirt" -> s.is(Blocks.DIRT) || s.is(Blocks.GRASS_BLOCK);
                case "gravel" -> s.is(Blocks.GRAVEL);
                case "coal", "iron", "gold", "copper", "redstone", "lapis", "diamond", "emerald" -> { String p = path(s); yield p.equals(k + "_ore") || p.equals("deepslate_" + k + "_ore"); }
                default -> path(s).contains(k);
            };
        }
        static boolean itemMatches(String k, ItemStack s) {
            return switch (k) {
                case "log" -> s.is(ItemTags.LOGS);
                case "cobblestone" -> s.is(Items.COBBLESTONE);
                case "sand" -> s.is(ItemTags.SAND);
                case "coal" -> s.is(Items.COAL);
                case "iron" -> s.is(Items.RAW_IRON);
                case "gold" -> s.is(Items.RAW_GOLD);
                case "copper" -> s.is(Items.RAW_COPPER);
                case "redstone" -> s.is(Items.REDSTONE);
                case "lapis" -> s.is(Items.LAPIS_LAZULI);
                case "diamond" -> s.is(Items.DIAMOND);
                case "emerald" -> s.is(Items.EMERALD);
                case "dirt" -> s.is(Items.DIRT);
                case "gravel" -> s.is(Items.GRAVEL);
                default -> { var key = ForgeRegistries.ITEMS.getKey(s.getItem()); yield key != null && key.getPath().contains(k); }
            };
        }

        public boolean tick(AiNpcEntity n) {
            ServerLevel lvl = (ServerLevel) n.level();
            boolean digging = digY != NONE;
            if (hover) { n.setNoGravity(true); n.setDeltaMovement(Vec3.ZERO); } else n.setNoGravity(false);
            if (age == 1) start = digging ? 0 : n.countMatching(s -> itemMatches(kind, s));
            have = digging ? 0 : n.countMatching(s -> itemMatches(kind, s)) - start;
            if (digging ? n.getBlockY() <= digY : have >= target) { n.setNoGravity(false); return true; }
            if (breakPos != null) { stepBreak(n, lvl); return false; }
            if (n.tickCount % 20 == 0) { sinceMove = n.position().distanceToSqr(lastPos) < 0.25 ? sinceMove + 1 : 0; lastPos = n.position(); }
            if (digging) { explore(n, lvl); return false; }
            if (tgt != null && !blockMatches(kind, lvl.getBlockState(tgt))) tgt = null;
            if (tgt == null) {
                if (scanCd <= 0) { scanCd = 20; tgt = find(n, lvl); if (tgt == null) fails++; else { fails = 0; sinceMove = 0; hover = false; } } else scanCd--;
                if (tgt == null) { explore(n, lvl); return false; }
            }
            Vec3 c = Vec3.atCenterOf(tgt), eye = n.getEyePosition();
            if (eye.distanceToSqr(c) <= 20.0) {
                BlockHitResult hit = lvl.clip(new ClipContext(eye, c, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, n));
                BlockPos hp = hit.getBlockPos();
                breakPos = hit.getType() == HitResult.Type.MISS || hp.equals(tgt) ? tgt : hp; prog = 0;
                return false;
            }
            if (kind.equals("log") && tgt.getY() > n.getBlockY() + 3 && Math.abs(tgt.getX() - n.getBlockX()) + Math.abs(tgt.getZ() - n.getBlockZ()) <= 10) {
                for (Direction d : Direction.Plane.HORIZONTAL) { // climb the tree: hover next to the trunk at that height
                    BlockPos adj = tgt.relative(d);
                    if (lvl.getBlockState(adj).isAir() && lvl.getBlockState(adj.above()).isAir()) { n.teleportTo(adj.getX() + .5, adj.getY(), adj.getZ() + .5); hover = true; return false; }
                }
            }
            if (sinceMove >= 4) { sinceMove = 0; if (!tunnel(n, lvl, tgt)) { bad.add(tgt); tgt = null; } return false; }
            if (n.tickCount % 10 == 0 || n.getNavigation().isDone()) {
                Path pth = n.getNavigation().createPath(tgt, 1);
                if (pth != null && pth.canReach()) n.getNavigation().moveTo(pth, 1.25);
                else if (!tunnel(n, lvl, tgt)) { bad.add(tgt); tgt = null; }
            }
            return false;
        }

        private void stepBreak(AiNpcEntity n, ServerLevel lvl) {
            BlockState st = lvl.getBlockState(breakPos);
            if (st.isAir()) { breakPos = null; prog = 0; return; }
            float hard = st.getDestroySpeed(lvl, breakPos);
            if (hard < 0) { bad.add(breakPos); if (breakPos.equals(tgt)) tgt = null; breakPos = null; return; }
            n.getNavigation().stop();
            n.equipBestTool(st);
            n.getLookControl().setLookAt(breakPos.getX() + .5, breakPos.getY() + .5, breakPos.getZ() + .5);
            boolean creative = n.isCreativeMode();
            ItemStack tool = n.getMainHandItem();
            boolean ok = creative || !st.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(st);
            float spd = creative ? 100f : Math.max(1f, tool.getDestroySpeed(st));
            int need = (int) Math.max(2, hard * (ok ? 30 : 100) / spd / Math.max(1, n.gatherSpeed));
            prog++;
            if (prog % 4 == 0) n.swing(InteractionHand.MAIN_HAND);
            lvl.destroyBlockProgress(n.getId(), breakPos, Math.min(9, prog * 10 / need));
            if (prog >= need) {
                List<ItemStack> drops = ok ? Block.getDrops(st, lvl, breakPos, lvl.getBlockEntity(breakPos), n, tool) : List.of();
                lvl.destroyBlock(breakPos, false, n);
                lvl.destroyBlockProgress(n.getId(), breakPos, -1);
                for (ItemStack d : drops) n.give(d);
                prog = 0; breakPos = null;
            }
        }

        BlockPos find(AiNpcEntity n, ServerLevel lvl) {
            boolean ore = tier(kind) >= 0;
            int R = ore ? 16 : 20, VY = ore ? 16 : 10;
            BlockPos o = n.blockPosition(), best = null; double bd = Double.MAX_VALUE;
            for (int dx = -R; dx <= R; dx++) for (int dz = -R; dz <= R; dz++) for (int dy = -VY; dy <= VY; dy++) {
                BlockPos p = o.offset(dx, dy, dz);
                if (p.getY() < lvl.getMinBuildHeight() || p.getY() >= lvl.getMaxBuildHeight() || bad.contains(p) || !lvl.isLoaded(p)) continue;
                if (!blockMatches(kind, lvl.getBlockState(p))) continue;
                double dd = p.distSqr(o) + (kind.equals("log") && p.getY() > o.getY() + 3 ? 60 : 0);
                if (dd < bd) { bd = dd; best = p; }
            }
            return best;
        }

        private boolean tunnel(AiNpcEntity n, ServerLevel lvl, BlockPos t) {
            BlockPos f = n.blockPosition();
            int dx = t.getX() - f.getX(), dy = t.getY() - f.getY(), dz = t.getZ() - f.getZ(), sx = 0, sz = 0;
            if (Math.abs(dx) >= Math.abs(dz)) sx = Integer.signum(dx); else sz = Integer.signum(dz);
            return advance(n, lvl, f, sx, sz, dy < -1);
        }

        /** One digging step (clears 2-3 blocks, then moves into the tunnel). Returns false if the way is dangerous (lava, big drop). */
        private boolean advance(AiNpcEntity n, ServerLevel lvl, BlockPos f, int sx, int sz, boolean down) {
            BlockPos next = new BlockPos(f.getX() + sx, down ? f.getY() - 1 : f.getY(), f.getZ() + sz);
            List<BlockPos> cells = new ArrayList<>();
            if (down && (sx != 0 || sz != 0)) cells.add(next.above(2));
            if (!(down && sx == 0 && sz == 0)) cells.add(next.above());
            cells.add(next);
            for (BlockPos c : cells) {
                BlockState s = lvl.getBlockState(c);
                if (s.getFluidState().is(FluidTags.LAVA)) return false;
                if (!s.getCollisionShape(lvl, c).isEmpty()) { if (s.getDestroySpeed(lvl, c) < 0) return false; breakPos = c; prog = 0; return true; }
            }
            for (Direction d : Direction.values()) if (lvl.getFluidState(next.relative(d)).is(FluidTags.LAVA)) return false;
            int air = 0;
            for (int i = 1; i <= 4; i++) { BlockPos b = next.below(i); if (lvl.getBlockState(b).getCollisionShape(lvl, b).isEmpty() && lvl.getFluidState(b).isEmpty()) air++; else break; }
            if (air >= 4) return false;
            if (++moveWait < 3) return true;
            moveWait = 0;
            n.teleportTo(next.getX() + .5, next.getY(), next.getZ() + .5);
            return true;
        }

        private void explore(AiNpcEntity n, ServerLevel lvl) {
            boolean deep = digY != NONE || ORE_DEPTH.containsKey(kind) || kind.equals("cobblestone");
            if (deep) {
                hover = false;
                if (dir == null) { dir = Direction.Plane.HORIZONTAL.getRandomDirection(n.getRandom()); goalY = digY != NONE ? digY : kind.equals("cobblestone") ? n.getBlockY() - 4 : ORE_DEPTH.getOrDefault(kind, n.getBlockY()); }
                if (++steps > 900) throw new IllegalStateException("I couldn't find any " + kind + " (searched underground)");
                BlockPos f = n.blockPosition();
                if (!advance(n, lvl, f, dir.getStepX(), dir.getStepZ(), f.getY() > goalY + 1)) { if (++danger > 10) throw new IllegalStateException("it's too dangerous to dig here"); dir = dir.getClockWise(); }
                else if (steps % 60 == 0) dir = dir.getClockWise();
                return;
            }
            if (fails > 14) throw new IllegalStateException("I can't find any " + kind + " nearby");
            if (n.tickCount % 40 == 0 || n.getNavigation().isDone()) { Vec3 v = DefaultRandomPos.getPos(n, 20, 6); if (v != null) n.getNavigation().moveTo(v.x, v.y, v.z, 1.1); }
        }
    }

    /** Forges an iron pickaxe from 3 iron (smelting is simulated) so the NPC can mine gold, redstone and diamonds. */
    public static class IronPickTask extends Task {
        public String describe() { return "forging an iron pickaxe"; }
        public boolean tick(AiNpcEntity n) {
            if (age < 30) return false;
            if (!n.takeMatching(s -> s.is(Items.RAW_IRON) || s.is(Items.IRON_INGOT), 3)) throw new IllegalStateException("I need 3 iron for an iron pickaxe");
            if (!n.takeMatching(s -> s.is(ItemTags.PLANKS), 2)) n.takeMatching(s -> s.is(ItemTags.LOGS), 1);
            n.give(new ItemStack(Items.IRON_PICKAXE));
            n.swing(InteractionHand.MAIN_HAND);
            return true;
        }
    }

    public static class CraftTask extends Task {
        final String item; final int crafts;
        public CraftTask(String item, int crafts) { this.item = item; this.crafts = crafts; }
        public String describe() { return "crafting " + item; }
        public boolean tick(AiNpcEntity n) {
            if (age < 15) return false;
            if (!Crafting.craft(n, item, crafts)) throw new IllegalStateException("missing materials for " + item);
            n.swing(InteractionHand.MAIN_HAND);
            return true;
        }
    }

    public static class GoToOwnerTask extends Task {
        final boolean give;
        public GoToOwnerTask(boolean give) { this.give = give; limit = 2400; }
        public String describe() { return give ? "bringing items" : "coming to you"; }
        public boolean tick(AiNpcEntity n) {
            Player o = n.owner();
            if (o == null) throw new IllegalStateException("owner not nearby");
            double d = n.distanceTo(o);
            if (d > 40) n.teleportTo(o.getX(), o.getY(), o.getZ());
            if (d > 3.0) {
                if (n.tickCount % 10 == 0 || n.getNavigation().isDone()) n.getNavigation().moveTo(o, 1.2);
                return false;
            }
            n.getNavigation().stop();
            if (give) {
                for (int i = 0; i < n.inv.getContainerSize(); i++) {
                    ItemStack s = n.inv.removeItemNoUpdate(i);
                    if (s.isEmpty()) continue;
                    o.getInventory().add(s);
                    if (!s.isEmpty()) o.drop(s, false);
                }
            }
            return true;
        }
    }
    public static class BuildTask extends Task {
        final List<Build.Placement> list; final BlockPos stand; final Survival.Analysis an; int idx, stuck, bank;
        public BuildTask(List<Build.Placement> l, BlockPos stand, Survival.Analysis an) { list = l; this.stand = stand; this.an = an; limit = 60000; }
        private void pay(AiNpcEntity n, int i) {
            switch (an.kind[i]) {
                case Survival.ITEM -> { Item w = an.item[i]; if (!n.takeMatching(s -> s.is(w), 1)) throw new IllegalStateException("I ran out of " + w.getDescription().getString()); }
                case Survival.WOOD -> {
                    int u = an.units[i];
                    while (bank < u) { if (n.takeMatching(s -> s.is(ItemTags.PLANKS), 1)) bank++; else if (n.takeMatching(s -> s.is(ItemTags.LOGS), 1)) bank += 4; else throw new IllegalStateException("I ran out of wood"); }
                    bank -= u;
                }
                case Survival.STONE -> { if (!n.takeMatching(s -> s.is(Items.COBBLESTONE), an.units[i])) throw new IllegalStateException("I ran out of cobblestone"); }
                case Survival.GLASS -> { if (!n.takeMatching(s -> s.is(ItemTags.SAND), 1)) throw new IllegalStateException("I ran out of sand"); }
                default -> {}
            }
        }
        public String describe() { return "building (" + idx + "/" + list.size() + ")"; }
        public boolean tick(AiNpcEntity n) {
            ServerLevel lvl = (ServerLevel) n.level();
            if (age == 1) { n.lastBuild = new ArrayList<>(); n.teleportTo(stand.getX() + .5, stand.getY(), stand.getZ() + .5); }
            if (idx >= list.size()) return true;
            BlockPos next = list.get(idx).pos();
            if (n.distanceToSqr(Vec3.atCenterOf(next)) > 400) {
                if (n.tickCount % 10 == 0 || n.getNavigation().isDone()) {
                    boolean ok = n.getNavigation().moveTo(next.getX() + .5, next.getY(), next.getZ() + .5, 1.3);
                    if (!ok || ++stuck > 12) { BlockPos top = lvl.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, next); n.teleportTo(top.getX() + .5, top.getY(), top.getZ() + .5); stuck = 0; }
                }
                return false;
            }
            int per = n.buildSpeed * (an == null ? 3 : 1);
            for (int k = 0; k < per && idx < list.size(); k++) {
                Build.Placement p = list.get(idx);
                if (n.distanceToSqr(Vec3.atCenterOf(p.pos())) > 576) break;
                BlockPos feet = n.blockPosition();
                if (p.pos().equals(feet) || p.pos().equals(feet.above())) n.teleportTo(stand.getX() + .5, stand.getY(), stand.getZ() + .5);
                if (an != null) pay(n, idx);
                n.lastBuild.add(new Object[]{p.pos(), lvl.getBlockState(p.pos())});
                lvl.setBlock(p.pos(), p.state(), 3);
                idx++;
            }
            BlockPos cur = list.get(Math.min(idx, list.size() - 1)).pos();
            n.getLookControl().setLookAt(cur.getX() + .5, cur.getY() + .5, cur.getZ() + .5);
            if (n.tickCount % 4 == 0) n.swing(InteractionHand.MAIN_HAND);
            if (n.tickCount % 3 == 0) lvl.playSound(null, cur, list.get(Math.min(idx, list.size() - 1)).state().getSoundType().getPlaceSound(), net.minecraft.sounds.SoundSource.BLOCKS, 0.7f, 1f);
            return idx >= list.size();
        }
    }

    public static class UndoTask extends Task {
        public String describe() { return "undoing the last build"; }
        public boolean tick(AiNpcEntity n) {
            ServerLevel lvl = (ServerLevel) n.level();
            List<Object[]> l = n.lastBuild;
            if (age == 1 && l.isEmpty()) throw new IllegalStateException("nothing to undo");
            for (int k = 0; k < 40 && !l.isEmpty(); k++) {
                Object[] e = l.remove(l.size() - 1);
                lvl.setBlock((BlockPos) e[0], (net.minecraft.world.level.block.state.BlockState) e[1], 3);
            }
            return l.isEmpty();
        }
    }

    public static class GoToPosTask extends Task {
        final double x, y, z; int stuck;
        public GoToPosTask(double x, double y, double z) { this.x = x; this.y = y; this.z = z; limit = 1800; }
        public String describe() { return "walking to " + (int) x + " " + (int) y + " " + (int) z; }
        public boolean tick(AiNpcEntity n) {
            if (n.distanceToSqr(x, y, z) < 6.25) { n.getNavigation().stop(); return true; }
            if (n.tickCount % 10 == 0 || n.getNavigation().isDone()) {
                if (!n.getNavigation().moveTo(x, y, z, 1.2) && ++stuck > 5) throw new IllegalStateException("I can't reach that spot");
            }
            return false;
        }
    }
    private Tasks() {}
}
