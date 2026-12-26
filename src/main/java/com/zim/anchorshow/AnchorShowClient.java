package com.zim.anchorshow;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * Шоу якорей возрождения по кругу (клиентский Fabric-мод).
 *
 * На каждую сторону:
 *   1) якорь на 2 блока вперёд;
 *   2) светокамень -> заряд якоря;
 *   3) светокамень-защита на 1 блок вперёд;
 *   4) взрыв якоря и мгновенный поворот на следующую сторону.
 *
 * По одному шагу за тик: 4 шага на сторону = 4 тика, четыре стороны ~16 тиков.
 *
 * ВАЖНО (1.7.0): все цели считаются от точки старта (origin), а не от текущих ног.
 * Взрывы выбивают землю, игрок проседает в кратер — раньше из-за этого после
 * пары сторон цели уезжали вниз и поставка блоков ломалась.
 *
 * Бессмертие: при каждом включении шлются
 *   effect give @s minecraft:resistance infinite 255 true
 *   effect give @s minecraft:saturation infinite 255 true
 * Никаких проверок и никакого снятия эффектов.
 *
 * Анти-кнокбек: на клиенте гасится velocity игрока после каждого взрыва
 * (EntityMixin), поэтому взрывной отброс тебя не сдвигает.
 */
public class AnchorShowClient implements ClientModInitializer {

    public static KeyBinding toggleKey;

    // Тиков между событиями (якорь -> заряд -> защита -> взрыв -> поворот).
    // 0 = лишнего не ждём: клик идёт на первом тике, когда взгляд реально
    // пришёл в точку клика.
    private static final int STEP_DELAY = 0;

    // Тиков после поворота до постановки первого якоря новой стороны
    private static final int SIDE_DELAY = 0;

    // Скорость доворота камеры: сколько градусов за тик (и по yaw, и по pitch).
    // 22.5° = 90° за 4 тика (~200 мс) — как живой разворот мышью.
    private static final float TURN_SPEED = 22.5f;

    // Допуск наведения (градусы): меньше — считаем, что смотрим ровно в точку клика
    private static final float ALIGN_EPS = 0.6f;

    // Гасить вертикальное падение, пока шоу идёт (взрывы выбивают землю под ногами,
    // без этого игрок проваливается в кратер и поставка ломается).
    // false -> падаем как обычно.
    private static final boolean HOLD_Y = true;

    // Сколько тиков пробовать поставить блок, прежде чем пропустить сторону
    private static final int MAX_RETRIES = 8;

    // Дальность клика по блоку (4.5 блока в квадрате)
    private static final double REACH_SQ = 4.5 * 4.5;

    // true -> проверять/выдавать сопротивление 255 и насыщение 255
    private static final boolean GIVE_EFFECTS = true;

    // true -> раз в секунду пишет в чат состояние шагов (диагностика)
    private static final boolean DEBUG = true;
    private static int statusTimer = 0;
    private static int alignWait = 0;
    private static BlockHitResult lastHit = null;

    private static boolean running = false;
    private static int side = 0;      // 0..3 (юг, запад, север, восток) — куда ставим
    private static float camYaw = 0.0f;   // текущий угол обзора по горизонтали
    private static float camPitch = 0.0f; // текущий угол обзора по вертикали
    private static Vec3d aimPoint = null; // точка, в которую реально целимся
    private static float aimYaw = 0.0f;   // куда надо довернуть (yaw)
    private static float aimPitch = 0.0f; // куда надо довернуть (pitch)
    private static int step = 0;      // 0 якорь, 1 заряд, 2 светокамень-защита, 3 взрыв, 4 поворот
    private static int timer = 0;     // тиков до следующего события
    private static int retries = 0;
    private static int shieldRetries = 0;
    private static int detonateRetries = 0;

    // Точка старта: от неё считаются все позиции сторон
    private static BlockPos origin = null;
    private static BlockPos anchorPos = null;
    private static BlockPos shieldPos = null;
    private static boolean anchorPlaced = false;

    @Override
    public void onInitializeClient() {
        toggleKey = VersionCompat.registerToggleKey();
        ItemRefill.registerCommand();
        VersionCompat.registerHud();

        // Служебный спам от команд реплениша (Replaced a slot / Gave / effect) в чат не пускаем
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) ->
                !(isAllowedWorld(MinecraftClient.getInstance()) && ItemRefill.isCommandNoise(message)));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Мод живёт ТОЛЬКО в своём мире: в любом другом всё выключено
            if (!isAllowedWorld(client)) {
                if (running) stopSilently();
                ItemRefill.tick(client);
                return;
            }
            while (toggleKey.wasPressed()) {
                toggle(client);
            }
            if (running) {
                tickShow(client);
            }
            // Авто-реплениш расходников: работает только в мире PvP Practice
            ItemRefill.tick(client);
        });
    }

    /** Разрешён ли наш мод в текущем мире (только PVP Prctice). */
    public static boolean isAllowedWorld(MinecraftClient client) {
        return ItemRefill.isTargetWorld(client);
    }

    /** Идёт ли сейчас шоу (для плашки на экране). */
    public static boolean isRunning() {
        return running;
    }

    private static void stopSilently() {
        running = false;
        step = 0;
        timer = 0;
        retries = 0;
        shieldRetries = 0;
        aimPoint = null;
        origin = null;
        anchorPos = null;
        shieldPos = null;
        anchorPlaced = false;
    }

    // Вызывается из ExternalVelocityMixin (Entity.addVelocityInternal):
    // гасим любой внешний прирост скорости (взрыв, толчки, удочка) у нашего игрока,
    // но только пока шоу включено. Выключили — миксин ничего не делает.
    public static boolean shouldBlockExternalVelocity(Entity entity) {
        if (!running) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!isAllowedWorld(mc)) return false;
        return mc.player != null && entity == mc.player;
    }

    // Вызывается из VelocityPacketMixin: пока шоу идёт, выбрасываем пакет
    // скорости про нашего игрока (удар, отдача). Про других — пропускаем.
    public static boolean shouldBlockVelocityPacket(int entityId) {
        if (!running) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!isAllowedWorld(mc)) return false;
        return mc.player != null && mc.player.getId() == entityId;
    }

    // Вызывается из LookLockMixin: пока шоу идёт — камеру крутит только код
    public static boolean shouldLockLook(Entity entity) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return running && isAllowedWorld(mc) && entity == mc.player;
    }

    private static void toggle(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null) return;

        if (!isAllowedWorld(client)) {
            chat(player, "§cШоу работает только в мире PVP Prctice");
            return;
        }

        if (running) {
            running = false;
            step = 0;
            timer = 0;
            retries = 0;
            shieldRetries = 0;
            aimPoint = null;
            origin = null;
            anchorPos = null;
            shieldPos = null;
            anchorPlaced = false;
            chat(player, "§eШоу якорей остановлено");
            return;
        }

        if (!hasItem(player, Items.RESPAWN_ANCHOR)) {
            chat(player, "§cНужен якорь возрождения в хотбаре");
            return;
        }
        if (!hasItem(player, Items.GLOWSTONE)) {
            chat(player, "§cНужен светокамень в хотбаре");
            return;
        }

        running = true;
        side = Math.round(player.getYaw() / 90.0f) & 3;
        camYaw = player.getYaw();   // начинаем поворот откуда смотрим сейчас
        camPitch = player.getPitch();
        aimPoint = null;
        step = 0;                   // первый шаг сам наведётся на цель
        timer = 0;
        retries = 0;
        shieldRetries = 0;
        origin = player.getBlockPos();
        anchorPos = null;
        shieldPos = null;
        anchorPlaced = false;

        if (GIVE_EFFECTS) {
            ensureEffects(player);
        }

        chat(player, "§aШоу якорей запущено");
    }

    // Сопротивление 255 + насыщение 255: только если такого эффекта ещё нет.
    // Эффекты снимать нельзя никогда (никаких effect clear).
    private static void ensureEffects(ClientPlayerEntity player) {
        StatusEffectInstance resistance = player.getStatusEffect(StatusEffects.RESISTANCE);
        if (resistance == null || resistance.getAmplifier() < 254) {
            player.networkHandler.sendChatCommand("effect give @s minecraft:resistance infinite 255 true");
        }
        StatusEffectInstance saturation = player.getStatusEffect(StatusEffects.SATURATION);
        if (saturation == null || saturation.getAmplifier() < 254) {
            player.networkHandler.sendChatCommand("effect give @s minecraft:saturation infinite 255 true");
        }
    }

    private static void tickShow(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || player.networkHandler == null || client.interactionManager == null) {
            running = false;
            return;
        }
        if (client.currentScreen != null) return; // пауза, если открыто меню

        // Реальный взгляд: каждый тик плавно доворачиваем камеру к точке клика.
        // Мышь гасится в LookLockMixin, так что углы задаём только мы.
        rotateTowards(player);

        // Держим высоту: взрывы выбивают землю, без этого игрок уезжает вниз в кратер
        if (HOLD_Y) {
            Vec3d v = player.getVelocity();
            if (v.y < 0) {
                player.setVelocity(v.x, 0.0, v.z);
            }
        }

        if (timer > 0) {
            timer--;
            return;
        }

        lastHit = null;
        doStep(client, player);

        if (DEBUG && ++statusTimer >= 20) {
            statusTimer = 0;
            chat(player, String.format("§8[AS] step=%d side=%d cam=%.1f/%.1f aim=%.1f/%.1f hit=%s anchor=%s shield=%s",
                    step, side, camYaw, camPitch, aimYaw, aimPitch,
                    lastHit == null ? "нет" : "есть", anchorPos, shieldPos));
        }
    }

    private static void doStep(MinecraftClient client, ClientPlayerEntity player) {
        switch (step) {
            case 0 -> {
                // 1) якорь на 2 блока вперёд.
                // Ищем грань, по которой реально достанем и которую реально видно,
                // наводимся в неё и кликаем только когда взгляд уже пришёл в точку.
                if (!selectItem(player, Items.RESPAWN_ANCHOR)) {
                    stop(player, "§cЗакончились якоря — шоу остановлено");
                    return;
                }
                anchorPos = posFor(side, 2);
                shieldPos = posFor(side, 1);

                BlockHitResult hit = findPlaceHit(client, player, anchorPos);
                if (hit == null) {
                    // опору снесло взрывом — сначала ставим подложку под цель
                    BlockHitResult support = findPlaceHit(client, player, anchorPos.down());
                    if (support != null) {
                        if (!aimAt(player, support.getPos())) return;
                        clickBlock(client, player, support);
                        timer = STEP_DELAY;
                        return;
                    }
                    // не встало — пробуем ещё пару тиков, потом пропускаем сторону
                    if (++retries <= MAX_RETRIES) {
                        timer = STEP_DELAY;
                        return;
                    }
                    retries = 0;
                    anchorPlaced = false;
                    step = 4; // всё равно доворачиваем и идём на следующую сторону
                    timer = STEP_DELAY;
                    return;
                }
                if (!aimAt(player, hit.getPos())) return; // ещё доворачиваемся
                clickBlock(client, player, hit);
                anchorPlaced = true;
                step = 1;
                timer = STEP_DELAY;
            }
            case 1 -> {
                // 2) светокамень в руку -> заряд якоря (только если ещё не заряжен)
                if (anchorPos == null || !isAnchor(client, anchorPos)) {
                    // не встал — возвращаемся и пробуем поставить снова
                    if (++retries <= MAX_RETRIES) {
                        step = 0;
                        timer = STEP_DELAY;
                        return;
                    }
                    retries = 0;
                    step = 4;
                    timer = STEP_DELAY;
                    return;
                }
                if (isCharged(client, anchorPos)) {
                    // уже заряжен — второй раз не кликаем, иначе полетят лишние «заряды»
                    retries = 0;
                    step = 2;
                    timer = STEP_DELAY;
                    return;
                }
                if (!selectItem(player, Items.GLOWSTONE)) {
                    stop(player, "§cЗакончился светокамень — шоу остановлено");
                    return;
                }
                BlockHitResult hit = findFaceHit(client, player, anchorPos);
                if (hit == null) {
                    step = 2;
                    timer = STEP_DELAY;
                    return;
                }
                if (!aimAt(player, hit.getPos())) return; // ещё доворачиваемся
                clickBlock(client, player, hit);
                step = 2;
                timer = STEP_DELAY;
            }
            case 2 -> {
                // 3) светокамень-защита на 1 блок вперёд.
                // Ставим и на следующем тике проверяем, что блок реально появился:
                // сервер мог отказать — тогда повторяем, пока не встанет (до MAX_RETRIES).
                if (shieldPos == null) {
                    step = 3;
                    timer = STEP_DELAY;
                    return;
                }
                if (isGlowstone(client, shieldPos)) {
                    shieldRetries = 0;
                    step = 3;
                    timer = STEP_DELAY;
                    return;
                }
                if (!selectItem(player, Items.GLOWSTONE)) {
                    stop(player, "§cЗакончился светокамень — шоу остановлено");
                    return;
                }
                BlockHitResult hit = findPlaceHit(client, player, shieldPos);
                if (hit == null) {
                    if (++shieldRetries > MAX_RETRIES) {
                        shieldRetries = 0;
                        step = 3;
                    }
                    timer = STEP_DELAY;
                    return;
                }
                if (!aimAt(player, hit.getPos())) return; // ещё доворачиваемся
                clickBlock(client, player, hit);
                if (++shieldRetries > MAX_RETRIES * 2) {
                    shieldRetries = 0;
                    step = 3;
                }
                timer = STEP_DELAY;
            }
            case 3 -> {
                // 4) слот без светокамня -> взрыв якоря (отдельным тиком).
                // После клика проверяем, что якорь реально рванул: если он всё ещё
                // заряжен — повторяем, иначе он останется стоять и получит лишние заряды.
                if (anchorPos == null || !isCharged(client, anchorPos)) {
                    detonateRetries = 0;
                    step = 4;
                    timer = STEP_DELAY;
                    return;
                }
                if (detonateRetries >= MAX_RETRIES) {
                    detonateRetries = 0;
                    chat(player, "§cЯкорь не взорвался — иду на следующую сторону");
                    step = 4;
                    timer = STEP_DELAY;
                    return;
                }
                selectDetonateSlot(player);
                if (player.getMainHandStack().getItem() == Items.GLOWSTONE) {
                    // в руке светокамень — такой клик только зарядит якорь ещё раз
                    detonateRetries = 0;
                    chat(player, "§cНет слота без светокамня — взрыв пропущен");
                    step = 4;
                    timer = STEP_DELAY;
                    return;
                }
                BlockHitResult hit = findFaceHit(client, player, anchorPos);
                if (hit == null) {
                    detonateRetries = 0;
                    step = 4;
                    timer = STEP_DELAY;
                    return;
                }
                if (!aimAt(player, hit.getPos())) return; // ещё доворачиваемся
                clickBlock(client, player, hit);
                detonateRetries++;
                timer = STEP_DELAY;
            }
            case 4 -> {
                // 5) следующая сторона: цели сбрасываем, камеру доведём на шаге 5
                side = (side + 1) & 3;
                anchorPos = null;
                shieldPos = null;
                anchorPlaced = false;
                retries = 0;
                shieldRetries = 0;
                detonateRetries = 0;
                step = 5;
                timer = SIDE_DELAY;
            }
            case 5 -> {
                // доворачиваемся туда, где будет следующий якорь, и только потом
                // переходим к постановке — взгляд всегда реально в цель
                BlockPos next = posFor(side, 2);
                BlockHitResult look = findPlaceHit(client, player, next);
                Vec3d point = look != null ? look.getPos() : Vec3d.ofCenter(next);
                if (!aimAt(player, point)) return; // ещё доворачиваемся
                step = 0;
                timer = SIDE_DELAY;
            }
            default -> step = 0;
        }
    }

    private static void stop(ClientPlayerEntity player, String message) {
        running = false;
        step = 0;
        timer = 0;
        retries = 0;
        shieldRetries = 0;
        aimPoint = null;
        origin = null;
        anchorPos = null;
        shieldPos = null;
        anchorPlaced = false;
        chat(player, message);
    }

    private static void chat(ClientPlayerEntity player, String message) {
        player.sendMessage(Text.literal(message), false);
    }

    private static boolean hasItem(ClientPlayerEntity player, Item item) {
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).getItem() == item) return true;
        }
        return false;
    }

    // Позиция в dist блоках впереди по стороне side — от точки старта, не от текущих ног
    private static BlockPos posFor(int side, int dist) {
        if (origin == null) return BlockPos.ORIGIN;
        double yaw = Math.toRadians(side * 90.0);
        int dx = (int) Math.round(-Math.sin(yaw)) * dist;
        int dz = (int) Math.round(Math.cos(yaw)) * dist;
        return origin.add(dx, 0, dz);
    }

    // Стоит ли в указанной клетке светокамень (проверка, что щит реально встал)
    private static boolean isGlowstone(MinecraftClient client, BlockPos pos) {
        if (client.world == null || pos == null) return false;
        return client.world.getBlockState(pos).isOf(net.minecraft.block.Blocks.GLOWSTONE);
    }

    // Заряжен ли якорь (CHARGES > 0) — чтобы не кликать по нему второй раз
    private static boolean isCharged(MinecraftClient client, BlockPos pos) {
        if (client.world == null || pos == null) return false;
        BlockState state = client.world.getBlockState(pos);
        if (!(state.getBlock() instanceof net.minecraft.block.RespawnAnchorBlock)) return false;
        return state.get(net.minecraft.block.RespawnAnchorBlock.CHARGES) > 0;
    }

    // Стоит ли в указанной клетке якорь возрождения
    private static boolean isAnchor(MinecraftClient client, BlockPos pos) {
        if (client.world == null || pos == null) return false;
        return client.world.getBlockState(pos).getBlock() instanceof net.minecraft.block.RespawnAnchorBlock;
    }

    // Наводимся на точку и говорим, смотрим ли уже ровно туда.
    // Клик идёт только когда взгляд реально пришёл в цель.
    private static boolean aimAt(ClientPlayerEntity player, Vec3d point) {
        aimPoint = point;
        rotateTowards(player);
        if (isAligned()) {
            alignWait = 0;
            return true;
        }
        // камера почему-то не доехала за 8 тиков — ставим угол напрямую,
        // чтобы шоу не вставало насмерть
        if (++alignWait > 8) {
            alignWait = 0;
            camYaw = aimYaw;
            camPitch = aimPitch;
            applyLook(player, true);
            return isAligned();
        }
        return false;
    }

    // Плавный доворот камеры к aimPoint — и по горизонтали, и по вертикали
    private static void rotateTowards(ClientPlayerEntity player) {
        if (aimPoint == null) {
            applyLook(player, false);
            return;
        }
        Vec3d eye = player.getEyePos();
        double dx = aimPoint.x - eye.x;
        double dy = aimPoint.y - eye.y;
        double dz = aimPoint.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        aimYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        aimPitch = MathHelper.clamp((float) Math.toDegrees(-Math.atan2(dy, horiz)), -90.0f, 90.0f);

        float dyaw = MathHelper.wrapDegrees(aimYaw - camYaw);
        float dpitch = aimPitch - camPitch;
        float stepYaw = Math.min(Math.abs(dyaw), TURN_SPEED);
        float stepPitch = Math.min(Math.abs(dpitch), TURN_SPEED);
        float newYaw = MathHelper.wrapDegrees(camYaw + Math.copySign(stepYaw, dyaw));
        float newPitch = MathHelper.clamp(camPitch + Math.copySign(stepPitch, dpitch), -90.0f, 90.0f);
        boolean moved = newYaw != camYaw || newPitch != camPitch;
        camYaw = newYaw;
        camPitch = newPitch;
        applyLook(player, moved);
    }

    // Ставим углы игроку и сразу отправляем поворот серверу: иначе он узнает о нём
    // только следующим тиком, и клик уйдёт со старым взглядом.
    private static void applyLook(ClientPlayerEntity player, boolean sendPacket) {
        player.setYaw(camYaw);
        player.setPitch(camPitch);
        if (sendPacket && player.networkHandler != null) {
            player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                    camYaw, camPitch, player.isOnGround(), player.horizontalCollision));
        }
    }

    // Смотрим ли уже ровно в точку клика
    private static boolean isAligned() {
        return aimPoint != null
                && Math.abs(MathHelper.wrapDegrees(aimYaw - camYaw)) <= ALIGN_EPS
                && Math.abs(aimPitch - camPitch) <= ALIGN_EPS;
    }

    // Грань, по которой реально можно поставить блок в target (и которую видно из глаз)
    private static BlockHitResult findPlaceHit(MinecraftClient client, ClientPlayerEntity player, BlockPos target) {
        if (client.world == null || target == null) return null;
        if (!client.world.getBlockState(target).isReplaceable()) return null; // там уже стоит блок

        // Сначала ищем грань, которую реально видно; если такой нет — берём просто ближайшую
        BlockHitResult best = pickPlaceFace(client, player, target, true);
        if (best == null) best = pickPlaceFace(client, player, target, false);
        if (best != null) lastHit = best;
        return best;
    }

    private static BlockHitResult pickPlaceFace(MinecraftClient client, ClientPlayerEntity player, BlockPos target, boolean requireVisible) {
        Vec3d eye = player.getEyePos();
        Direction best = null;
        Vec3d bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (Direction face : Direction.values()) {
            BlockPos neighbor = target.offset(face);
            // по якорям не кликаем никогда: иначе вместо блока в руке
            // улетает ещё один «заряд» и якорь заряжается повторно
            if (anchorPos != null && neighbor.equals(anchorPos)) continue;
            BlockState ns = client.world.getBlockState(neighbor);
            if (ns.getBlock() instanceof net.minecraft.block.RespawnAnchorBlock) continue;
            if (ns.isAir() || ns.isReplaceable()) continue; // опора должна быть твёрдой

            Direction clickFace = face.getOpposite();
            Vec3d hit = Vec3d.ofCenter(neighbor).add(Vec3d.of(clickFace.getVector()).multiply(0.5));
            double d = eye.squaredDistanceTo(hit);
            if (d > REACH_SQ) continue;
            if (requireVisible && !canSee(client, player, hit, neighbor, clickFace)) continue;
            if (d < bestDist) {
                bestDist = d;
                best = face;
                bestHit = hit;
            }
        }

        if (best == null) return null;
        return new BlockHitResult(bestHit, best.getOpposite(), target.offset(best), false);
    }

    // Видимая грань самого блока (заряд/детонация якоря) — ближайшая к глазам
    private static BlockHitResult findFaceHit(MinecraftClient client, ClientPlayerEntity player, BlockPos pos) {
        if (client.world == null || pos == null) return null;

        BlockHitResult best = pickBlockFace(client, player, pos, true);
        if (best == null) best = pickBlockFace(client, player, pos, false);
        if (best != null) lastHit = best;
        return best;
    }

    private static BlockHitResult pickBlockFace(MinecraftClient client, ClientPlayerEntity player, BlockPos pos, boolean requireVisible) {
        Vec3d eye = player.getEyePos();
        Direction best = null;
        Vec3d bestHit = null;
        double bestDist = Double.MAX_VALUE;

        for (Direction face : Direction.values()) {
            Vec3d hit = Vec3d.ofCenter(pos).add(Vec3d.of(face.getVector()).multiply(0.5));
            double d = eye.squaredDistanceTo(hit);
            if (d > REACH_SQ) continue;
            if (requireVisible && !canSee(client, player, hit, pos, face)) continue;
            if (d < bestDist) {
                bestDist = d;
                best = face;
                bestHit = hit;
            }
        }

        if (best == null) return null;
        return new BlockHitResult(bestHit, best, pos, false);
    }

    // Реально ли попадём в эту грань: пускаем луч из глаз в точку клика
    private static boolean canSee(MinecraftClient client, ClientPlayerEntity player, Vec3d hit, BlockPos block, Direction face) {
        if (client.world == null) return false;
        BlockHitResult res = client.world.raycast(new RaycastContext(player.getEyePos(), hit,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, player));
        return res.getType() == HitResult.Type.BLOCK
                && res.getBlockPos().equals(block)
                && res.getSide() == face;
    }

    private static void clickBlock(MinecraftClient client, ClientPlayerEntity player, BlockHitResult hit) {
        if (client.interactionManager == null || hit == null) return;
        client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
        player.swingHand(Hand.MAIN_HAND);
    }

    private static boolean selectItem(ClientPlayerEntity player, Item item) {
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getStack(i);
            if (!stack.isEmpty() && stack.getItem() == item) {
                VersionCompat.setSelectedSlot(player, i);
                return true;
            }
        }
        return false;
    }

    // Слот для детонации: пустой -> не светокамень и не якорь -> любой не светокамень
    private static void selectDetonateSlot(ClientPlayerEntity player) {
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isEmpty()) {
                VersionCompat.setSelectedSlot(player, i);
                return;
            }
        }
        for (int i = 0; i < 9; i++) {
            Item it = inv.getStack(i).getItem();
            if (it != Items.GLOWSTONE && it != Items.RESPAWN_ANCHOR) {
                VersionCompat.setSelectedSlot(player, i);
                return;
            }
        }
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).getItem() != Items.GLOWSTONE) {
                VersionCompat.setSelectedSlot(player, i);
                return;
            }
        }
    }
}

