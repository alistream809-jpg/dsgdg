package com.mindcraft.ai.client;

import com.mindcraft.ai.Net;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Per-NPC settings: 15 values + name + personality. */
public class NpcCfgScreen extends Screen {
    private static final List<String> PERSONALITIES = List.of("friendly", "funny", "chill", "serious", "sarcastic", "shy", "brave", "wise");
    private final Net.CfgS2C m; private final Screen parent;
    private final float[] v; private String pers; private boolean heal;
    private EditBox name;

    public NpcCfgScreen(Net.CfgS2C m, Screen parent) {
        super(Component.translatable("gui.mindcraftai.npc_settings"));
        this.m = m; this.parent = parent; this.v = m.v.clone(); this.pers = m.personality;
    }

    private static String t(String k) { return Component.translatable("gui.mindcraftai.cfg." + k).getString(); }

    private class Slider extends AbstractSliderButton {
        final String label; final double min, max; final boolean whole; final int idx;
        Slider(int x, int y, int w, String label, double min, double max, boolean whole, int idx) {
            super(x, y, w, 18, Component.empty(), (Math.max(min, Math.min(max, v[idx])) - min) / (max - min));
            this.label = label; this.min = min; this.max = max; this.whole = whole; this.idx = idx;
            updateMessage();
        }
        double val() { double d = min + value * (max - min); return whole ? Math.round(d) : Math.round(d * 100) / 100.0; }
        @Override protected void updateMessage() { setMessage(Component.literal(label + ": " + (whole ? String.valueOf((long) val()) : String.valueOf(val())))); }
        @Override protected void applyValue() { v[idx] = (float) val(); }
    }

    private Button toggle(int x, int y, int w, String label, int idx) {
        return Button.builder(Component.literal(label + ": " + (v[idx] >= 0.5f ? t("on") : t("off"))), b -> {
            v[idx] = v[idx] >= 0.5f ? 0f : 1f; b.setMessage(Component.literal(label + ": " + (v[idx] >= 0.5f ? t("on") : t("off"))));
        }).bounds(x, y, w, 18).build();
    }

    @Override protected void init() {
        int cw = 150, lx = width / 2 - cw - 3, rx = width / 2 + 3, y0 = 36, st = 21;
        name = new EditBox(font, lx, 10, cw * 2 + 6, 18, Component.empty()); name.setMaxLength(32); name.setValue(m.name); addRenderableWidget(name);
        String[] ls = {"health", "speed", "damage", "armor", "knockback", "detect", "look", "shoot"};
        double[][] lr = {{1, 200}, {0.05, 0.8}, {1, 40}, {0, 30}, {0, 1}, {4, 64}, {4, 32}, {8, 48}};
        int[] li = {0, 1, 2, 3, 4, 5, 12, 13};
        boolean[] lw = {true, false, true, true, false, true, true, true};
        for (int i = 0; i < ls.length; i++) addRenderableWidget(new Slider(lx, y0 + i * st, cw, t(ls[i]), lr[i][0], lr[i][1], lw[i], li[i]));
        addRenderableWidget(new Slider(rx, y0, cw, t("build"), 1, 64, true, 10));
        addRenderableWidget(new Slider(rx, y0 + st, cw, t("gather"), 1, 10, true, 11));
        addRenderableWidget(Button.builder(Component.literal(t("aggression") + ": " + t("ag_" + Math.round(v[6]))), b -> {
            v[6] = (Math.round(v[6]) + 1) % 4; b.setMessage(Component.literal(t("aggression") + ": " + t("ag_" + Math.round(v[6]))));
        }).bounds(rx, y0 + 2 * st, cw, 18).build());
        addRenderableWidget(toggle(rx, y0 + 3 * st, cw, t("invuln"), 7));
        addRenderableWidget(toggle(rx, y0 + 4 * st, cw, t("regen"), 8));
        addRenderableWidget(toggle(rx, y0 + 5 * st, cw, t("atkowner"), 9));
        addRenderableWidget(toggle(rx, y0 + 6 * st, cw, t("autowpn"), 14));
        addRenderableWidget(Button.builder(Component.literal(t("personality") + ": " + pers), b -> {
            int i = PERSONALITIES.indexOf(pers); pers = PERSONALITIES.get((i + 1) % PERSONALITIES.size()); b.setMessage(Component.literal(t("personality") + ": " + pers));
        }).bounds(rx, y0 + 7 * st, cw, 18).build());
        int by = y0 + 8 * st + 4;
        addRenderableWidget(Button.builder(Component.translatable("gui.mindcraftai.cfg.heal"), b -> { heal = true; b.active = false; }).bounds(lx, by, 98, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.mindcraftai.save"), b -> {
            Net.CH.sendToServer(new Net.CfgC2S(m.id, name.getValue(), pers, v, heal)); minecraft.setScreen(parent);
        }).bounds(width / 2 - 49, by, 98, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.mindcraftai.back"), b -> minecraft.setScreen(parent)).bounds(rx + cw - 98, by, 98, 18).build());
    }

    @Override public void render(GuiGraphics g, int mx, int my, float pt) {
        g.fill(0, 0, width, height, 0xFF0B0B12);
        super.render(g, mx, my, pt);
    }
    @Override public boolean isPauseScreen() { return false; }
}
