package com.mindcraft.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraftforge.network.NetworkHooks;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.*;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

public class AiNpcEntity extends PathfinderMob {
    public enum Mode { STAY, FOLLOW, EXPLORE, GUARD }
    private static final EntityDataAccessor<Boolean> SITTING = SynchedEntityData.defineId(AiNpcEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<String> SKIN = SynchedEntityData.defineId(AiNpcEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> ACTIVITY = SynchedEntityData.defineId(AiNpcEntity.class, EntityDataSerializers.STRING);

    public UUID ownerId;
    public String ownerName = "";
    public final SimpleContainer inv = new SimpleContainer(27);
    public Mode mode = Mode.STAY;
    public String personality = "friendly";
    public final List<String> facts = new ArrayList<>();
    public final List<String[]> history = new ArrayList<>(); // {"U"|"A"|"S", text}
    public final Deque<Tasks.Task> tasks = new ArrayDeque<>();
    public boolean canAttack = true, canTakeDamage = true, protectOwner = false, attackHostile = false, busy = false, attackPlayers = false;
    public BlockPos guardPos;
    public ArrayList<Object[]> lastBuild = new ArrayList<>();
    public UUID forcedTarget;
    public ItemStack drawnGun = ItemStack.EMPTY;
    public int drawWait, shotFails;
    public int gatherSpeed = AiConfig.GATHER_SPEED.get(), buildSpeed = AiConfig.BUILD_PER_TICK.get(), lookRange = 16, shootRange = 32;
    public double detectRange = ((Number) AiConfig.DETECT_DISTANCE.get()).doubleValue();
    public boolean regenOn = true, attackOwnerOk = AiConfig.ATTACK_OWNER.get(), autoWeapon = true;
    public static final int CFG_N = 15;
    public String gameMode = "survival"; // survival | hardcore | creative (creative needs cheats)
    private boolean designing;
    private final Map<String, String> rawBySay = new HashMap<>();
    private String pendingText; private ServerPlayer pendingPlayer;
    private long lastAiMs;
    private int attackCd, shootCd;
    private boolean hadTasks, speedSet;

    public AiNpcEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        setPersistenceRequired();
        setCustomName(Component.literal("Steve"));
        setCustomNameVisible(true);
        for (EquipmentSlot es : EquipmentSlot.values()) setDropChance(es, 0f);
        if (getNavigation() instanceof GroundPathNavigation g) { g.setCanOpenDoors(true); g.setCanPassDoors(true); g.setCanFloat(true); }
        setPathfindingMalus(BlockPathTypes.LAVA, -1f);
        setPathfindingMalus(BlockPathTypes.DANGER_FIRE, -1f);
        setPathfindingMalus(BlockPathTypes.DAMAGE_FIRE, -1f);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 3).add(Attributes.FOLLOW_RANGE, 32);
    }

    @Override protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new OpenDoorGoal(this, true));
        goalSelector.addGoal(8, new StareGoal());
    }

    /** Idle behaviour: stand still and only turn the head to look at the nearest player. */
    private class StareGoal extends Goal {
        private Player p;
        StareGoal() { setFlags(EnumSet.of(Flag.LOOK)); }
        @Override public boolean canUse() {
            if (getTarget() != null) return false;
            p = level().getNearestPlayer(AiNpcEntity.this, lookRange);
            return p != null && !p.isSpectator();
        }
        @Override public boolean canContinueToUse() { return getTarget() == null && p != null && p.isAlive() && !p.isSpectator() && distanceToSqr(p) < 22 * 22; }
        @Override public void tick() { getLookControl().setLookAt(p, 40f, 40f); }
    }

    private boolean idleStill() { return !isSitting() && "idle".equals(activity()); }

    @Override protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override public void clientTick() {
                if (idleStill()) { // body stays put, only the head turns
                    float rel = Mth.wrapDegrees(yHeadRot - yBodyRot);
                    if (rel > 85f) yHeadRot = yBodyRot + 85f; else if (rel < -85f) yHeadRot = yBodyRot - 85f;
                } else super.clientTick();
            }
        };
    }

    @Override public boolean isPushable() { return !idleStill() && !isSitting() && super.isPushable(); }

    @Override protected void defineSynchedData() {
        super.defineSynchedData();
        entityData.define(SITTING, false);
        entityData.define(ACTIVITY, "idle");
        entityData.define(SKIN, "steve");
    }

    public boolean isSitting() { return entityData.get(SITTING); }
    public void setSitting(boolean b) { entityData.set(SITTING, b); if (b) getNavigation().stop(); }
    public String skinId() { return entityData.get(SKIN); }
    public void setSkin(String id) { entityData.set(SKIN, Skins.exists(id) ? id : "steve"); }
    public String activity() { return entityData.get(ACTIVITY); }
    public Player owner() { return ownerId == null ? null : level().getPlayerByUUID(ownerId); }
    public boolean canControl(Player p) { return p.getUUID().equals(ownerId) || p.hasPermissions(2); }

    // ---------------- inventory ----------------
    public static boolean matches(String name, ItemStack s) {
        if (s.isEmpty()) return false;
        if (name.equals("log")) return s.is(ItemTags.LOGS);
        if (name.equals("planks")) return s.is(ItemTags.PLANKS);
        Item it = Crafting.ITEMS.get(name);
        return it != null && s.is(it);
    }
    public int count(String name) {
        int c = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) if (matches(name, inv.getItem(i))) c += inv.getItem(i).getCount();
        if (matches(name, getMainHandItem())) c += getMainHandItem().getCount();
        return c;
    }
    public ItemStack consume(String name, int n) {
        ItemStack first = ItemStack.EMPTY; int left = n;
        for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!matches(name, s)) continue;
            int t = Math.min(left, s.getCount());
            if (first.isEmpty()) first = new ItemStack(s.getItem());
            s.shrink(t); left -= t;
            if (s.isEmpty()) inv.setItem(i, ItemStack.EMPTY);
        }
        ItemStack h = getMainHandItem();
        if (left > 0 && matches(name, h)) {
            int t = Math.min(left, h.getCount());
            if (first.isEmpty()) first = new ItemStack(h.getItem());
            h.shrink(t); left -= t;
            if (h.isEmpty()) setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        }
        inv.setChanged();
        return first;
    }
    public void give(ItemStack s) {
        s = s.copy();
        while (!s.isEmpty()) {
            ItemStack part = s.split(Math.min(s.getCount(), s.getMaxStackSize()));
            ItemStack rest = inv.addItem(part);
            if (!rest.isEmpty()) spawnAtLocation(rest);
        }
    }
    public boolean hasTool(String kind) { return count("stone_" + kind) + count("wooden_" + kind) > 0; }
    public void equipFor(String kind) {
        Item want = count("stone_" + kind) > 0 ? Crafting.ITEMS.get("stone_" + kind) : count("wooden_" + kind) > 0 ? Crafting.ITEMS.get("wooden_" + kind) : null;
        if (want == null || getMainHandItem().is(want)) return;
        for (int i = 0; i < inv.getContainerSize(); i++) if (inv.getItem(i).is(want)) { swapToHand(i); return; }
    }

    /** Swaps backpack slot with the main hand, so nothing is ever duplicated or lost. */
    public void swapToHand(int slot) {
        ItemStack s = inv.getItem(slot), h = getMainHandItem();
        inv.setItem(slot, h);
        setItemSlot(EquipmentSlot.MAINHAND, s);
    }

    public double weaponScore(ItemStack s) {
        if (s.isEmpty()) return 0;
        if (AiConfig.TACZ_SHOOT.get() && TaczCompat.isGun(s)) return 1000;
        double d = 0;
        for (AttributeModifier m : s.getAttributeModifiers(EquipmentSlot.MAINHAND).get(Attributes.ATTACK_DAMAGE)) d += m.getAmount();
        return d;
    }

    /** Holds the best weapon (TACZ gun > strongest melee item) found in hand or backpack. */
    public void equipBestWeapon() {
        double best = weaponScore(getMainHandItem()); int bi = -1;
        for (int i = 0; i < inv.getContainerSize(); i++) { double sc = weaponScore(inv.getItem(i)); if (sc > best + 0.01) { best = sc; bi = i; } }
        if (bi >= 0) swapToHand(bi);
    }

    private static final Set<String> WEAPON_WORDS = Set.of("weapon", "gun", "silah", "sword", "kılıç", "kilic", "rifle", "pistol", "tüfek", "tabanca");

    /** Holds an item chosen by name (registry id, display name, TACZ gun id, or a generic word like "gun"/"sword"). */
    public void equipByName(String q) {
        q = q.toLowerCase().trim();
        if (q.isEmpty()) throw new IllegalStateException("which item?");
        if (WEAPON_WORDS.contains(q)) {
            equipBestWeapon();
            if (weaponScore(getMainHandItem()) <= 0) throw new IllegalStateException("I have no weapon");
            return;
        }
        if (matchesQuery(q, getMainHandItem())) return;
        for (int i = 0; i < inv.getContainerSize(); i++) if (matchesQuery(q, inv.getItem(i))) { swapToHand(i); return; }
        throw new IllegalStateException("I don't have '" + q + "'");
    }

    private boolean matchesQuery(String q, ItemStack s) {
        if (s.isEmpty()) return false;
        ResourceLocation k = ForgeRegistries.ITEMS.getKey(s.getItem());
        String id = (k == null ? "" : k.toString()) + (s.hasTag() ? " " + s.getTag().getString("GunId") : "");
        return id.toLowerCase().contains(q.replace(' ', '_')) || s.getHoverName().getString().toLowerCase().contains(q);
    }

    public void unequipHands() {
        for (EquipmentSlot es : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) {
            ItemStack s = getItemBySlot(es);
            if (s.isEmpty()) continue;
            setItemSlot(es, ItemStack.EMPTY);
            give(s);
        }
    }

    // ---------------- server tick brain ----------------
    @Override protected void customServerAiStep() {
        flushPending();
        if (isNoGravity() && !(tasks.peek() instanceof Tasks.MineTask)) setNoGravity(false);
        if (tickCount % 200 == 0 && isCreativeMode()) { Player oo = owner(); if (oo == null || !oo.hasPermissions(2)) { gameMode = "survival"; canTakeDamage = true; } }
        super.customServerAiStep();
        if (!speedSet) { getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(AiConfig.SPEED.get()); speedSet = true; }
        if (regenOn && AiConfig.REGEN.get() && !gameMode.equals("hardcore") && tickCount % 80 == 0 && getHealth() < getMaxHealth()) heal(1f);
        if (attackCd > 0) attackCd--;
        if (shootCd > 0) shootCd--;
        if (isSitting()) { getNavigation().stop(); setAct("sitting"); return; }

        LivingEntity t = getTarget();
        if (t != null && !validTarget(t)) { if (forcedTarget != null && t.getUUID().equals(forcedTarget)) forcedTarget = null; setTarget(null); t = null; }
        if (t == null && tickCount % 10 == 0) acquireTarget();
        t = getTarget();
        if (t != null) { fight(t); return; }

        Tasks.Task cur = tasks.peek();
        if (cur != null) {
            hadTasks = true;
            setAct(cur.describe());
            try {
                cur.age++;
                if (cur.age > cur.limit) throw new IllegalStateException("took too long");
                if (cur.tick(this)) tasks.poll();
            } catch (IllegalStateException e) {
                failTasks(e.getMessage());
            }
            if (tasks.isEmpty() && hadTasks) { hadTasks = false; say(Lang.t("done")); }
            return;
        }
        Player o = owner();
        switch (mode) {
            case FOLLOW -> {
                setAct("following");
                if (o != null) {
                    double d = distanceTo(o);
                    if (d > 36) teleportTo(o.getX(), o.getY(), o.getZ());
                    else if (d > AiConfig.FOLLOW_DISTANCE.get() && (tickCount % 10 == 0 || getNavigation().isDone())) getNavigation().moveTo(o, 1.2);
                }
            }
            case EXPLORE -> {
                setAct("exploring");
                if (getNavigation().isDone() && tickCount % 40 == 0) { Vec3 v = DefaultRandomPos.getPos(this, 24, 8); if (v != null) getNavigation().moveTo(v.x, v.y, v.z, 1.0); }
            }
            case GUARD -> {
                setAct("guarding");
                if (guardPos != null && guardPos.distSqr(blockPosition()) > 64 && getNavigation().isDone()) getNavigation().moveTo(guardPos.getX() + .5, guardPos.getY(), guardPos.getZ() + .5, 1.0);
            }
            default -> setAct("idle");
        }
    }

    private void setAct(String a) { if (!a.equals(entityData.get(ACTIVITY))) entityData.set(ACTIVITY, a); }

    private boolean validPlayerTarget(Player p, double range) {
        return p.isAlive() && !p.isCreative() && !p.isSpectator() && distanceToSqr(p) <= range * range
                && (attackOwnerOk || !p.getUUID().equals(ownerId));
    }

    private boolean validTarget(LivingEntity t) {
        if (forcedTarget != null && t.getUUID().equals(forcedTarget)) return t.isAlive() && distanceToSqr(t) < 4096;
        if (!t.isAlive() || !canAttack || !AiConfig.ALLOW_COMBAT.get()) return false;
        if (t instanceof Player p) return attackPlayers && validPlayerTarget(p, detectRange * 2);
        return true;
    }

    private void fight(LivingEntity t) {
        setAct("fighting " + t.getName().getString());
        if (autoWeapon) equipBestWeapon();
        boolean ranged = AiConfig.TACZ_SHOOT.get() && TaczCompat.isGun(getMainHandItem());
        double d = distanceTo(t);
        boolean los = hasLineOfSight(t);
        if (ranged) {
            Vec3 from = getEyePosition(), to = t.getBoundingBox().getCenter();
            double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
            float yaw = (float) (Mth.atan2(dz, dx) * 57.29578) - 90f;
            float pitch = (float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 57.29578);
            setYRot(yaw); yHeadRot = yaw; setXRot(pitch);
            getLookControl().setLookAt(t, 60f, 60f);
            if (d > 20 || !los) { if (tickCount % 8 == 0 || getNavigation().isDone()) getNavigation().moveTo(t, 1.15); }
            else getNavigation().stop();
            if (los && d <= shootRange && shootCd <= 0) {
                boolean ok = TaczCompat.shoot(this, pitch, yaw);
                shootCd = 3;
                if (ok) shotFails = 0;
                else if (!TaczCompat.usable() || ++shotFails >= 14) { gunFallback(t); shootCd = 10; }
            }
            if (d < 2.0 && attackCd <= 0) { swing(InteractionHand.MAIN_HAND); doHurtTarget(t); attackCd = 20; }
            return;
        }
        if (tickCount % 8 == 0 || getNavigation().isDone()) getNavigation().moveTo(t, 1.25);
        getLookControl().setLookAt(t, 30f, 30f);
        if (distanceToSqr(t) <= 4.0 && attackCd <= 0) { swing(InteractionHand.MAIN_HAND); doHurtTarget(t); attackCd = 20; }
    }

    /** Used when the TACZ API cannot fire: a hitscan shot with tracer particles and sound, so the NPC still hits with its gun. */
    private void gunFallback(LivingEntity t) {
        if (!AiConfig.TACZ_FALLBACK.get() || !(level() instanceof ServerLevel sl)) return;
        Vec3 from = getEyePosition(), to = t.getBoundingBox().getCenter(), d = to.subtract(from);
        int steps = Math.min(48, (int) (d.length() * 2));
        for (int i = 1; i <= steps; i++) { Vec3 q = from.add(d.scale((double) i / steps)); sl.sendParticles(ParticleTypes.CRIT, q.x, q.y, q.z, 1, 0, 0, 0, 0); }
        playSound(SoundEvents.FIREWORK_ROCKET_BLAST, 1.0f, 1.5f);
        t.hurt(damageSources().mobAttack(this), AiConfig.TACZ_FALLBACK_DMG.get().floatValue());
    }

    /** Orders an attack on a named target: player name, mob name ("zombie"), "hostile", or "me". */
    public void attackNamed(String q) {
        q = q.toLowerCase().trim();
        Player o = owner();
        boolean anyHostile = q.isEmpty() || Set.of("hostile", "monster", "mob", "enemy", "nearest", "düşman", "dusman", "canavar").contains(q);
        boolean me = Set.of("me", "owner", "beni", "bana", "ben").contains(q);
        LivingEntity best = null; double bd = Double.MAX_VALUE;
        for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class, getBoundingBox().inflate(32), x -> x != this && x.isAlive())) {
            if (e instanceof AiNpcEntity) continue;
            ResourceLocation k = ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
            String id = k == null ? "" : k.getPath();
            boolean match = anyHostile ? e instanceof Monster : me ? e == o : q.equals("player") || q.equals("oyuncu") ? (e instanceof Player && e != o)
                    : e.getName().getString().toLowerCase().contains(q) || id.contains(q.replace(' ', '_'));
            if (!match) continue;
            double d = distanceToSqr(e);
            if (d < bd) { bd = d; best = e; }
        }
        if (best == null) throw new IllegalStateException("no target '" + q + "' nearby");
        forcedTarget = best.getUUID(); canAttack = true; setSitting(false); setTarget(best);
    }

    /** Starts building: placed where the owner looks, front of the building facing the owner. */
    public void startBuild(Build.Plan plan) {
        ServerLevel lvl = (ServerLevel) level();
        Player o = owner();
        BlockPos origin; Direction front;
        if (o != null) {
            HitResult hr = o.pick(48, 1f, false);
            if (hr instanceof BlockHitResult bh && hr.getType() == HitResult.Type.BLOCK) origin = bh.getDirection() == Direction.UP ? bh.getBlockPos() : bh.getBlockPos().relative(bh.getDirection());
            else origin = o.blockPosition().relative(o.getDirection(), 8).below();
            front = o.getDirection().getOpposite();
        } else { origin = blockPosition().relative(getDirection(), 6).below(); front = getDirection().getOpposite(); }
        Build.Result r = Build.layout(plan, lvl, origin, front);
        BlockPos sp = r.center().relative(front, r.depth() / 2 + 3);
        BlockPos stand = lvl.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, sp);
        if (isCreativeMode()) { tasks.add(new Tasks.BuildTask(r.list(), stand, null)); return; }
        Survival.Analysis an = Survival.analyze(this, r.list());
        if (an.needCobble > 0 && !hasTool("pickaxe")) { try { ActionExecutor.run(this, Reply.act("craft", "item", "stone_pickaxe", "count", 1)); } catch (Exception e) { addHistory("S", "can't make a pickaxe: " + e.getMessage()); } }
        if (an.needLogs > 0) tasks.add(new Tasks.CollectTask("log", an.needLogs));
        if (an.needCobble > 0) tasks.add(new Tasks.CollectTask("cobblestone", an.needCobble));
        if (an.needSand > 0) tasks.add(new Tasks.CollectTask("sand", an.needSand));
        if (an.needLogs + an.needCobble + an.needSand > 0) addHistory("S", "Gathering first: " + an.needLogs + " logs, " + an.needCobble + " cobblestone, " + an.needSand + " sand" + (an.subs > 0 ? " (" + an.subs + " blocks swapped for wood)" : ""));
        tasks.add(new Tasks.BuildTask(an.list, stand, an));
    }

    private void flushPending() {
        if (pendingText == null || busy || System.currentTimeMillis() - lastAiMs < AiConfig.MIN_REQUEST_MS.get()) return;
        ServerPlayer p = pendingPlayer; String t = pendingText;
        pendingText = null; pendingPlayer = null;
        if (p != null && !p.hasDisconnected()) handleChat(p, t);
    }

    private void acquireTarget() {
        if (!canAttack || !AiConfig.ALLOW_COMBAT.get()) return;
        double r = detectRange;
        if (attackPlayers) { // only survival/adventure players; creative and spectator players are ignored
            Player bp = null; double bpd = Double.MAX_VALUE;
            for (Player p : level().players()) {
                if (!validPlayerTarget(p, r) || !hasLineOfSight(p)) continue;
                double d = distanceToSqr(p);
                if (d < bpd) { bpd = d; bp = p; }
            }
            if (bp != null) { setTarget(bp); return; }
        }
        if (!(attackHostile || protectOwner)) return;
        Player o = owner();
        Monster best = null; double bd = Double.MAX_VALUE;
        for (Monster m : level().getEntitiesOfClass(Monster.class, getBoundingBox().inflate(r), Monster::isAlive)) {
            boolean threatensOwner = protectOwner && o != null && (m.getTarget() == o || m.distanceTo(o) < 6);
            if (!attackHostile && !threatensOwner) continue;
            double d = distanceToSqr(m);
            if (d < bd) { bd = d; best = m; }
        }
        if (best != null) setTarget(best);
    }

    public void failTasks(String why) {
        tasks.clear(); hadTasks = false; getNavigation().stop();
        say(Lang.t("fail") + why);
    }

    @Override public boolean hurt(DamageSource src, float amt) {
        if (!canTakeDamage && !src.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return false;
        if (src.is(DamageTypes.IN_WALL) && tasks.peek() instanceof Tasks.BuildTask) return false;
        return super.hurt(src, amt);
    }

    @Override protected void dropCustomDeathLoot(DamageSource s, int looting, boolean recentlyHit) {
        super.dropCustomDeathLoot(s, looting, recentlyHit);
        for (int i = 0; i < inv.getContainerSize(); i++) spawnAtLocation(inv.getItem(i));
        for (EquipmentSlot es : EquipmentSlot.values()) spawnAtLocation(getItemBySlot(es));
    }

    @Override protected InteractionResult mobInteract(Player pl, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND || !pl.getItemInHand(hand).isEmpty()) return super.mobInteract(pl, hand);
        if (level().isClientSide) return InteractionResult.SUCCESS;
        if (pl instanceof ServerPlayer sp) {
            if (!canControl(sp)) sp.displayClientMessage(Component.literal("This NPC belongs to " + ownerName + "."), true);
            else if (sp.isShiftKeyDown()) openInventory(sp);
            else sendState(sp, true);
        }
        return InteractionResult.CONSUME;
    }

    public void openInventory(ServerPlayer sp) {
        NetworkHooks.openScreen(sp, new SimpleMenuProvider((id, pinv, pl) -> new NpcMenu(id, pinv, this), getName()), buf -> buf.writeInt(getId()));
    }

    // ---------------- inventory helpers ----------------
    public List<ItemStack> allStacks() {
        List<ItemStack> l = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) l.add(inv.getItem(i));
        l.add(getMainHandItem()); l.add(getOffhandItem());
        return l;
    }
    public int countMatching(java.util.function.Predicate<ItemStack> f) { int c = 0; for (ItemStack s : allStacks()) if (!s.isEmpty() && f.test(s)) c += s.getCount(); return c; }
    /** Removes exactly `n` matching items (backpack first, then hands). All-or-nothing. */
    public boolean takeMatching(java.util.function.Predicate<ItemStack> f, int n) {
        if (countMatching(f) < n) return false;
        int left = n;
        for (ItemStack s : allStacks()) { if (left <= 0) break; if (!s.isEmpty() && f.test(s)) { int t = Math.min(left, s.getCount()); s.shrink(t); left -= t; } }
        for (EquipmentSlot es : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) if (getItemBySlot(es).isEmpty()) setItemSlot(es, ItemStack.EMPTY);
        inv.setChanged();
        return true;
    }

    public void equipBestTool(BlockState st) {
        ItemStack hand = getMainHandItem(); float best = hand.getDestroySpeed(st); int bi = -1;
        for (int i = 0; i < inv.getContainerSize(); i++) { float sp = inv.getItem(i).getDestroySpeed(st); if (sp > best + 0.01f) { best = sp; bi = i; } }
        if (bi >= 0) swapToHand(bi);
    }

    private int bestPickTier() {
        int best = -1;
        for (ItemStack s : allStacks()) if (s.getItem() instanceof net.minecraft.world.item.PickaxeItem pi) best = Math.max(best, pi.getTier().getLevel());
        return best;
    }

    /** Mine/chop N of something. Survival NPCs first make or forge the pickaxe the material needs (wood > stone > iron for gold/redstone/diamond). */
    public void planMine(String what, int count) {
        String kind = Tasks.MineTask.norm(what);
        int tier = Tasks.MineTask.tier(kind);
        if (!isCreativeMode() && tier >= 0) {
            int have = bestPickTier();
            if (have < tier) {
                try {
                    if (tier >= 2) {
                        if (have < 1) ActionExecutor.run(this, Reply.act("craft", "item", "stone_pickaxe", "count", 1));
                        if (countMatching(s -> s.is(net.minecraft.world.item.Items.RAW_IRON) || s.is(net.minecraft.world.item.Items.IRON_INGOT)) < 3) tasks.add(new Tasks.MineTask("iron", 3));
                        tasks.add(new Tasks.IronPickTask());
                    } else if (tier == 1) ActionExecutor.run(this, Reply.act("craft", "item", "stone_pickaxe", "count", 1));
                    else ActionExecutor.run(this, Reply.act("craft", "item", "wooden_pickaxe", "count", 1));
                } catch (Exception e) { addHistory("S", "tool prep: " + e.getMessage()); }
            }
        }
        tasks.add(new Tasks.MineTask(kind, count));
    }

    // ---------------- NPC settings ----------------
    private void setAttr(net.minecraft.world.entity.ai.attributes.Attribute a, double v) { var ai = getAttribute(a); if (ai != null) ai.setBaseValue(v); }
    public int aggression() { return attackPlayers ? 3 : attackHostile ? 2 : protectOwner ? 1 : 0; }
    public void setAggression(int lvl) {
        attackPlayers = lvl >= 3; attackHostile = lvl >= 2; protectOwner = lvl >= 1;
        if (lvl >= 3) canAttack = true;
        if (lvl == 0 && forcedTarget == null) setTarget(null);
    }
    public float[] cfgValues() {
        return new float[]{getMaxHealth(), (float) getAttributeBaseValue(Attributes.MOVEMENT_SPEED), (float) getAttributeBaseValue(Attributes.ATTACK_DAMAGE), (float) getAttributeBaseValue(Attributes.ARMOR),
                (float) getAttributeBaseValue(Attributes.KNOCKBACK_RESISTANCE), (float) detectRange, aggression(), canTakeDamage ? 0 : 1, regenOn ? 1 : 0, attackOwnerOk ? 1 : 0,
                buildSpeed, gatherSpeed, lookRange, shootRange, autoWeapon ? 1 : 0};
    }
    public void applyCfg(float[] v, String pers, String nm) {
        if (v.length < CFG_N) return;
        setAttr(Attributes.MAX_HEALTH, Mth.clamp(v[0], 1f, 400f)); if (getHealth() > getMaxHealth()) setHealth(getMaxHealth());
        setAttr(Attributes.MOVEMENT_SPEED, Mth.clamp(v[1], 0.05f, 1.0f)); speedSet = true;
        setAttr(Attributes.ATTACK_DAMAGE, Mth.clamp(v[2], 0f, 100f));
        setAttr(Attributes.ARMOR, Mth.clamp(v[3], 0f, 30f));
        setAttr(Attributes.KNOCKBACK_RESISTANCE, Mth.clamp(v[4], 0f, 1f));
        detectRange = Mth.clamp(v[5], 4f, 96f);
        setAggression(Math.round(v[6]));
        canTakeDamage = v[7] < 0.5f && !isCreativeMode();
        regenOn = v[8] >= 0.5f; attackOwnerOk = v[9] >= 0.5f;
        buildSpeed = (int) Mth.clamp(v[10], 1f, 64f); gatherSpeed = (int) Mth.clamp(v[11], 1f, 10f);
        lookRange = (int) Mth.clamp(v[12], 4f, 32f); shootRange = (int) Mth.clamp(v[13], 8f, 48f); autoWeapon = v[14] >= 0.5f;
        if (pers != null && !pers.isBlank()) personality = pers.length() > 24 ? pers.substring(0, 24) : pers;
        if (nm != null && !nm.isBlank()) setCustomName(Component.literal(nm.trim().length() > 32 ? nm.trim().substring(0, 32) : nm.trim()));
    }
    public void healFull() { setHealth(getMaxHealth()); }
    public void sendCfg(ServerPlayer sp) {
        Net.CH.send(PacketDistributor.PLAYER.with(() -> sp), new Net.CfgS2C(getId(), getName().getString(), personality, cfgValues()));
    }

    // ---------------- game mode ----------------
    public boolean isCreativeMode() { return gameMode.equals("creative"); }

    public void setGameMode(String m) {
        m = m.toLowerCase().trim();
        if (m.equals("normal")) m = "survival";
        if (!m.equals("survival") && !m.equals("hardcore") && !m.equals("creative")) throw new IllegalStateException("unknown mode '" + m + "' (survival, hardcore, creative)");
        if (m.equals("creative")) {
            Player o = owner();
            if (o == null || !o.hasPermissions(2)) throw new IllegalStateException("creative mode needs cheats enabled (or OP)");
        }
        gameMode = m;
        canTakeDamage = !m.equals("creative");
        if (m.equals("creative")) setHealth(getMaxHealth());
    }

    public void cycleMode() {
        String next = gameMode.equals("survival") ? "hardcore" : gameMode.equals("hardcore") ? "creative" : "survival";
        try { setGameMode(next); } catch (IllegalStateException e) { setGameMode("survival"); addHistory("S", e.getMessage()); }
    }

    @Override public void die(DamageSource src) {
        super.die(src);
        if (!level().isClientSide && gameMode.equals("hardcore") && owner() instanceof ServerPlayer sp) sp.displayClientMessage(Component.literal(getName().getString() + " died (hardcore)."), true);
    }

    // ---------------- research & design ----------------
    private static JsonObject firstJson(String raw) {
        try { int a = raw.indexOf('{'), b = raw.lastIndexOf('}'); return JsonParser.parseString(raw.substring(a, b + 1)).getAsJsonObject(); } catch (Exception e) { return null; }
    }

    /** Researches the request on the web (Gemini + Google Search), then has an architect pass write the blueprint and builds it. */
    public void startDesign(String desc) {
        if (!AiConfig.online()) throw new IllegalStateException("custom designs need an AI provider; offline mode only has templates (modern, villa, house, tower, wall, pyramid)");
        if (!AiConfig.ALLOW_BUILD.get()) throw new IllegalStateException("building is disabled in the config");
        if (designing) throw new IllegalStateException("I'm still designing the last one");
        designing = true; setAct("researching & designing");
        addHistory("S", "Researching and designing: " + desc);
        var server = level().getServer();
        String sizeHint = isCreativeMode() ? "" : " (survival: avoid absurdly huge sizes)";
        AiClient.research("Research for a Minecraft build: \"" + desc + "\". Describe the real-world look in detail: overall shape and proportions, dimensions in meters, materials and colors, distinctive features, layout of rooms/parts, and which Minecraft blocks best represent each part.")
                .handle((notes, err) -> notes == null ? "" : notes)
                .thenCompose(notes -> AiClient.chat(Build.ARCHITECT, java.util.Collections.singletonList(new String[]{"user", "Build this: " + desc + sizeHint + "\n\nResearch notes:\n" + notes}), 14000))
                .whenComplete((raw, err) -> server.execute(() -> finishDesign(desc, raw, err, 0)));
    }

    private void finishDesign(String desc, String raw, Throwable err, int attempt) {
        String problem = null;
        if (err != null || raw == null) { Throwable c = err == null ? null : (err.getCause() != null ? err.getCause() : err); problem = "AI error: " + (c == null ? "empty" : c.getMessage()); }
        else {
            JsonObject o = firstJson(raw);
            if (o == null) problem = "the reply was not valid JSON";
            else try { startBuild(Build.fromJson(o)); designing = false; addHistory("S", "Design ready, building."); return; }
            catch (Exception e) { problem = String.valueOf(e.getMessage()); }
        }
        if (attempt < 1 && raw != null) {
            var server = level().getServer();
            AiClient.chat(Build.ARCHITECT, List.of(new String[]{"user", "Build this: " + desc}, new String[]{"assistant", raw.length() > 6000 ? raw.substring(0, 6000) : raw}, new String[]{"user", "That failed: " + problem + ". Fix it and resend the complete JSON object only."}), 14000)
                    .whenComplete((r2, e2) -> server.execute(() -> finishDesign(desc, r2, e2, attempt + 1)));
            return;
        }
        designing = false;
        addHistory("S", "Design failed: " + problem);
    }

    /** Answers a factual question using web research and puts the answer into the chat panel. */
    public void startResearch(String query) {
        if (!AiConfig.online()) throw new IllegalStateException("searching needs an AI provider");
        var server = level().getServer();
        addHistory("S", "Searching: " + query);
        AiClient.research(query + "\nAnswer in the same language as the question, in at most 4 sentences.").whenComplete((r, e) -> server.execute(() -> {
            if (r != null && !r.isBlank()) addHistory("A", r.length() > 900 ? r.substring(0, 900) : r); else addHistory("S", "Search failed.");
            if (owner() instanceof ServerPlayer sp) sendState(sp, false);
        }));
    }

    // ---------------- chat / AI ----------------
    public void addHistory(String role, String text) {
        history.add(new String[]{role, text.length() > 1500 ? text.substring(0, 1500) : text});
        while (history.size() > AiConfig.HISTORY.get() * 2) history.remove(0);
    }

    public void say(String text) {
        addHistory("A", text);
        Player o = owner();
        if (o instanceof ServerPlayer sp) sendState(sp, false);
    }

    public void remember(String fact) {
        if (fact == null || fact.isBlank() || facts.contains(fact)) return;
        facts.add(fact.length() > 200 ? fact.substring(0, 200) : fact);
        while (facts.size() > 40) facts.remove(0);
    }

    public void handleChat(ServerPlayer p, String text) {
        if (!canControl(p)) { sendState(p, false); return; }
        long now = System.currentTimeMillis();
        if (busy || now - lastAiMs < AiConfig.MIN_REQUEST_MS.get()) { pendingText = text; pendingPlayer = p; if (busy) addHistory("S", Lang.t("wait")); sendState(p, false); return; }
        lastAiMs = now;
        addHistory("U", text);
        if (!AiConfig.online()) { apply(Offline.parse(text)); sendState(p, false); return; }
        busy = true; sendState(p, false);
        List<String[]> msgs = new ArrayList<>();
        for (String[] h : history) {
            if (h[0].equals("U")) msgs.add(new String[]{"user", h[1]});
            else if (h[0].equals("A")) { JsonObject o = new JsonObject(); o.addProperty("say", h[1]); msgs.add(new String[]{"assistant", rawBySay.getOrDefault(h[1], o.toString())}); }
        }
        while (!msgs.isEmpty() && msgs.get(0)[0].equals("assistant")) msgs.remove(0);
        runAi(p, text, msgs, 0);
    }

    private static final Set<String> SAFE_FALLBACK = Set.of("follow", "stay", "come", "stop", "cancel", "sit", "stand", "protect", "attack_hostile", "passive",
            "build", "undo_build", "skin", "equip", "attack_players", "give_items", "collect", "craft");

    private void runAi(ServerPlayer p, String text, List<String[]> msgs, int attempt) {
        var server = p.getServer();
        AiClient.chat(prompt(), msgs).whenComplete((raw, err) -> server.execute(() -> {
            if ((err != null || raw == null || raw.isBlank()) && attempt < 1) { runAi(p, text, msgs, attempt + 1); return; } // transient failure: retry once automatically
            busy = false;
            Reply off = Offline.parse(text);
            off.actions.removeIf(a -> { try { return !SAFE_FALLBACK.contains(a.get("type").getAsString()); } catch (Exception e) { return true; } });
            if (err != null || raw == null || raw.isBlank()) {
                Throwable c = err == null ? null : (err.getCause() != null ? err.getCause() : err);
                if (!off.actions.isEmpty()) { addHistory("S", "AI unavailable (" + (c == null ? "empty reply" : c.getMessage()) + "), using the built-in command parser."); apply(off); }
                else addHistory("S", "AI error: " + (c == null ? "empty reply" : c.getMessage()));
            } else {
                Reply r = Reply.parse(raw);
                if (r.actions.isEmpty() && !off.actions.isEmpty()) r.actions.addAll(off.actions); // the model chatted but forgot the action: run the obvious command anyway
                if (!r.say.isBlank()) { if (rawBySay.size() > 40) rawBySay.clear(); rawBySay.put(r.say, raw); }
                apply(r);
            }
            if (!p.hasDisconnected()) sendState(p, false);
        }));
    }

    public void apply(Reply r) {
        int n = 0;
        for (JsonObject a : r.actions) {
            if (n++ >= 14) break;
            try { ActionExecutor.run(this, a); } catch (Exception e) { addHistory("S", "action failed: " + e.getMessage()); }
        }
        for (String f : r.remember) remember(f);
        if (!r.say.isBlank()) addHistory("A", r.say);
    }

    public void handleButton(ServerPlayer p, String cmd) {
        if (!canControl(p)) return;
        try {
            if (cmd.equals("inventory")) { openInventory(p); return; }
            if (cmd.equals("open_cfg")) { sendCfg(p); return; }
            if (cmd.equals("toggle_mode")) cycleMode();
            else if (cmd.equals("toggle_attack")) ActionExecutor.run(this, Reply.act("attack_players", "value", !attackPlayers));
            else if (cmd.startsWith("skin:")) ActionExecutor.run(this, Reply.act("skin", "name", cmd.substring(5)));
            else ActionExecutor.run(this, Reply.act(cmd.equals("toggle_sit") ? (isSitting() ? "stand" : "sit") : cmd));
        } catch (Exception e) { addHistory("S", e.getMessage()); }
        sendState(p, false);
    }

    private static String stackName(ItemStack s) { return s.isEmpty() ? "empty" : s.getHoverName().getString() + (s.getCount() > 1 ? " x" + s.getCount() : ""); }

    private String prompt() {
        StringBuilder s = new StringBuilder();
        s.append("You are ").append(getName().getString()).append(", a living NPC inside Minecraft with a ").append(personality)
         .append(" personality. Your owner is ").append(ownerName).append(". Talk like a chill, funny best friend (kanka): relaxed, warm, light teasing and jokes, short natural sentences (1-3), Turkish slang like kanka/abi/tamamdır when the player writes Turkish; stay calm and never robotic, never mention JSON, actions or being an AI. ")
         .append("Reply in the same language the player writes in (default: ").append(AiConfig.LANGUAGE.get()).append("). Be witty, helpful and remember what the player tells you. ")
         .append("You can answer questions about yourself, your inventory, your surroundings and the game, chat casually, joke, and give advice; not every message needs an action.\n");
        s.append("Reply with ONLY one JSON object: {\"say\":\"reply\",\"actions\":[...],\"remember\":[\"short facts about the player worth remembering\"]}.\n");
        s.append("Action objects have a \"type\": follow, stay, come, stop, cancel, sit, stand, protect, attack_hostile, passive, guard, explore, give_items, heal, ")
         .append("attack_players{value:true|false} (attack players on sight; never hits creative/spectator players), equip{item: name or id, or \"gun\"/\"sword\"/\"weapon\" for the best one}, unequip, ")
         .append("skin{name:").append(Skins.ALL.stream().map(Skins.Skin::id).toList()).append("}, ")
         .append("invulnerable{value:true|false}, set_health{value}, set_max_health{value}, collect{what:\"log\"|\"cobblestone\",count}, ")
         .append("craft{item:planks|stick|crafting_table|wooden_pickaxe|wooden_axe|wooden_sword|stone_pickaxe|stone_axe|stone_sword,count}, ")
         .append("attack{target: player name | mob name like zombie | \"hostile\" | \"me\"} (shoots with the held gun if it has one), goto{x,y,z}, undo_build, ")
         .append(Build.DOC).append(", design{description} (research the web and architect a custom build), search{query} (look something up on the web and answer), set_mode{mode:survival|hardcore|creative}\n");
        s.append("Game mode: ").append(gameMode).append(". In survival/hardcore building uses real materials: the NPC automatically gathers missing wood, stone and sand first. Creative mode is free and instant and only works when the owner has cheats/OP; if asked for creative without cheats, explain it needs cheats.\n");
        s.append("IMPORTANT: when the player gives ANY order, put the matching action in the SAME reply, every time, even if the player wrote it only once. Never say you will do something without the action. ")
         .append("For a normal 'build a house' use build with template modern (default; use house only if they ask for a classic/wooden/cabin one) and fitting size; 'villa'/'mansion' -> template villa. ")
         .append("For anything special or specific (castle, statue of something, a named real building, windmill, ship, bridge, a custom layout, 'like X') use design{description} with a rich description of style, size, materials and features; it researches and plans carefully. ")
         .append("Answer any question (games, science, daily life, anything) helpfully; for facts that may be recent or that you are unsure about use search{query}.\n");
        s.append("Mining: mine{what:wood|stone|coal|iron|copper|gold|redstone|lapis|diamond|emerald|sand|dirt, count} - the NPC itself crafts the right pickaxe, walks, climbs trees, digs staircases and tunnels to the right depth and finds ores, so just give the order. ")
         .append("dig{y} digs a staircase down to that height. Default counts when the player gives none: 10 wood, 16 stone, 5 ore, 3 diamonds. You can chain many actions in ONE reply (e.g. mine diamond then come). ")
         .append("Never ask the player to repeat or clarify trivial things: pick a sensible default and do it. Everything you can do happens from one reply, so be decisive. ")
         .append("Variety: every build must look different. Vary template, size and palette between builds (the generator randomizes palettes unless you name materials); never reuse the style of your previous build. ")
         .append("Besides modern/villa/house you can build a castle, towers, walls, pyramids, or anything via design{}.\n");
        s.append("Rules: only emit actions the player actually asked for; use several actions in order when the request has several parts (e.g. equip then attack_players). ")
         .append("Multi-step goals (e.g. stone pickaxe) are planned automatically: emit just the final craft. If the request is unclear, ask ONE short question and emit no actions. ")
         .append("Never claim a task is finished; tasks run in the real game and you are notified. Never invent items you do not have: check Inventory below. ")
         .append("Sleeping and waving are NOT supported: say so honestly, no action. If asked to stop being aggressive use passive (which also turns off attack_players). ")
         .append("TACZ guns are held and fired automatically in a fight when TACZ is installed.\n");
        s.append("Examples: player 'bana saldır' -> attack_players true + say a playful warning; 'polis ol' -> skin police; 'silahını eline al' -> equip gun; 'beni koru' -> protect; ")
         .append("'how are you?' -> just chat using your state, no actions.\n");
        Player o = owner();
        s.append("State: health ").append((int) getHealth()).append('/').append((int) getMaxHealth()).append(", mode ").append(mode)
         .append(", sitting ").append(isSitting()).append(", activity ").append(activity()).append(", queued tasks ").append(tasks.size())
         .append(", attacking players ").append(attackPlayers).append(", skin ").append(skinId()).append(", TACZ installed ").append(TaczCompat.loaded()).append(".\n");
        s.append("World: ").append(level().dimension().location().getPath()).append(", ").append(level().isDay() ? "daytime" : "night")
         .append(level().isThundering() ? ", thunderstorm" : level().isRaining() ? ", raining" : "")
         .append(", biome ").append(level().getBiome(blockPosition()).unwrapKey().map(k -> k.location().getPath()).orElse("unknown"))
         .append(", at ").append(blockPosition().toShortString()).append(".\n");
        if (o != null) s.append("Owner nearby: distance ").append((int) distanceTo(o)).append(", health ").append((int) o.getHealth()).append(", holding ").append(stackName(o.getMainHandItem()))
         .append(o.isCreative() ? ", creative mode" : ", survival mode").append(".\n");
        else s.append("Owner is not nearby.\n");
        int hostile = 0; String near = null; double nd = Double.MAX_VALUE;
        for (Monster m : level().getEntitiesOfClass(Monster.class, getBoundingBox().inflate(20), Monster::isAlive)) {
            hostile++; double d = distanceToSqr(m);
            if (d < nd) { nd = d; near = m.getName().getString(); }
        }
        s.append("Nearby hostile mobs: ").append(hostile == 0 ? "none" : hostile + " (closest: " + near + ")").append(".\n");
        s.append("Equipment: hand ").append(stackName(getMainHandItem())).append(", offhand ").append(stackName(getOffhandItem()))
         .append(", head ").append(stackName(getItemBySlot(EquipmentSlot.HEAD))).append(", chest ").append(stackName(getItemBySlot(EquipmentSlot.CHEST)))
         .append(", legs ").append(stackName(getItemBySlot(EquipmentSlot.LEGS))).append(", feet ").append(stackName(getItemBySlot(EquipmentSlot.FEET))).append(".\nInventory: ");
        Map<String, Integer> sum = new TreeMap<>();
        for (int i = 0; i < inv.getContainerSize(); i++) { ItemStack st = inv.getItem(i); if (!st.isEmpty()) sum.merge(ForgeRegistries.ITEMS.getKey(st.getItem()).getPath() + (st.hasTag() && st.getTag().contains("GunId") ? "(" + st.getTag().getString("GunId") + ")" : ""), st.getCount(), Integer::sum); }
        s.append(sum.isEmpty() ? "empty" : sum.toString()).append(".\nKnown facts: ").append(facts.isEmpty() ? "none" : String.join("; ", facts)).append('.');
        return s.toString();
    }

    public void sendState(ServerPlayer sp, boolean open) {
        List<String> lines = new ArrayList<>();
        int from = Math.max(0, history.size() - 40);
        for (int i = from; i < history.size(); i++) {
            String[] h = history.get(i);
            lines.add(h[0].equals("U") ? "You: " + h[1] : h[0].equals("A") ? getName().getString() + ": " + h[1] : "[system] " + h[1]);
        }
        Net.CH.send(PacketDistributor.PLAYER.with(() -> sp),
                new Net.StateS2C(getId(), open, busy, getName().getString(), getHealth(), getMaxHealth(), activity(), AiConfig.status(), attackPlayers, skinId(), gameMode, lines));
    }

    // ---------------- persistence ----------------
    @Override public void addAdditionalSaveData(CompoundTag t) {
        super.addAdditionalSaveData(t);
        if (ownerId != null) t.putUUID("Owner", ownerId);
        t.putString("OwnerName", ownerName); t.putInt("Mode", mode.ordinal()); t.putString("Personality", personality);
        t.putBoolean("CanAttack", canAttack); t.putBoolean("CanTakeDamage", canTakeDamage);
        t.putBoolean("Protect", protectOwner); t.putBoolean("AttackHostile", attackHostile); t.putBoolean("Sitting", isSitting());
        t.putBoolean("AttackPlayers", attackPlayers); t.putInt("GatherSpd", gatherSpeed); t.putInt("BuildSpd", buildSpeed); t.putDouble("Detect", detectRange); t.putInt("LookR", lookRange); t.putInt("ShootR", shootRange); t.putBoolean("RegenOn", regenOn); t.putBoolean("AtkOwner", attackOwnerOk); t.putBoolean("AutoWpn", autoWeapon); t.putString("GameMode", gameMode); t.putString("Skin", skinId());
        ListTag inv2 = new ListTag();
        for (int i = 0; i < inv.getContainerSize(); i++) { ItemStack st = inv.getItem(i); if (st.isEmpty()) continue; CompoundTag c = st.save(new CompoundTag()); c.putByte("Slot", (byte) i); inv2.add(c); }
        t.put("Inv2", inv2);
        ListTag f = new ListTag(); for (String s : facts) f.add(StringTag.valueOf(s)); t.put("Facts", f);
        ListTag h = new ListTag(); for (String[] e : history) h.add(StringTag.valueOf(e[0] + "|" + e[1])); t.put("History", h);
    }

    @Override public void readAdditionalSaveData(CompoundTag t) {
        super.readAdditionalSaveData(t);
        if (t.hasUUID("Owner")) ownerId = t.getUUID("Owner");
        ownerName = t.getString("OwnerName");
        mode = Mode.values()[Math.max(0, Math.min(t.getInt("Mode"), Mode.values().length - 1))];
        if (t.contains("Personality")) personality = t.getString("Personality");
        canAttack = !t.contains("CanAttack") || t.getBoolean("CanAttack");
        canTakeDamage = !t.contains("CanTakeDamage") || t.getBoolean("CanTakeDamage");
        protectOwner = t.getBoolean("Protect"); attackHostile = t.getBoolean("AttackHostile"); setSitting(t.getBoolean("Sitting"));
        attackPlayers = t.getBoolean("AttackPlayers");
        if (t.contains("GatherSpd")) { gatherSpeed = t.getInt("GatherSpd"); buildSpeed = t.getInt("BuildSpd"); detectRange = t.getDouble("Detect"); lookRange = t.getInt("LookR"); shootRange = t.getInt("ShootR"); regenOn = t.getBoolean("RegenOn"); attackOwnerOk = t.getBoolean("AtkOwner"); autoWeapon = t.getBoolean("AutoWpn"); speedSet = true; }
        gameMode = t.contains("GameMode") ? t.getString("GameMode") : "survival";
        if (gameMode.equals("creative")) canTakeDamage = false;
        setSkin(t.contains("Skin") ? t.getString("Skin") : "steve");
        inv.clearContent();
        if (t.contains("Inv2")) {
            for (Tag x : t.getList("Inv2", Tag.TAG_COMPOUND)) { CompoundTag c = (CompoundTag) x; int sl = c.getByte("Slot"); if (sl >= 0 && sl < inv.getContainerSize()) inv.setItem(sl, ItemStack.of(c)); }
        } else inv.fromTag(t.getList("Inv", Tag.TAG_COMPOUND));
        facts.clear(); for (Tag x : t.getList("Facts", Tag.TAG_STRING)) facts.add(x.getAsString());
        history.clear();
        for (Tag x : t.getList("History", Tag.TAG_STRING)) { String s = x.getAsString(); int i = s.indexOf('|'); if (i > 0) history.add(new String[]{s.substring(0, i), s.substring(i + 1)}); }
    }
}
