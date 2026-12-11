package com.endychan.blizzard;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Серверная ночная вьюга. Ставится ТОЛЬКО на сервер, клиентам ничего ставить не нужно:
 * босс-бар, шкала тепла (action bar), эффекты, партиклы и мобы - всё это обычные ванильные пакеты.
 */
public class BlizzardMod implements ModInitializer {

    // ======================= НАСТРОЙКИ (можно менять) =======================

    // ---- Когда идёт вьюга ----
    /** Пауза между вьюгами: случайная, от и до (в реальных минутах, считается с конца прошлой вьюги). */
    static final double MIN_DELAY_MINUTES = 20;
    static final double MAX_DELAY_MINUTES = 40;
    /** Сколько длится вьюга. 6000 тиков = 5 минут. */
    static final long DURATION_TICKS = 6000L;

    // ---- Шкала тепла ----
    static final int BASE_MAX = 20;          // длина шкалы без брони
    static final int START_WARMTH = 15;      // с чем игрок встречает вьюгу
    static final int LOW_MAX = 4;            // 4 и меньше - игрок замерзает
    /** Раз в сколько тиков шкала теряет 1 деление (400 тиков = 20 секунд). */
    static final int DRAIN_INTERVAL_TICKS = 400;
    /** Максимум "насыщения" - сколько тиков шкала может не убывать после предметов. */
    static final int HOLD_CAP_TICKS = 6000;

    // ---- Предметы: сколько делений даёт и сколько тиков шкала потом не убывает ----
    static final int CHARCOAL_DIVISIONS = 1;
    static final int CHARCOAL_HOLD_TICKS = 160;   // 8 сек
    static final int COAL_DIVISIONS = 2;
    static final int COAL_HOLD_TICKS = 500;       // 25 сек
    static final int BLAZE_DIVISIONS = 4;
    static final int BLAZE_HOLD_TICKS = 3000;     // 2.5 минуты
    static final int GUNPOWDER_DIVISIONS = 3;
    static final int GUNPOWDER_HOLD_TICKS = 120;  // 6 сек (чуть меньше древесного угля)

    /** Защита от случайного двойного клика (в тиках). */
    static final int USE_COOLDOWN_TICKS = 6;

    // ---- Порох ----
    /** Больше стольких использований пороха подряд - игрок взрывается. */
    static final int GUNPOWDER_SAFE_USES = 2;
    /** За какое время считаются "подряд" (2400 тиков = 2 минуты). */
    static final long GUNPOWDER_WINDOW_TICKS = 2400L;
    /** Задержка перед взрывом, как шипение у крипера. */
    static final int BLAST_DELAY_TICKS = 20;
    static final float BLAST_POWER = 3.0f;   // как у обычного крипера

    // ---- Перегрев ----
    static final float OVERHEAT_FIRE_SECONDS = 8.0f;

    // ---- Холод (когда шкала 0-4) ----
    static final int DAMAGE_INTERVAL_TICKS = 80;   // раз в 4 секунды
    static final float DAMAGE_AMOUNT = 1.0f;       // половина сердца
    static final int FREEZE_TICKS_PER_TICK = 3;    // как быстро нарастает "замерзание"

    // ---- Кожаная броня ----
    /** Полный кожаный сет не даёт шкале опуститься ниже этого значения. */
    static final int LEATHER_FLOOR = 3;
    /** Пока броня удерживает шкалу, раз в столько тиков каждая часть теряет 1 прочность (600 = 30 сек, ~3 ночи). */
    static final int LEATHER_WEAR_INTERVAL_TICKS = 600;

    // ---- Таёжный Торговец ----
    /** Шанс, что за одну вьюгу появится торговец (очень редко). */
    static final double TRADER_CHANCE_PER_BLIZZARD = 0.10;
    /** Сколько слотов с товарами у торговца. */
    static final int TRADER_SLOTS = 5;
    /** Шанс появления КАЖДОГО бесполезного предмета в его ассортименте. */
    static final double JUNK_CHANCE = 0.70;
    /** Цены в изумрудах. */
    static final int PRICE_EGG = 10;
    static final int PRICE_SAPLING = 4;
    static final int PRICE_FLOWER = 2;
    static final int PRICE_JUNK = 1;
    static final int PRICE_HEAD = 5;

    // ---- Снежные скелеты ----
    static final int SKELETON_INTERVAL_TICKS = 40;
    static final int SKELETON_CAP_PER_PLAYER = 12;
    static final int SKELETON_PACK_SIZE = 4;
    static final boolean REMOVE_SKELETONS_AT_END = true;
    static final float SNOWBALL_DAMAGE = 2.0f;
    static final int SNOWBALL_FREEZE_TICKS = 60;

    // ========================================================================

    public static final String MOD_ID = "blizzard";
    private static final String SKELETON_TAG = "blizzard_skeleton";

    /** Предметы, которыми греются. */
    private enum Fuel {
        CHARCOAL(CHARCOAL_DIVISIONS, CHARCOAL_HOLD_TICKS),
        COAL(COAL_DIVISIONS, COAL_HOLD_TICKS),
        BLAZE_POWDER(BLAZE_DIVISIONS, BLAZE_HOLD_TICKS),
        GUNPOWDER(GUNPOWDER_DIVISIONS, GUNPOWDER_HOLD_TICKS);

        final int divisions;
        final int holdTicks;

        Fuel(int divisions, int holdTicks) {
            this.divisions = divisions;
            this.holdTicks = holdTicks;
        }
    }

    /** Полные сеты брони и их влияние на длину шкалы. */
    private enum ArmorSet {
        NONE(null, null, null, null, 0),
        LEATHER(Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS, 0),
        CHAIN(Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS, 0),
        IRON(Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS, 1),
        DIAMOND(Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS, 2),
        NETHERITE(Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE, Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS, 4);

        final Item head, chest, legs, feet;
        final int bonus;

        ArmorSet(Item head, Item chest, Item legs, Item feet, int bonus) {
            this.head = head;
            this.chest = chest;
            this.legs = legs;
            this.feet = feet;
            this.bonus = bonus;
        }
    }

    private static class PlayerState {
        int warmth = START_WARMTH;
        int hold;            // "насыщение": пока > 0, шкала не убывает
        int drainTimer;
        int leatherTicks;
        int damageTimer;
        int gunpowderStreak;
        long lastGunpowderTick = -1_000_000L;
        long lastUseTick = -1_000_000L;
    }

    private final Random random = new Random();
    private final Map<UUID, PlayerState> players = new HashMap<>();
    private final Map<UUID, Integer> blasts = new HashMap<>();
    private final List<Mob> blizzardMobs = new ArrayList<>();
    private final List<Entity> snowballs = new ArrayList<>();

    private MinecraftServer server;
    private ServerBossEvent bossBar;
    private boolean active;
    private boolean warned3, warned2, warned1;
    private long nextStartMs;
    private long totalTicks;
    private long endTick;
    private Mob trader;
    private boolean traderPlanned;
    private boolean traderSpawned;
    private int traderTick;
    private long globalTick;
    private int tickCounter;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            loadOrSchedule();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            if (bossBar != null) {
                bossBar.removeAllPlayers();
            }
            for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                removeInfiniteBlindness(p);
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);

        // если сервер перезапустили во время вьюги, снимаем "вечную" слепоту
        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
            if (!active) {
                removeInfiniteBlindness(handler.getPlayer());
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> players.remove(newPlayer.getUUID()));

        // правый клик предметом = согреться
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!active || !(player instanceof ServerPlayer sp) || !(world instanceof ServerLevel level)) {
                return InteractionResult.PASS;
            }
            if (!level.dimension().equals(Level.OVERWORLD) || sp.isCreative() || sp.isSpectator()) {
                return InteractionResult.PASS;
            }
            ItemStack stack = player.getItemInHand(hand);
            Fuel fuel = fuelOf(stack);
            if (fuel == null) {
                return InteractionResult.PASS;
            }
            useFuel(sp, level, stack, fuel, hand);
            return InteractionResult.SUCCESS;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
                dispatcher.register(Commands.literal("blizzard")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("start").executes(ctx -> {
                            if (active) {
                                ctx.getSource().sendFailure(Component.literal("Вьюга уже идёт."));
                                return 0;
                            }
                            startBlizzard(DURATION_TICKS);
                            return 1;
                        }))
                        .then(Commands.literal("stop").executes(ctx -> {
                            if (!active) {
                                ctx.getSource().sendFailure(Component.literal("Сейчас вьюги нет."));
                                return 0;
                            }
                            endBlizzard();
                            return 1;
                        }))
                        .then(Commands.literal("status").executes(ctx -> {
                            String text = active
                                    ? "Вьюга идёт, до конца " + fmtTicks(remainingTicks())
                                    : "До следующей вьюги: " + fmtTicks((nextStartMs - System.currentTimeMillis()) / 50);
                            ctx.getSource().sendSuccess(() -> Component.literal(text), false);
                            return 1;
                        }))));
    }

    // ============================== РАСПИСАНИЕ ==============================

    private Path stateFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("blizzard-next-start.txt");
    }

    private void loadOrSchedule() {
        try {
            Path f = stateFile();
            if (Files.exists(f)) {
                long saved = Long.parseLong(Files.readString(f).trim());
                if (saved > System.currentTimeMillis()) {
                    nextStartMs = saved;
                    warned1 = warned2 = warned3 = false;
                    return;
                }
            }
        } catch (Exception ignored) {
            // сломанный файл - просто назначим новое время
        }
        scheduleNext();
    }

    private void scheduleNext() {
        double minutes = MIN_DELAY_MINUTES + random.nextDouble() * (MAX_DELAY_MINUTES - MIN_DELAY_MINUTES);
        nextStartMs = System.currentTimeMillis() + (long) (minutes * 60_000L);
        warned1 = warned2 = warned3 = false;
        try {
            Files.writeString(stateFile(), Long.toString(nextStartMs));
        } catch (Exception ignored) {
        }
    }

    private long remainingTicks() {
        return endTick - globalTick;
    }

    private void onTick(MinecraftServer s) {
        if (server == null) {
            return;
        }
        globalTick++;
        if (!active) {
            idleTick(System.currentTimeMillis());
        } else {
            activeTick();
        }
    }

    private void idleTick(long now) {
        long left = nextStartMs - now;
        if (left <= 0) {
            startBlizzard(DURATION_TICKS);
            return;
        }
        // предупреждения за 3, 2 и 1 минуту
        if (left <= 60_000 && !warned1) {
            warned1 = warned2 = warned3 = true;
            broadcast("Холодный ветер уже пробирает до костей. Вьюга прибудет через 1 минуту! "
                    + "Достаньте уголь, огненный порошок или порох.");
        } else if (left <= 120_000 && !warned2) {
            warned2 = warned3 = true;
            broadcast("Температура падает! Вьюга начнётся через 2 минуты... "
                    + "Оденьтесь потеплее: кожаная броня замедляет остывание.");
        } else if (left <= 180_000 && !warned3) {
            warned3 = true;
            broadcast("До начала вьюги осталось 3 минуты. Снег уже кружится в воздухе… "
                    + "Запаситесь углём, огненным порошком и порохом!");
        }
    }

    private void startBlizzard(long remaining) {
        active = true;
        totalTicks = Math.max(1, remaining);
        endTick = globalTick + remaining;
        tickCounter = 0;
        players.clear();
        blasts.clear();
        blizzardMobs.clear();
        snowballs.clear();

        // Таёжный Торговец: редко, один раз за вьюгу, в случайный момент
        trader = null;
        traderSpawned = false;
        traderPlanned = random.nextDouble() < TRADER_CHANCE_PER_BLIZZARD;
        traderTick = (int) (totalTicks * 0.2) + random.nextInt((int) (totalTicks * 0.5));

        bossBar = new ServerBossEvent(UUID.randomUUID(), title(remaining),
                BossEvent.BossBarColor.BLUE, BossEvent.BossBarOverlay.PROGRESS);
        bossBar.setProgress(1.0f);
        syncBarPlayers();

        // снегопад по обычной механике Майнкрафта: в холодных биомах снег, в тёплых дождь
        runCommand("weather rain " + (remaining + 200));

        broadcast("Вьюга началась! Следите за шкалой тепла над здоровьем и нажимайте ПКМ с предметом в руке: "
                + "древесный уголь +1, уголь +2, порох +3, огненный порошок +4. "
                + "Не давайте шкале опуститься ниже 5 или заполниться полностью. "
                + "Больше 2 порохов подряд - взрыв! Кожаная броня замедляет остывание.");
    }

    private void endBlizzard() {
        active = false;
        if (bossBar != null) {
            bossBar.removeAllPlayers();
            bossBar.setVisible(false);
            bossBar = null;
        }
        if (REMOVE_SKELETONS_AT_END) {
            for (Mob mob : blizzardMobs) {
                if (!mob.isRemoved()) {
                    if (mob.level() instanceof ServerLevel level) {
                        level.sendParticles(ParticleTypes.POOF, mob.getX(), mob.getY() + 1.0, mob.getZ(),
                                8, 0.3, 0.5, 0.3, 0.02);
                    }
                    mob.discard();
                }
            }
        }
        // торговец уходит вместе с вьюгой, а привязанный к нему моб остаётся
        if (trader != null && !trader.isRemoved()) {
            if (trader.level() instanceof ServerLevel level) {
                level.sendParticles(ParticleTypes.POOF, trader.getX(), trader.getY() + 1.0, trader.getZ(),
                        15, 0.4, 0.6, 0.4, 0.03);
            }
            trader.discard();
        }
        trader = null;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            removeInfiniteBlindness(p);
            p.sendSystemMessage(Component.empty(), true);
        }
        blizzardMobs.clear();
        snowballs.clear();
        players.clear();
        blasts.clear();
        runCommand("weather clear");
        broadcast("Вьюга утихла. Можно выдохнуть…");
        scheduleNext();
    }

    private void activeTick() {
        long remaining = remainingTicks();
        if (remaining <= 0) {
            endBlizzard();
            return;
        }
        tickCounter++;

        if (tickCounter % 10 == 0) {
            bossBar.setName(title(remaining));
            bossBar.setProgress(Math.max(0f, Math.min(1f, (float) remaining / totalTicks)));
        }
        if (tickCounter % 20 == 0) {
            syncBarPlayers();
            blizzardMobs.removeIf(Entity::isRemoved);
            // ванильный торговец ночью пьёт зелье невидимости - не даём ему пропасть
            if (trader != null && !trader.isRemoved()) {
                trader.removeEffect(MobEffects.INVISIBILITY);
            }
        }
        if (tickCounter % SKELETON_INTERVAL_TICKS == 0) {
            // торговец появляется ВМЕСТО пачки скелетов
            if (traderPlanned && !traderSpawned && tickCounter >= traderTick) {
                if (spawnTrader()) {
                    traderSpawned = true;
                } else {
                    spawnSkeletons();
                }
            } else {
                spawnSkeletons();
            }
        }
        snowballTick();
        blastTick();

        for (ServerPlayer p : new ArrayList<>(server.getPlayerList().getPlayers())) {
            handlePlayer(p);
        }
    }

    private void runCommand(String command) {
        try {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
        } catch (Exception ignored) {
            // погода - не критично
        }
    }

    // ============================== ШКАЛА ТЕПЛА =============================

    private static Fuel fuelOf(ItemStack stack) {
        if (stack.is(Items.CHARCOAL)) {
            return Fuel.CHARCOAL;
        }
        if (stack.is(Items.COAL)) {
            return Fuel.COAL;
        }
        if (stack.is(Items.BLAZE_POWDER)) {
            return Fuel.BLAZE_POWDER;
        }
        if (stack.is(Items.GUNPOWDER)) {
            return Fuel.GUNPOWDER;
        }
        return null;
    }

    private static ArmorSet armorOf(ServerPlayer p) {
        for (ArmorSet set : ArmorSet.values()) {
            if (set.head == null) {
                continue;
            }
            if (p.getItemBySlot(EquipmentSlot.HEAD).is(set.head)
                    && p.getItemBySlot(EquipmentSlot.CHEST).is(set.chest)
                    && p.getItemBySlot(EquipmentSlot.LEGS).is(set.legs)
                    && p.getItemBySlot(EquipmentSlot.FEET).is(set.feet)) {
                return set;
            }
        }
        return ArmorSet.NONE;
    }

    private PlayerState stateOf(ServerPlayer p) {
        return players.computeIfAbsent(p.getUUID(), k -> new PlayerState());
    }

    private void useFuel(ServerPlayer p, ServerLevel level, ItemStack stack, Fuel fuel, InteractionHand hand) {
        PlayerState st = stateOf(p);
        if (globalTick - st.lastUseTick < USE_COOLDOWN_TICKS) {
            return; // слишком быстро, просто игнорируем клик
        }
        st.lastUseTick = globalTick;
        stack.shrink(1);

        int max = BASE_MAX + armorOf(p).bonus;
        int before = st.warmth;
        st.warmth = Math.min(max, st.warmth + fuel.divisions);
        st.hold = Math.min(HOLD_CAP_TICKS, st.hold + fuel.holdTicks);

        fuelEffects(level, p, fuel);

        // перегрев: загораемся один раз, когда шкала только что заполнилась
        if (before < max && st.warmth >= max) {
            p.igniteForSeconds(OVERHEAT_FIRE_SECONDS);
            p.sendSystemMessage(Component.literal("Слишком жарко! Вы загорелись.").withStyle(ChatFormatting.RED));
        }

        if (fuel == Fuel.GUNPOWDER) {
            if (globalTick - st.lastGunpowderTick > GUNPOWDER_WINDOW_TICKS) {
                st.gunpowderStreak = 0;
            }
            st.lastGunpowderTick = globalTick;
            st.gunpowderStreak++;
            if (st.gunpowderStreak > GUNPOWDER_SAFE_USES && !blasts.containsKey(p.getUUID())) {
                st.gunpowderStreak = 0;
                blasts.put(p.getUUID(), BLAST_DELAY_TICKS);
                level.playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.CREEPER_PRIMED,
                        SoundSource.HOSTILE, 1.0f, 0.5f);
                p.sendSystemMessage(Component.literal("Порох в карманах зашипел!").withStyle(ChatFormatting.RED));
            }
        }

        sendBar(p, st, max);
    }

    private static void fuelEffects(ServerLevel level, ServerPlayer p, Fuel fuel) {
        double x = p.getX();
        double y = p.getY() + 1.0;
        double z = p.getZ();
        switch (fuel) {
            case CHARCOAL -> level.sendParticles(ParticleTypes.SMOKE, x, y, z, 8, 0.25, 0.3, 0.25, 0.01);
            case COAL -> level.sendParticles(ParticleTypes.LARGE_SMOKE, x, y, z, 6, 0.25, 0.3, 0.25, 0.01);
            case BLAZE_POWDER -> level.sendParticles(ParticleTypes.FLAME, x, y, z, 12, 0.25, 0.3, 0.25, 0.03);
            case GUNPOWDER -> level.sendParticles(ParticleTypes.POOF, x, y, z, 6, 0.25, 0.3, 0.25, 0.02);
        }
        level.playSound(null, x, y, z, SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, 0.4f, 1.4f);
    }

    /** Отложенный взрыв "как у крипера". */
    private void blastTick() {
        if (blasts.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, Integer>> it = blasts.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Integer> entry = it.next();
            int left = entry.getValue() - 1;
            if (left > 0) {
                entry.setValue(left);
                continue;
            }
            it.remove();
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p != null && p.isAlive() && p.level() instanceof ServerLevel level) {
                level.explode(null, p.getX(), p.getY(), p.getZ(), BLAST_POWER, Level.ExplosionInteraction.MOB);
            }
        }
    }

    private void handlePlayer(ServerPlayer p) {
        if (!(p.level() instanceof ServerLevel level) || !level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (!p.isAlive() || p.isSpectator() || p.isCreative()) {
            return;
        }

        PlayerState st = stateOf(p);
        ArmorSet armor = armorOf(p);
        int max = BASE_MAX + armor.bonus;
        if (st.warmth > max) {
            st.warmth = max;
        }

        // убывание как у голода: сначала "насыщение", потом сама шкала
        if (st.hold > 0) {
            st.hold--;
        } else if (++st.drainTimer >= DRAIN_INTERVAL_TICKS) {
            st.drainTimer = 0;
            drain(p, st, armor);
        }

        boolean low = st.warmth <= LOW_MAX;
        if (low) {
            // замерзание как в рыхлом снеге: синий экран и замедление
            int cap = p.getTicksRequiredToFreeze() - 1;
            p.setTicksFrozen(Math.min(cap, p.getTicksFrozen() + FREEZE_TICKS_PER_TICK));
            if (++st.damageTimer >= DAMAGE_INTERVAL_TICKS) {
                st.damageTimer = 0;
                p.hurtServer(level, level.damageSources().freeze(), DAMAGE_AMOUNT);
            }
        } else {
            st.damageTimer = 0;
        }

        if ((tickCounter + p.getId()) % 10 == 0) {
            if (low) {
                // слепота выдаётся один раз и без конца, пока игрок не согреется
                if (!p.hasEffect(MobEffects.BLINDNESS)) {
                    p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, MobEffectInstance.INFINITE_DURATION,
                            0, true, false, false));
                }
            } else {
                removeInfiniteBlindness(p);
            }
            sendBar(p, st, max);
        }
    }

    private void drain(ServerPlayer p, PlayerState st, ArmorSet armor) {
        if (armor == ArmorSet.LEATHER && st.warmth <= LEATHER_FLOOR) {
            // кожаная броня держит шкалу, но изнашивается
            st.leatherTicks += DRAIN_INTERVAL_TICKS;
            if (st.leatherTicks >= LEATHER_WEAR_INTERVAL_TICKS) {
                st.leatherTicks -= LEATHER_WEAR_INTERVAL_TICKS;
                for (EquipmentSlot slot : new EquipmentSlot[]{
                        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                    p.getItemBySlot(slot).hurtAndBreak(1, p, slot);
                }
            }
            return;
        }
        if (st.warmth > 0) {
            st.warmth--;
        }
    }

    private static void removeInfiniteBlindness(ServerPlayer p) {
        MobEffectInstance effect = p.getEffect(MobEffects.BLINDNESS);
        if (effect != null && effect.isInfiniteDuration()) {
            p.removeEffect(MobEffects.BLINDNESS);
        }
    }

    private static void sendBar(ServerPlayer p, PlayerState st, int max) {
        int w = Math.max(0, Math.min(max, st.warmth));
        String symbol;
        ChatFormatting color;
        if (w >= max) {
            symbol = "⚠";
            color = ChatFormatting.RED;
        } else if (w >= max - 2) {
            symbol = "🔥";
            color = ChatFormatting.GOLD;
        } else if (w > LOW_MAX) {
            symbol = "☻";
            color = ChatFormatting.GREEN;
        } else {
            symbol = "❄";
            color = ChatFormatting.AQUA;
        }
        MutableComponent bar = Component.literal(symbol + " ").withStyle(color);
        bar.append(Component.literal("|".repeat(w)).withStyle(color));
        bar.append(Component.literal("|".repeat(max - w)).withStyle(ChatFormatting.DARK_GRAY));
        p.sendSystemMessage(bar, true);
    }

    // ============================== ТАЁЖНЫЙ ТОРГОВЕЦ ========================

    /** Яйца спавна берём только у этих мирных и нейтральных мобов (враждебные не продаются). */
    private static final List<String> PEACEFUL_MOBS = List.of(
            "allay", "armadillo", "axolotl", "bat", "bee", "camel", "cat", "chicken", "cod", "cow",
            "dolphin", "donkey", "fox", "frog", "glow_squid", "goat", "horse", "llama", "mooshroom",
            "mule", "ocelot", "panda", "parrot", "pig", "polar_bear", "pufferfish", "rabbit", "salmon",
            "sheep", "sniffer", "squid", "strider", "tadpole", "trader_llama", "tropical_fish", "turtle",
            "villager", "wandering_trader", "wolf", "copper_golem", "happy_ghast", "nautilus");

    private static final List<String> FLOWERS = List.of(
            "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip",
            "white_tulip", "pink_tulip", "oxeye_daisy", "cornflower", "lily_of_the_valley", "torchflower",
            "open_eyeblossom", "closed_eyeblossom", "wither_rose", "sunflower", "lilac", "rose_bush",
            "peony", "pitcher_plant", "pink_petals", "wildflowers", "spore_blossom", "cactus_flower");

    private record Wares(ItemStack stack, int price) {
    }

    private static Map<String, Item> vanillaItems;

    /** Все предметы ваниллы по названию (например "oak_sapling"). Строится один раз. */
    private static Map<String, Item> vanillaItems() {
        if (vanillaItems == null) {
            Map<String, Item> map = new HashMap<>();
            for (Item item : BuiltInRegistries.ITEM) {
                var id = BuiltInRegistries.ITEM.getKey(item);
                if (id.getNamespace().equals("minecraft")) {
                    map.put(id.getPath(), item);
                }
            }
            vanillaItems = map;
        }
        return vanillaItems;
    }

    private List<Wares> buildWares() {
        Map<String, Item> all = vanillaItems();

        List<Item> eggs = new ArrayList<>();
        for (String mob : PEACEFUL_MOBS) {
            Item egg = all.get(mob + "_spawn_egg");
            if (egg != null) {
                eggs.add(egg);
            }
        }
        List<Item> saplings = new ArrayList<>();
        for (Map.Entry<String, Item> e : all.entrySet()) {
            if (e.getKey().endsWith("_sapling") || e.getKey().equals("mangrove_propagule")) {
                saplings.add(e.getValue());
            }
        }
        List<Item> flowers = new ArrayList<>();
        for (String name : FLOWERS) {
            Item flower = all.get(name);
            if (flower != null) {
                flowers.add(flower);
            }
        }

        List<Wares> result = new ArrayList<>();

        // бесполезные предметы "для баланса": каждый есть в продаже с шансом JUNK_CHANCE
        List<Wares> junk = new ArrayList<>();
        junk.add(new Wares(new ItemStack(Items.CHARCOAL), PRICE_JUNK));
        junk.add(new Wares(new ItemStack(Items.LILY_PAD), PRICE_JUNK));
        junk.add(new Wares(new ItemStack(Items.POISONOUS_POTATO), PRICE_JUNK));
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        if (!online.isEmpty()) {
            ServerPlayer owner = online.get(random.nextInt(online.size()));
            ItemStack head = new ItemStack(Items.PLAYER_HEAD);
            head.set(DataComponents.PROFILE, ResolvableProfile.createResolved(owner.getGameProfile()));
            junk.add(new Wares(head, PRICE_HEAD));
        }
        for (Wares w : junk) {
            if (result.size() < TRADER_SLOTS && random.nextDouble() < JUNK_CHANCE) {
                result.add(w);
            }
        }

        // остальные слоты - яйца, саженцы и цветы, по одному экземпляру каждого
        List<List<Item>> pools = new ArrayList<>();
        List<Integer> prices = new ArrayList<>();
        if (!eggs.isEmpty()) {
            pools.add(eggs);
            prices.add(PRICE_EGG);
        }
        if (!saplings.isEmpty()) {
            pools.add(saplings);
            prices.add(PRICE_SAPLING);
        }
        if (!flowers.isEmpty()) {
            pools.add(flowers);
            prices.add(PRICE_FLOWER);
        }
        Set<Item> used = new HashSet<>();
        int guard = 0;
        while (!pools.isEmpty() && result.size() < TRADER_SLOTS && guard++ < 300) {
            int category = random.nextInt(pools.size());
            List<Item> pool = pools.get(category);
            Item item = pool.get(random.nextInt(pool.size()));
            if (used.add(item)) {
                result.add(new Wares(new ItemStack(item), prices.get(category)));
            }
        }

        Collections.shuffle(result, random);
        return result;
    }

    /** Возвращает true, если торговец появился. */
    private boolean spawnTrader() {
        ServerLevel level = server.overworld();
        List<ServerPlayer> candidates = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level().dimension().equals(Level.OVERWORLD) && p.isAlive() && !p.isSpectator()) {
                candidates.add(p);
            }
        }
        Collections.shuffle(candidates, random);

        for (ServerPlayer p : candidates) {
            BlockPos spot = null;
            for (int attempt = 0; attempt < 10 && spot == null; attempt++) {
                double angle = random.nextDouble() * Math.PI * 2;
                double dist = 8 + random.nextDouble() * 6;
                spot = findStandable(level,
                        (int) Math.floor(p.getX() + Math.cos(angle) * dist),
                        p.getBlockY() + 2,
                        (int) Math.floor(p.getZ() + Math.sin(angle) * dist), 0.0);
            }
            if (spot == null) {
                continue;
            }

            var wanderer = EntityTypes.WANDERING_TRADER.spawn(level, spot, EntitySpawnReason.EVENT);
            if (wanderer == null) {
                continue;
            }
            wanderer.setCustomName(Component.literal("Таёжный Торговец").withStyle(ChatFormatting.AQUA));
            wanderer.setCustomNameVisible(true);

            // свои товары вместо ванильных: 5 слотов, каждый можно купить один раз
            MerchantOffers offers = wanderer.getOffers();
            offers.clear();
            for (Wares w : buildWares()) {
                offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, w.price()), w.stack(), 1, 0, 0.0f));
            }

            // вместо лам - один земной дружелюбный моб на привязи
            BlockPos petSpot = findStandable(level, spot.getX() + random.nextInt(5) - 2, spot.getY() + 2,
                    spot.getZ() + random.nextInt(5) - 2, 0.0);
            if (petSpot == null) {
                petSpot = spot;
            }
            Mob pet = switch (random.nextInt(4)) {
                case 0 -> EntityTypes.SHEEP.spawn(level, petSpot, EntitySpawnReason.EVENT);
                case 1 -> EntityTypes.COW.spawn(level, petSpot, EntitySpawnReason.EVENT);
                case 2 -> EntityTypes.PIG.spawn(level, petSpot, EntitySpawnReason.EVENT);
                default -> EntityTypes.HORSE.spawn(level, petSpot, EntitySpawnReason.EVENT);
            };
            if (pet != null) {
                pet.setPersistenceRequired();
                pet.setLeashedTo(wanderer, true);
            }

            trader = wanderer;
            level.sendParticles(ParticleTypes.POOF, spot.getX() + 0.5, spot.getY() + 1.0, spot.getZ() + 0.5,
                    15, 0.4, 0.6, 0.4, 0.03);

            Component message = Component.literal("Таёжный Торговец появился возле игрока ")
                    .withStyle(ChatFormatting.AQUA)
                    .append(p.getName().copy().withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal("! Он исчезнет вместе с вьюгой.").withStyle(ChatFormatting.AQUA));
            server.getPlayerList().broadcastSystemMessage(message, false);
            return true;
        }
        return false;
    }

    // ============================== СНЕЖНЫЕ СКЕЛЕТЫ =========================

    private void spawnSkeletons() {
        ServerLevel level = server.overworld();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.level().dimension().equals(Level.OVERWORLD) || !p.isAlive() || p.isSpectator()) {
                continue;
            }
            int near = 0;
            for (Mob mob : blizzardMobs) {
                if (mob.distanceToSqr(p) < 96.0 * 96.0) {
                    near++;
                }
            }
            int room = SKELETON_CAP_PER_PLAYER - near;
            if (room <= 0) {
                continue;
            }

            BlockPos center = findSpawnSpotAround(level, p);
            if (center == null) {
                continue;
            }
            int count = Math.min(SKELETON_PACK_SIZE, room);
            for (int i = 0; i < count; i++) {
                BlockPos pos = i == 0 ? center : findStandable(level,
                        center.getX() + random.nextInt(7) - 3, center.getY() + 2,
                        center.getZ() + random.nextInt(7) - 3);
                if (pos == null) {
                    continue;
                }
                spawnOneSkeleton(level, pos);
            }
        }
    }

    private BlockPos findSpawnSpotAround(ServerLevel level, ServerPlayer p) {
        for (int attempt = 0; attempt < 10; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double dist = 24 + random.nextDouble() * 16;
            int x = (int) Math.floor(p.getX() + Math.cos(angle) * dist);
            int z = (int) Math.floor(p.getZ() + Math.sin(angle) * dist);
            int y = p.getBlockY() + random.nextInt(13) - 6;
            BlockPos pos = findStandable(level, x, y, z);
            if (pos != null) {
                return pos;
            }
        }
        return null;
    }

    /** Ищет ровное место для моба: идём вниз от y до 6 блоков. */
    private BlockPos findStandable(ServerLevel level, int x, int y, int z) {
        return findStandable(level, x, y, z, 20.0);
    }

    /** minPlayerDist: рядом с местом не должно быть игроков ближе этого расстояния (0 - не проверять). */
    private BlockPos findStandable(ServerLevel level, int x, int y, int z, double minPlayerDist) {
        if (!level.hasChunk(x >> 4, z >> 4)) {
            return null;
        }
        for (int dy = 0; dy <= 6; dy++) {
            BlockPos feet = new BlockPos(x, y - dy, z);
            BlockPos floor = feet.below();
            BlockPos head = feet.above();
            if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) {
                continue;
            }
            if (!level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                    || !level.getBlockState(head).getCollisionShape(level, head).isEmpty()
                    || !level.getFluidState(feet).isEmpty()) {
                continue;
            }
            if (minPlayerDist > 0
                    && level.getNearestPlayer(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, minPlayerDist, false) != null) {
                return null;
            }
            return feet;
        }
        return null;
    }

    /** Поле goalSelector в Mob защищённое, поэтому достаём его через рефлексию. */
    private static GoalSelector goalSelectorOf(Mob mob) {
        try {
            Field field = Mob.class.getDeclaredField("goalSelector");
            field.setAccessible(true);
            return (GoalSelector) field.get(mob);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Не удалось получить goalSelector", e);
        }
    }

    private void spawnOneSkeleton(ServerLevel level, BlockPos pos) {
        var skeleton = EntityTypes.SKELETON.spawn(level, pos, EntitySpawnReason.EVENT);
        if (skeleton == null) {
            return;
        }
        skeleton.addTag(SKELETON_TAG);
        // тыквенная маска: заодно скелет не горит на солнце
        skeleton.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.CARVED_PUMPKIN));
        skeleton.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.SNOWBALL, 16));
        skeleton.setDropChance(EquipmentSlot.HEAD, 0.0f);
        skeleton.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
        skeleton.setCanPickUpLoot(false);
        // убираем стрельбу из лука и ближний бой, ставим свою стрельбу снежками
        GoalSelector goals = goalSelectorOf(skeleton);
        goals.removeAllGoals(g -> g instanceof RangedBowAttackGoal<?> || g instanceof MeleeAttackGoal);
        goals.addGoal(2, new SnowballAttackGoal(skeleton, snowballs::add));
        blizzardMobs.add(skeleton);
    }

    /** Стрельба снежками вместо стрел. */
    private static class SnowballAttackGoal extends Goal {
        private final Mob mob;
        private final Consumer<Entity> tracker;
        private int cooldown = 20;

        SnowballAttackGoal(Mob mob, Consumer<Entity> tracker) {
            this.mob = mob;
            this.tracker = tracker;
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            LivingEntity target = mob.getTarget();
            return target != null && target.isAlive();
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override
        public void start() {
            mob.setAggressive(true);
        }

        @Override
        public void stop() {
            mob.setAggressive(false);
            mob.getNavigation().stop();
            cooldown = 20;
        }

        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            LivingEntity target = mob.getTarget();
            if (target == null || !(mob.level() instanceof ServerLevel level)) {
                return;
            }
            double distSq = mob.distanceToSqr(target);
            boolean sees = mob.getSensing().hasLineOfSight(target);
            mob.getLookControl().setLookAt(target, 30.0f, 30.0f);

            if (!sees || distSq > 12.0 * 12.0) {
                mob.getNavigation().moveTo(target, 1.0);
            } else {
                mob.getNavigation().stop();
            }

            if (--cooldown <= 0 && sees && distSq <= 20.0 * 20.0) {
                throwSnowball(level, target);
                cooldown = 30 + mob.getRandom().nextInt(20);
            }
        }

        private void throwSnowball(ServerLevel level, LivingEntity target) {
            var ball = EntityTypes.SNOWBALL.create(level, EntitySpawnReason.EVENT);
            if (ball == null) {
                return;
            }
            ball.setOwner(mob);
            ball.setItem(new ItemStack(Items.SNOWBALL));
            ball.setPos(mob.getX(), mob.getEyeY() - 0.1, mob.getZ());
            double dx = target.getX() - mob.getX();
            double dy = target.getEyeY() - ball.getY();
            double dz = target.getZ() - mob.getZ();
            double h = Math.sqrt(dx * dx + dz * dz);
            ball.shoot(dx, dy + h * 0.2, dz, 1.4f, 4.0f);
            level.addFreshEntity(ball);
            tracker.accept(ball);
            level.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
                    SoundEvents.SNOWBALL_THROW, SoundSource.HOSTILE, 1.0f, 0.6f);
        }
    }

    /** Ванильный снежок по игроку урона не наносит, поэтому попадание ловим сами. */
    private void snowballTick() {
        if (snowballs.isEmpty()) {
            return;
        }
        Iterator<Entity> it = snowballs.iterator();
        while (it.hasNext()) {
            Entity ball = it.next();
            if (!ball.isRemoved()) {
                continue;
            }
            it.remove();
            if (!(ball.level() instanceof ServerLevel level)) {
                continue;
            }
            Vec3 from = ball.position();
            Vec3 to = from.add(ball.getDeltaMovement());
            for (ServerPlayer p : level.players()) {
                if (!p.isAlive() || p.isSpectator() || p.isCreative()) {
                    continue;
                }
                var box = p.getBoundingBox().inflate(0.4);
                if (box.contains(from) || box.clip(from, to).isPresent()) {
                    p.hurtServer(level, level.damageSources().freeze(), SNOWBALL_DAMAGE);
                    p.setTicksFrozen(p.getTicksFrozen() + SNOWBALL_FREEZE_TICKS);
                    break;
                }
            }
        }
    }

    // ============================== ЧАТ И БОСС-БАР ==========================

    private void broadcast(String text) {
        server.getPlayerList().broadcastSystemMessage(Component.literal(text).withStyle(ChatFormatting.AQUA), false);
    }

    private Component title(long remainingTicks) {
        return Component.literal("❄ Вьюга — до конца: " + fmtTicks(remainingTicks)).withStyle(ChatFormatting.AQUA);
    }

    /** Показывает бар всем онлайн-игрокам и убирает ушедших. */
    private void syncBarPlayers() {
        if (bossBar == null) {
            return;
        }
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        for (ServerPlayer p : online) {
            bossBar.addPlayer(p);
        }
        for (ServerPlayer p : new ArrayList<>(bossBar.getPlayers())) {
            if (!online.contains(p)) {
                bossBar.removePlayer(p);
            }
        }
    }

    /** Тики -> "м:сс" (20 тиков = 1 секунда). */
    private static String fmtTicks(long ticks) {
        long total = Math.max(0, ticks) / 20;
        return String.format("%d:%02d", total / 60, total % 60);
    }
}
