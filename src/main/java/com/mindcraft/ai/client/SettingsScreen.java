package com.mindcraft.ai.client;

import com.mindcraft.ai.AiConfig;
import com.mindcraft.ai.Net;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** AI settings without chat commands: the API key is typed into a masked box and sent straight to the server. OP / cheats only. */
public class SettingsScreen extends Screen {
    private static final List<String> PROVIDERS = List.of("gemini", "openai", "anthropic", "custom", "local");
    private final Screen parent;
    private int prov;
    private EditBox model, endpoint, key;
    private Button provBtn;

    public SettingsScreen(Screen parent) {
        super(Component.translatable("gui.mindcraftai.settings"));
        this.parent = parent;
        prov = Math.max(0, PROVIDERS.indexOf(AiConfig.PROVIDER.get()));
    }

    @Override protected void init() {
        int x = width / 2 - 120, y = height / 2 - 70;
        provBtn = addRenderableWidget(Button.builder(Component.literal(PROVIDERS.get(prov)), b -> { prov = (prov + 1) % PROVIDERS.size(); b.setMessage(Component.literal(PROVIDERS.get(prov))); }).bounds(x, y, 240, 20).build());
        model = new EditBox(font, x, y + 36, 240, 20, Component.empty()); model.setMaxLength(128); model.setValue(AiConfig.MODEL.get()); addRenderableWidget(model);
        endpoint = new EditBox(font, x, y + 72, 240, 20, Component.empty()); endpoint.setMaxLength(256); endpoint.setValue(AiConfig.ENDPOINT.get()); addRenderableWidget(endpoint);
        key = new EditBox(font, x, y + 108, 240, 20, Component.empty()); key.setMaxLength(512);
        key.setFormatter((s, i) -> FormattedCharSequence.forward("*".repeat(s.length()), net.minecraft.network.chat.Style.EMPTY));
        addRenderableWidget(key);
        addRenderableWidget(Button.builder(Component.translatable("gui.mindcraftai.save"), b -> {
            Net.CH.sendToServer(new Net.SettingsC2S(PROVIDERS.get(prov), model.getValue(), endpoint.getValue(), key.getValue()));
            minecraft.setScreen(parent);
        }).bounds(x, y + 140, 116, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.mindcraftai.back"), b -> minecraft.setScreen(parent)).bounds(x + 124, y + 140, 116, 20).build());
    }

    @Override public void render(GuiGraphics g, int mx, int my, float pt) {
        g.fill(0, 0, width, height, 0xFF0B0B12);
        int x = width / 2 - 120, y = height / 2 - 70;
        g.drawCenteredString(font, title, width / 2, y - 26, 0xFFFFFFFF);
        g.drawString(font, "Provider", x, y - 10, 0xFF8888AA);
        g.drawString(font, "Model", x, y + 26, 0xFF8888AA);
        g.drawString(font, "Endpoint (custom / local only)", x, y + 62, 0xFF8888AA);
        g.drawString(font, "API key (leave empty to keep the current one)", x, y + 98, 0xFF8888AA);
        super.render(g, mx, my, pt);
    }
    @Override public boolean isPauseScreen() { return false; }
}
