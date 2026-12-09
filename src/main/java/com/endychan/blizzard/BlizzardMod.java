package com.endychan.blizzard;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * Серверная вьюга. Ставится ТОЛЬКО на сервер, клиентам ничего ставить не нужно:
 * босс-бар, чат, эффекты, блоки и мобы - всё это обычные ванильные пакеты.
 */
public class BlizzardMod implements ModInitializer {

    // ======================= НАСТРОЙКИ (можно менять) =======================

    /** Вьюга приходит через случайное РЕАЛЬНОЕ время: от и до (в минутах). */
    static final double MIN_DELAY_MINUTES = 40;
    static final double MAX_DELAY_MINUTES = 120;

    /** Сколько длится вьюга (реальное время). */
    static final long DURATION_MS = 5 * 60 * 1000L;

    // ---- Холод ----
    /** Раз в сколько тиков холод наносит урон (80 тиков = 4 сек). */
    static final int DAMAGE_INTERVAL_TICKS = 80;
    /** Урон за раз (1.0 = половина сердца). */
    static final float DAMAGE_AMOUNT = 1.0f;
    /** Насколько быстро нарастает "замерзание" в тиках за тик (как в рыхлом снеге). */
    static final int FREEZE_TICKS_PER_TICK = 3;
    /**
     * Длительность слепоты в тиках (обновляется постоянно).
     * 20 и больше = полная ванильная слепота. Меньше = слабее (эффект плавно гаснет).
     */
    static final int BLINDNESS_TICKS = 20;

    // ---- Тепло ----
    /** Игрок согрет, если уровень света от блоков на нём не меньше этого. Факел даёт 14, фонарь и костёр 15, души - только 10. */
    static final int WARM_LIGHT_LEVEL = 11;
    /** Вокруг игрока ищем настоящий (не душевый) источник в этом радиусе. */
    static final int WARM_SOURCE_RADIUS = 5;

    /** Внутреннее ХП источников тепла. За каждую секунду вьюги уходит в среднем 1 ед. */
    static final int TORCH_HP = 60;       // ~1 минута
    static final int LANTERN_HP = 300;    // ~5 минут
    static final int CAMPFIRE_HP = 600;   // ~10 минут (две вьюги)

    // ---- Снег ----
    /** Попыток поставить снег за тик на каждого игрока. */
    static final int SNOW_ATTEMPTS_PER_TICK = 2;
    static final int SNOW_RADIUS = 40;
    /** Шанс, что снег ляжет рядом с уже существующим бугром (так растут большие сугробы). */
    static final float SNOW_DRIFT_CHANCE = 0.6f;
    /** Максимальный перепад высоты между сугробом и соседним столбцом. */
    static final int SNOW_MAX_SLOPE = 3;
    /** Шанс, что вместо слоя снега появится рыхлый снег, в который проваливаешься. */
    static final float POWDER_SNOW_CHANCE = 0.03f;

    // ---- Снежные скелеты ----
    /** Раз в сколько тиков пробуем заспавнить пачку (40 тиков = 2 сек). */
    static final int SKELETON_INTERVAL_TICKS = 40;
    /** Максимум снежных скелетов рядом с одним игроком (в радиусе 96 блоков). */
    static final int SKELETON_CAP_PER_PLAYER = 12;
    /** Размер пачки, как у ванильных скелетов. */
    static final int SKELETON_PACK_SIZE = 4;
    /** Убирать скелетов, когда вьюга кончилась. */
    static final boolean REMOVE_SKELETONS_AT_END = true;
    /** Урон и заморозка от попадания снежка по игроку. */
    static final float SNOWBALL_DAMAGE = 2.0f;
    static final int SNOWBALL_FREEZE_TICKS = 60;

    // ========================================================================

    public static final String MOD_ID = "blizzard";
    private static final String SKELETON_TAG = "blizzard_skeleton";
    private static final String[] SIDES = {"Севера", "Юга", "Востока", "Запада"};

    /** Блоки профессий: на них снег не ложится. */
    private static final Set<Block> JOB_BLOCKS = Set.of(
            Blocks.BLAST_FURNACE, Blocks.SMOKER, Blocks.CARTOGRAPHY_TABLE, Blocks.BREWING_STAND,
            Blocks.COMPOSTER, Blocks.BARREL, Blocks.FLETCHING_TABLE, Blocks.CAULDRON,
            Blocks.WATER_CAULDRON, Blocks.LAVA_CAULDRON, Blocks.POWDER_SNOW_CAULDRON,
            Blocks.LECTERN, Blocks.SMITHING_TABLE, Blocks.STONECUTTER, Blocks.LOOM, Blocks.GRINDSTONE);

    private static class PlayerState {
        boolean cold;
        int damageTimer;
    }

    private final Random random = new Random();
    private final Map<UUID, PlayerState> players = new HashMap<>();
    private final Map<Long, Integer> heatHp = new HashMap<>();
    private final List<BlockPos> drifts = new ArrayList<>();
    private final List<Mob> blizzardMobs = new ArrayList<>();
    private final List<Entity> snowballs = new ArrayList<>();

    private MinecraftServer server;
    private ServerBossEvent bossBar;
    private boolean active;
    private String windFrom = SIDES[0];
    private long nextStartMs;
    private long endMs;
    private boolean warned3, warned2, warned1;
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
        });
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
                dispatcher.register(Commands.literal("blizzard")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("start").executes(ctx -> {
                            if (active) {
                                ctx.getSource().sendFailure(Component.literal("Вьюга уже идёт."));
                                return 0;
                            }
                            startBlizzard();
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
                            long now = System.currentTimeMillis();
                            String text = active
                                    ? "Вьюга идёт, до конца " + fmt(endMs - now)
                                    : "До следующей вьюги: " + fmt(nextStartMs - now);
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

    // ============================== ГЛАВНЫЙ ТИК =============================

    private void onTick(MinecraftServer s) {
        if (server == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!active) {
            idleTick(now);
        } else {
            activeTick(now);
        }
    }

    private void idleTick(long now) {
        long left = nextStartMs - now;
        if (left <= 0) {
            startBlizzard();
            return;
        }
        if (left <= 60_000 && !warned1) {
            warned1 = warned2 = warned3 = true;
            broadcast("Холодный ветер уже пробирает до костей. Вьюга прибудет через 1 минуту!");
        } else if (left <= 120_000 && !warned2) {
            warned2 = warned3 = true;
            broadcast("Температура падает, найдите теплое укрытие! Вьюга начнётся через 2 минуты...");
        } else if (left <= 180_000 && !warned3) {
            warned3 = true;
            broadcast("До начала вьюги осталось 3 минуты. Снег уже кружится в воздухе…");
        }
    }

    private void startBlizzard() {
        windFrom = SIDES[random.nextInt(SIDES.length)];
        active = true;
        endMs = System.currentTimeMillis() + DURATION_MS;
        tickCounter = 0;
        players.clear();
        drifts.clear();
        blizzardMobs.clear();
        snowballs.clear();

        bossBar = new ServerBossEvent(UUID.randomUUID(), title(DURATION_MS),
                BossEvent.BossBarColor.BLUE, BossEvent.BossBarOverlay.PROGRESS);
        bossBar.setProgress(1.0f);
        syncBarPlayers();

        broadcast("Вьюга дует с " + windFrom + "! Видимость снижается, факела быстро тухнут, "
                + "а вы получаете урон от холода. Укройтесь в теплом месте!");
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
        blizzardMobs.clear();
        snowballs.clear();
        players.clear();
        drifts.clear();
        broadcast("Вьюга утихла. Можно выдохнуть…");
        scheduleNext();
    }

    private void activeTick(long now) {
        long left = endMs - now;
        if (left <= 0) {
            endBlizzard();
            return;
        }
        tickCounter++;

        if (tickCounter % 10 == 0) {
            bossBar.setName(title(left));
            bossBar.setProgress(Math.max(0f, Math.min(1f, (float) left / DURATION_MS)));
        }
        if (tickCounter % 20 == 0) {
            syncBarPlayers();
            heatTick();
            blizzardMobs.removeIf(Entity::isRemoved);
        }
        if (tickCounter % SKELETON_INTERVAL_TICKS == 0) {
            spawnSkeletons();
        }
        snowballTick();

        for (ServerPlayer p : new ArrayList<>(server.getPlayerList().getPlayers())) {
            handlePlayer(p);
        }
    }

    // ============================== ИГРОКИ ==================================

    private void handlePlayer(ServerPlayer p) {
        if (!(p.level() instanceof ServerLevel level) || !level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (!p.isAlive() || p.isSpectator()) {
            return;
        }

        PlayerState st = players.computeIfAbsent(p.getUUID(), k -> new PlayerState());

        // снег падает вокруг любого игрока
        snowAround(level, p);

        if (p.isCreative()) {
            st.cold = false;
            return;
        }

        // холод действует ВЕЗДЕ (и в домах, и в шахтах), спасает только тепло от света
        if ((tickCounter + p.getId()) % 10 == 0) {
            st.cold = !isWarm(level, p.blockPosition());
        }

        if (st.cold) {
            // нарастающее замерзание, как в рыхлом снеге: синий экран и замедление
            int cap = p.getTicksRequiredToFreeze() - 1;
            p.setTicksFrozen(Math.min(cap, p.getTicksFrozen() + FREEZE_TICKS_PER_TICK));

            if ((tickCounter & 1) == 0) {
                p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, BLINDNESS_TICKS, 0, true, false, false));
            }
            if (++st.damageTimer >= DAMAGE_INTERVAL_TICKS) {
                st.damageTimer = 0;
                // кожаная броня защищает от замерзания, как в ванили
                if (p.canFreeze()) {
                    p.hurtServer(level, level.damageSources().freeze(), DAMAGE_AMOUNT);
                }
            }
        } else {
            st.damageTimer = 0;
        }
    }

    // ============================== ТЕПЛО ===================================

    /** Живой источник тепла и его максимальное ХП. Души-версии сюда НЕ входят. */
    private static int heatMaxHp(BlockState state) {
        if (state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH)) {
            return TORCH_HP;
        }
        if (state.is(Blocks.LANTERN)) {
            return LANTERN_HP;
        }
        if (state.is(Blocks.CAMPFIRE) && state.getValue(CampfireBlock.LIT)) {
            return CAMPFIRE_HP;
        }
        return 0;
    }

    /**
     * Тепло идёт от света: на игроке должен быть достаточный свет от блоков,
     * И рядом должен стоять настоящий факел/фонарь/костёр (а не душевый и не светокамень).
     */
    private boolean isWarm(ServerLevel level, BlockPos feet) {
        if (level.getBrightness(LightLayer.BLOCK, feet) < WARM_LIGHT_LEVEL) {
            return false;
        }
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int r = WARM_SOURCE_RADIUS;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -2; dy <= 3; dy++) {
                    m.set(feet.getX() + dx, feet.getY() + dy, feet.getZ() + dz);
                    if (heatMaxHp(level.getBlockState(m)) > 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Раз в секунду: источники тепла рядом с игроками теряют ХП (везде, не только под небом). */
    private void heatTick() {
        Set<Long> seen = new HashSet<>();
        ServerLevel overworld = server.overworld();
        final int rxz = 12;
        final int ry = 6;

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.level().dimension().equals(Level.OVERWORLD)) {
                continue;
            }
            BlockPos c = p.blockPosition();
            BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
            for (int dx = -rxz; dx <= rxz; dx++) {
                for (int dz = -rxz; dz <= rxz; dz++) {
                    int x = c.getX() + dx;
                    int z = c.getZ() + dz;
                    if (!overworld.hasChunk(x >> 4, z >> 4)) {
                        continue;
                    }
                    for (int dy = -ry; dy <= ry; dy++) {
                        m.set(x, c.getY() + dy, z);
                        BlockState state = overworld.getBlockState(m);
                        int maxHp = heatMaxHp(state);
                        if (maxHp <= 0) {
                            continue;
                        }
                        BlockPos pos = m.immutable();
                        long key = pos.asLong();
                        if (!seen.add(key)) {
                            continue;
                        }
                        if (isCooking(overworld, pos, state)) {
                            continue; // костёр с едой неуязвим
                        }
                        int hp = heatHp.getOrDefault(key, maxHp) - random.nextInt(3); // 0..2, в среднем 1
                        if (hp <= 0) {
                            heatHp.remove(key);
                            extinguish(overworld, pos, state);
                        } else {
                            heatHp.put(key, hp);
                        }
                    }
                }
            }
        }

        // чистим записи про блоки, которых больше нет
        if (tickCounter % 200 == 0) {
            heatHp.keySet().removeIf(key -> {
                BlockPos pos = BlockPos.of(key);
                return overworld.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                        && heatMaxHp(overworld.getBlockState(pos)) <= 0;
            });
        }
    }

    private static boolean isCooking(ServerLevel level, BlockPos pos, BlockState state) {
        if (!state.is(Blocks.CAMPFIRE)) {
            return false;
        }
        return level.getBlockEntity(pos) instanceof CampfireBlockEntity campfire
                && campfire.getItems().stream().anyMatch(stack -> !stack.isEmpty());
    }

    private static void extinguish(ServerLevel level, BlockPos pos, BlockState old) {
        Block soul;
        if (old.is(Blocks.TORCH)) {
            soul = Blocks.SOUL_TORCH;
        } else if (old.is(Blocks.WALL_TORCH)) {
            soul = Blocks.SOUL_WALL_TORCH;
        } else if (old.is(Blocks.LANTERN)) {
            soul = Blocks.SOUL_LANTERN;
        } else {
            soul = Blocks.SOUL_CAMPFIRE;
        }
        level.setBlock(pos, copyProperties(old, soul.defaultBlockState()), Block.UPDATE_ALL);
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.6f, 1.0f);
        level.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.7, pos.getZ() + 0.5,
                6, 0.12, 0.12, 0.12, 0.01);
    }

    private static BlockState copyProperties(BlockState from, BlockState to) {
        for (Property<?> property : from.getProperties()) {
            to = copyOne(from, to, property);
        }
        return to;
    }

    private static <T extends Comparable<T>> BlockState copyOne(BlockState from, BlockState to, Property<T> property) {
        return to.hasProperty(property) ? to.setValue(property, from.getValue(property)) : to;
    }

    // ============================== СНЕГ ====================================

    /** На каких блоках снег лежать не должен: листва, тропинки, грядки, блоки профессий. */
    private static boolean isForbiddenBase(BlockState state) {
        return state.is(BlockTags.LEAVES)
                || state.is(Blocks.DIRT_PATH)
                || state.is(Blocks.FARMLAND)
                || JOB_BLOCKS.contains(state.getBlock());
    }

    private void snowAround(ServerLevel level, ServerPlayer p) {
        for (int i = 0; i < SNOW_ATTEMPTS_PER_TICK; i++) {
            boolean fromDrift = !drifts.isEmpty() && random.nextFloat() < SNOW_DRIFT_CHANCE;
            int x;
            int z;
            if (fromDrift) {
                BlockPos c = drifts.get(random.nextInt(drifts.size()));
                x = c.getX() + random.nextInt(5) - 2;
                z = c.getZ() + random.nextInt(5) - 2;
            } else {
                x = p.getBlockX() + random.nextInt(SNOW_RADIUS * 2 + 1) - SNOW_RADIUS;
                z = p.getBlockZ() + random.nextInt(SNOW_RADIUS * 2 + 1) - SNOW_RADIUS;
            }
            BlockPos placed = addSnow(level, x, z);
            if (placed != null && !fromDrift) {
                if (drifts.size() < 256) {
                    drifts.add(placed);
                } else {
                    drifts.set(random.nextInt(drifts.size()), placed);
                }
            }
        }
    }

    /** Добавляет один слой снега (или редко - рыхлый снег) в столбце. Возвращает позицию или null. */
    private BlockPos addSnow(ServerLevel level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)
                || !level.hasChunk((x + 1) >> 4, z >> 4) || !level.hasChunk((x - 1) >> 4, z >> 4)
                || !level.hasChunk(x >> 4, (z + 1) >> 4) || !level.hasChunk(x >> 4, (z - 1) >> 4)) {
            return null;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);

        // сугроб не должен быть слишком крутым - так получаются бугры, а не столбы
        int lowest = Math.min(
                Math.min(level.getHeight(Heightmap.Types.MOTION_BLOCKING, x + 1, z),
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING, x - 1, z)),
                Math.min(level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z + 1),
                        level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z - 1)));
        if (y - lowest > SNOW_MAX_SLOPE) {
            return null;
        }

        BlockPos pos = new BlockPos(x, y, z);
        BlockState cur = level.getBlockState(pos);
        BlockPos below = pos.below();
        BlockState belowState = level.getBlockState(below);

        // если верхушкой считается слой снега под нами - наращиваем его
        if (!cur.is(Blocks.SNOW) && belowState.is(Blocks.SNOW)) {
            pos = below;
            cur = belowState;
            belowState = level.getBlockState(pos.below());
        }

        BlockState result;
        if (cur.is(Blocks.SNOW)) {
            int layers = cur.getValue(SnowLayerBlock.LAYERS);
            result = layers < 8
                    ? cur.setValue(SnowLayerBlock.LAYERS, layers + 1)
                    : Blocks.SNOW_BLOCK.defaultBlockState();
        } else {
            if (!(cur.isAir() || cur.canBeReplaced()) || !level.getFluidState(pos).isEmpty()) {
                return null;
            }
            if (isForbiddenBase(belowState)) {
                return null;
            }
            if (random.nextFloat() < POWDER_SNOW_CHANCE) {
                result = Blocks.POWDER_SNOW.defaultBlockState();
            } else {
                BlockState snow = Blocks.SNOW.defaultBlockState();
                if (!snow.canSurvive(level, pos)) {
                    return null;
                }
                result = snow;
            }
        }
        level.setBlockAndUpdate(pos, Block.pushEntitiesUp(cur, result, level, pos));
        return pos;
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
            if (level.getNearestPlayer(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 20.0, false) != null) {
                return null;
            }
            return feet;
        }
        return null;
    }

    private void spawnOneSkeleton(ServerLevel level, BlockPos pos) {
        var skeleton = EntityType.SKELETON.spawn(level, pos, EntitySpawnReason.EVENT);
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
        skeleton.goalSelector.removeAllGoals(g -> g instanceof RangedBowAttackGoal<?> || g instanceof MeleeAttackGoal);
        skeleton.goalSelector.addGoal(2, new SnowballAttackGoal(skeleton, snowballs::add));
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
            var ball = EntityType.SNOWBALL.create(level, EntitySpawnReason.EVENT);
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
            mob.swing(InteractionHand.MAIN_HAND);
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

    private Component title(long leftMs) {
        return Component.literal("❄ Вьюга — до конца: " + fmt(leftMs)).withStyle(ChatFormatting.AQUA);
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

    private static String fmt(long ms) {
        long total = Math.max(0, ms) / 1000;
        return String.format("%d:%02d", total / 60, total % 60);
    }
}
