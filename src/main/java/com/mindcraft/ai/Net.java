package com.mindcraft.ai;

import java.util.*;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

public final class Net {
    private static final String V = "1";
    public static final SimpleChannel CH = NetworkRegistry.newSimpleChannel(new ResourceLocation(MindCraftAI.MODID, "main"), () -> V, V::equals, V::equals);
    private static boolean done;

    public static void init() {
        if (done) return; done = true;
        int i = 0;
        CH.registerMessage(i++, ChatC2S.class, ChatC2S::encode, ChatC2S::decode, ChatC2S::handle);
        CH.registerMessage(i++, StateS2C.class, StateS2C::encode, StateS2C::decode, StateS2C::handle);
        CH.registerMessage(i++, CfgS2C.class, CfgS2C::encode, CfgS2C::decode, CfgS2C::handle);
        CH.registerMessage(i++, CfgC2S.class, CfgC2S::encode, CfgC2S::decode, CfgC2S::handle);
        CH.registerMessage(i++, SettingsC2S.class, SettingsC2S::encode, SettingsC2S::decode, SettingsC2S::handle);
    }

    /** kind 0 = chat text, kind 1 = button command. Server re-validates distance and ownership. */
    public static class ChatC2S {
        final int id, kind; final String text;
        public ChatC2S(int id, int kind, String text) { this.id = id; this.kind = kind; this.text = text; }
        static void encode(ChatC2S m, FriendlyByteBuf b) { b.writeInt(m.id); b.writeInt(m.kind); b.writeUtf(m.text, 512); }
        static ChatC2S decode(FriendlyByteBuf b) { return new ChatC2S(b.readInt(), b.readInt(), b.readUtf(512)); }
        static void handle(ChatC2S m, Supplier<NetworkEvent.Context> c) {
            NetworkEvent.Context ctx = c.get();
            ctx.enqueueWork(() -> {
                ServerPlayer p = ctx.getSender();
                if (p == null) return;
                Entity e = p.level().getEntity(m.id);
                if (!(e instanceof AiNpcEntity n) || p.distanceToSqr(n) > 1024) return;
                if (!n.canControl(p)) return;
                if (m.kind == 0) n.handleChat(p, m.text.trim()); else n.handleButton(p, m.text);
            });
            ctx.setPacketHandled(true);
        }
    }

    /** Per-NPC settings (health, speed, aggressiveness...): server -> client opens the screen, client -> server saves. */
    private static void writeCfg(FriendlyByteBuf b, int id, String name, String pers, float[] v) {
        b.writeInt(id); b.writeUtf(name, 64); b.writeUtf(pers, 32); b.writeVarInt(v.length); for (float f : v) b.writeFloat(f);
    }
    private static float[] readVals(FriendlyByteBuf b) { int n = Math.min(b.readVarInt(), 32); float[] v = new float[n]; for (int i = 0; i < n; i++) v[i] = b.readFloat(); return v; }

    public static class CfgS2C {
        public final int id; public final String name, personality; public final float[] v;
        public CfgS2C(int id, String name, String personality, float[] v) { this.id = id; this.name = name; this.personality = personality; this.v = v; }
        static void encode(CfgS2C m, FriendlyByteBuf b) { writeCfg(b, m.id, m.name, m.personality, m.v); }
        static CfgS2C decode(FriendlyByteBuf b) { int id = b.readInt(); String n = b.readUtf(64), p = b.readUtf(32); return new CfgS2C(id, n, p, readVals(b)); }
        static void handle(CfgS2C m, Supplier<NetworkEvent.Context> c) {
            NetworkEvent.Context ctx = c.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.mindcraft.ai.client.ClientHooks.cfg(m)));
            ctx.setPacketHandled(true);
        }
    }

    public static class CfgC2S {
        public final int id; public final String name, personality; public final float[] v; public final boolean heal;
        public CfgC2S(int id, String name, String personality, float[] v, boolean heal) { this.id = id; this.name = name; this.personality = personality; this.v = v; this.heal = heal; }
        static void encode(CfgC2S m, FriendlyByteBuf b) { writeCfg(b, m.id, m.name, m.personality, m.v); b.writeBoolean(m.heal); }
        static CfgC2S decode(FriendlyByteBuf b) { int id = b.readInt(); String n = b.readUtf(64), p = b.readUtf(32); float[] v = readVals(b); return new CfgC2S(id, n, p, v, b.readBoolean()); }
        static void handle(CfgC2S m, Supplier<NetworkEvent.Context> c) {
            NetworkEvent.Context ctx = c.get();
            ctx.enqueueWork(() -> {
                ServerPlayer p = ctx.getSender();
                if (p == null) return;
                Entity e = p.level().getEntity(m.id);
                if (!(e instanceof AiNpcEntity n) || p.distanceToSqr(n) > 1024 || !n.canControl(p)) return;
                n.applyCfg(m.v, m.personality, m.name);
                if (m.heal) n.healFull();
                n.sendState(p, false);
            });
            ctx.setPacketHandled(true);
        }
    }

    /** AI settings from the in-game settings screen (no chat commands needed, so the API key never shows up in chat). OP only. */
    public static class SettingsC2S {
        final String provider, model, endpoint, key;
        public SettingsC2S(String provider, String model, String endpoint, String key) { this.provider = provider; this.model = model; this.endpoint = endpoint; this.key = key; }
        static void encode(SettingsC2S m, FriendlyByteBuf b) { b.writeUtf(m.provider, 32); b.writeUtf(m.model, 128); b.writeUtf(m.endpoint, 256); b.writeUtf(m.key, 512); }
        static SettingsC2S decode(FriendlyByteBuf b) { return new SettingsC2S(b.readUtf(32), b.readUtf(128), b.readUtf(256), b.readUtf(512)); }
        static void handle(SettingsC2S m, Supplier<NetworkEvent.Context> c) {
            NetworkEvent.Context ctx = c.get();
            ctx.enqueueWork(() -> {
                ServerPlayer p = ctx.getSender();
                if (p == null) return;
                if (!p.hasPermissions(2)) { p.displayClientMessage(net.minecraft.network.chat.Component.literal("Only OP / cheats-enabled players can change AI settings."), true); return; }
                String pv = m.provider.trim().toLowerCase();
                if (List.of("openai", "gemini", "anthropic", "custom", "local").contains(pv)) { AiConfig.PROVIDER.set(pv); AiConfig.PROVIDER.save(); }
                if (!m.model.isBlank()) { AiConfig.MODEL.set(m.model.trim()); AiConfig.MODEL.save(); }
                if (!m.endpoint.isBlank()) { AiConfig.ENDPOINT.set(m.endpoint.trim()); AiConfig.ENDPOINT.save(); }
                if (!m.key.isBlank()) { AiConfig.API_KEY.set(m.key.trim()); AiConfig.API_KEY.save(); }
                p.displayClientMessage(net.minecraft.network.chat.Component.literal("AI settings saved: " + AiConfig.PROVIDER.get() + " / " + AiConfig.MODEL.get()), true);
            });
            ctx.setPacketHandled(true);
        }
    }

    public static class StateS2C {
        public final int id; public final boolean open, busy, aggro; public final String name, activity, status, skin, mode; public final float hp, maxHp; public final List<String> lines;
        public StateS2C(int id, boolean open, boolean busy, String name, float hp, float maxHp, String activity, String status, boolean aggro, String skin, String mode, List<String> lines) {
            this.id = id; this.open = open; this.busy = busy; this.name = name; this.hp = hp; this.maxHp = maxHp; this.activity = activity; this.status = status; this.aggro = aggro; this.skin = skin; this.mode = mode; this.lines = lines;
        }
        static void encode(StateS2C m, FriendlyByteBuf b) {
            b.writeInt(m.id); b.writeBoolean(m.open); b.writeBoolean(m.busy); b.writeUtf(m.name, 64); b.writeFloat(m.hp); b.writeFloat(m.maxHp);
            b.writeUtf(m.activity, 128); b.writeUtf(m.status, 128); b.writeBoolean(m.aggro); b.writeUtf(m.skin, 64); b.writeUtf(m.mode, 16); b.writeVarInt(m.lines.size());
            for (String s : m.lines) b.writeUtf(s, 2000);
        }
        static StateS2C decode(FriendlyByteBuf b) {
            int id = b.readInt(); boolean open = b.readBoolean(), busy = b.readBoolean(); String name = b.readUtf(64); float hp = b.readFloat(), mh = b.readFloat();
            String act = b.readUtf(128), st = b.readUtf(128); boolean ag = b.readBoolean(); String sk = b.readUtf(64); String md = b.readUtf(16); int n = b.readVarInt(); List<String> l = new ArrayList<>();
            for (int i = 0; i < n; i++) l.add(b.readUtf(2000));
            return new StateS2C(id, open, busy, name, hp, mh, act, st, ag, sk, md, l);
        }
        static void handle(StateS2C m, Supplier<NetworkEvent.Context> c) {
            NetworkEvent.Context ctx = c.get();
            ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.mindcraft.ai.client.ClientHooks.state(m)));
            ctx.setPacketHandled(true);
        }
    }
    private Net() {}
}
