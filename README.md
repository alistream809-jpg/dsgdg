# MindCraft AI (Forge 1.20.1)
AI NPC mod. Build: push to GitHub -> Actions -> artifact `mindcraftai-forge-1.20.1` (JAR). Tag `v*` also creates a Release with the JAR.
Setup: edit `config/mindcraftai-common.toml` (provider, model, apiKey, endpoint) or use `/mindcraft provider|model|key|endpoint|test|status`.
Without a key the NPC runs in offline keyword mode (EN/TR).

## Implemented
Wand spawn + GUI, server-side NPC entity, owner permissions, persistent memory/inventory, OpenAI/Gemini/custom/local async client,
JSON action system, task queue + planner (log/cobblestone collection, crafting chain), follow/stay/come/sit/protect/guard/explore, combat, health commands, EN/TR.
## v0.2 additions
- 4 skins (Suit Glasses, Mafia Yakuza, Mafia Fancy, Police) + Steve: GUI "Skins" button (or AI: "polis ol").
- "Attack: ON/OFF" button: NPC attacks players on sight, but never creative/spectator players (survival/adventure only). Config: attackOwnerWhenAggressive.
- Idle NPC stands still and only turns its head toward the nearest player.
- NPC inventory GUI ("Inventory" button, or Shift+right-click with empty hand): hands, armor, 27-slot backpack. Armor is rendered.
- TACZ (optional, via reflection): NPC holds guns and fires them in fights. Config: taczShoot, taczInfiniteAmmo.
- Smarter AI prompt (world, owner, equipment context) + actions: attack_players, equip, unequip, skin.
Right-click NPC with empty hand = open control screen.

## v0.3 (V2)
- Building: AI/offline `build` action (templates house/tower/wall/pyramid or custom blueprints). Built where the owner looks, front faces the owner, site is cleared, foundation added. `undo_build` reverts the last structure. Config: allowBuilding, buildBlocksPerTick, buildMaxBlocks, buildClearSite.
- TACZ: gun is drawn first, shot results are logged ([MindCraftAI] TACZ shoot result), and a built-in gunshot fallback hurts targets if the TACZ API fails (taczFallbackShot / taczFallbackDamage).
- Commands: messages sent while the AI is busy are queued (not dropped); many action name aliases; plain-string actions accepted; new actions attack{target}, goto{x,y,z}.

## v0.4
- Modes per NPC (GUI button / AI action set_mode): survival, hardcore (no regen), creative (free, instant; only when the owner has cheats/OP). In survival the NPC gathers missing wood, stone and sand before building.
- Templates: modern (default house), villa (2 floors, terrace, pool), house (classic), tower, wall, pyramid. design{} researches the web (Gemini + Google Search) and has an architect pass plan any custom build or statue.
- In-game AI settings screen (no chat commands, key is masked). Wand/owner messages use the action bar, not chat.
- First command now works: automatic retry on AI errors, offline command parser as fallback, and a forgotten action is recovered from the player's text.

## v0.5
- Tolerant AI reply parser: raw JSON never shows in the chat panel any more.
- New mining engine: mine{what,count} for wood/stone/coal/iron/copper/gold/redstone/lapis/diamond/emerald/sand/dirt. Scans the area, walks, climbs trees, tunnels, digs staircases to the ore depth, crafts/forges the right pickaxe (wood > stone > iron). dig{y}.
- NPC settings screen (gear button, top right of the NPC screen): health, speed, damage, armor, knockback resist, detect/look/shoot range, build speed, mining speed, aggression, invulnerable, regeneration, attack owner, auto weapon, personality, name, heal.
- Build variety: randomized palettes, sizes and garages for modern/villa/house; new castle template.
- Friendlier "kanka" tone.

## NOT implemented yet (honest list)
Custom skins/URL upload, GeckoLib animations (sit = crouch), sleep/wave, house building, Behavior/Combat/Inventory/Appearance/Statistics/Memory/Advanced tabs
(GUI has Chat + quick buttons; settings via config), trusted-player list, response caching, task persistence across restarts, tunnel mining.
Crafting simplification: a crafting_table ITEM in inventory is needed for tools. NOT yet compiled/tested in-game - first CI run may need small fixes.
