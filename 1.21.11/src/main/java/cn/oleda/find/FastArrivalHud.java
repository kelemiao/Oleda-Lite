package cn.oleda.find;

import cn.oleda.find.cinematic.CineMath;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import org.lwjgl.glfw.GLFW;
import java.util.Locale;

public final class FastArrivalHud {
    private static float displayed;
    private static boolean previousMouseDown;
    /**
     * 巡航条的平滑跟随(渲染帧率,按 wall-clock):解决 20Hz 台阶/Qt 量化顿挫感。
     * 目标是真实进度,非线性只留在条的移动里(见 {@link cn.oleda.find.cinematic.SmoothFollow};
     * 2026-12-13 用户口径,以前是把缓动曲线套在进度数值上)。
     */
    private static final cn.oleda.find.cinematic.SmoothFollow SILKY_BAR =
            new cn.oleda.find.cinematic.SmoothFollow(cn.oleda.find.cinematic.SmoothFollow.DEFAULT_RATE);
    private static long silkyBarNs;

    /** 新航班开始时重置平滑条,防上一班满格滑回零。 */
    public static void resetSilky() {
        SILKY_BAR.reset();
        silkyBarNs = 0;
        silkyCeil = -1;
    }

    /**
     * 本趟进度条已经展示到的最大值（-1=本趟还没画过）。
     *
     * <p>用户口径 2026-09-26「进度条出现倒退走」：显示的进度是 {@code 1 - 剩余/起点距离}，
     * 而**起点距离在飞行中会被抬高**（落点航段选定、绕行导致剩余暂时变大时，
     * LocalFlightManager 会把起点跟着抬起来，免得进度被钳在 0）—— 那一刻进度就会往回缩。
     * 内部量（{@code flightProgress()}）保持诚实，显示层直接夹成单调不减。
     */
    private static double silkyCeil = -1;

    /**
     * 遮罩分层系数(由 TakeoffMask 每帧写入):文字慢显 0..1,到达后只留 loading。
     * 默认 1/false,即遮罩外行为不变。
     */
    public static float maskTextFade = 1f;
    public static boolean maskLoadingOnly = false;

    /** 带透明度的颜色(遮罩慢显/渐隐用)。 */
    private static int withAlpha(int rgb, float fade) {
        int a = Math.max(0, Math.min(255, (int) (255f * Math.max(0f, Math.min(1f, fade)))));
        return (a << 24) | (rgb & 0xFFFFFF);
    }
    /** 模式标签 4s 显示截止时刻（快速到达激活瞬间开始计时）。 */
    private static long modeShownUntil;
    private static boolean wasActive;
    private static final long MODE_LABEL_DURATION_MS = 4000L;
    private static final long TIPS_ROTATION_MS = 6000L; // Tips 轮换 6s/条
    private static final long TIPS_CROSSFADE_MS = 400L;
    private static String displayedFullscreenTip;
    private static String outgoingFullscreenTip;
    private static long fullscreenTipChangedAt;
    private static final long TIPS_FLOW_MS = 4200L;
    /** 莫奈配色:睡莲青 / 莫奈紫 / 日出金 / 玫瑰粉 / 奶油白。 */
    private static final int BAR_FROM = 0xFF8FB0AB;     // 睡莲青
    private static final int BAR_TO = 0xFFA78BBF;       // 莫奈紫
    private static final int BAR_BACKDROP = 0x4D4A4458; // 雾紫半透明底
    private static final int BOT_BAR_FROM = 0xFFE4E4E4;
    private static final int BOT_BAR_TO = 0xFF929292;
    private static final int BOT_BAR_BACKDROP = 0x663A3A3A;
    private static final int TIPS_FROM = 0xFFE8B4B8;    // 玫瑰粉
    private static final int TIPS_TO = 0xFF9D8BBC;      // 莫奈紫
    private static final int BTN_ACCEPT = 0xFF86A697;   // 睡莲青
    private static final int BTN_REJECT = 0xFFC08E8E;   // 玫瑰灰
    private static final int BTN_TEXT = 0xFFF6F1E7;
    private static final int RIPTIDE_PANEL_BG = 0x66343434;
    private static final int RIPTIDE_BAR_BG = 0x66585858;
    private static final int RIPTIDE_BAR_FROM = 0xFFF2F2F2;
    private static final int RIPTIDE_TEXT_MAIN = 0xFFF4F4F4;
    private static final int RIPTIDE_TEXT_DIM = 0xFFBDBDBD;
    /** 全屏底部进度(黑白):遮罩内条带+全宽进度条+左右文字。 */
    private static final int FS_BAR_BG = 0xFF232323;
    private static final int FS_FILL_FROM = 0xFFE8E8E8;
    private static final int FS_FILL_TO = 0xFF9A9A9A;
    private static final int FS_TXT_MAIN = 0xFFFFFFFF;
    private static final int FS_TXT_DIM = 0xFFBDBDBD;
    /** Loading 盒背景进度条(用户口径 2026-12-20:「整个 loading 动画的背景当进度条本体,40% 不透明的白色在内部进行进度显示,
     *  图层在动画下方」):整块盒底是进度条本体,40% 不透明的白从左往右填,画在扫光和文字的下面。
     *  主人说的「40% 不透明度」按不透明度 40% 画;底槽沿用 1.13.135 的 10%,免得在黑底上太抢眼。 */
    private static final float LOADING_BOX_FILL_OPACITY = 0.40f;
    private static final float LOADING_BOX_TRACK_OPACITY = 0.10f;
    private static final Identifier PROGRESS_STRIP = Identifier.fromNamespaceAndPath(
            "oleda", "textures/gui/progress_strip.png");
    private FastArrivalHud() { }
    public static void register() { HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("oleda", "fast_arrival"), (graphics, tickDelta) -> render(graphics)); }
    public static void tick(Minecraft mc) {
        boolean active = isActive();
        if (active && !wasActive) {
            modeShownUntil = System.currentTimeMillis() + MODE_LABEL_DURATION_MS;
        }
        wasActive = active;
        long window = windowHandle(mc);
        if (window == 0L) return;
        boolean down = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        // 仅在无 GUI 打开时响应点击:此前打开箱子/聊天等界面时点击按钮坐标区域
        // 也会触发 接受/拒绝,造成误同意/误拒绝。
        if (down && !previousMouseDown && mc.screen == null && FastArrivalClient.awaitingConfirmation()) {
            double sx = mc.getWindow().getGuiScaledWidth() / (double) mc.getWindow().getScreenWidth();
            double sy = mc.getWindow().getGuiScaledHeight() / (double) mc.getWindow().getScreenHeight();
            int mx = (int) (mc.mouseHandler.xpos() * sx), my = (int) (mc.mouseHandler.ypos() * sy);
            int x = mc.getWindow().getGuiScaledWidth() - 335, y = mc.getWindow().getGuiScaledHeight() - 49;
            if (my >= y + 51 && my <= y + 67) {
                if (mx >= x && mx <= x + 92) decide(mc, "accept");
                else if (mx >= x + 98 && mx <= x + 150) decide(mc, "reject");
            }
        }
        previousMouseDown = down;
    }
    private static void decide(Minecraft mc, String decision) {
        if (mc.player != null) mc.player.connection.sendCommand(decision.equals("accept") ? "tpaccept" : "tpdeny");
        FastArrivalClient.decide(decision);
    }
    private static long windowHandle(Minecraft mc) { return GLFW.glfwGetCurrentContext(); }
    private static boolean isActive() {
        String status = FastArrivalClient.currentStatus();
        return !status.isBlank() && !status.equals("accepted") && !status.equals("rejected")
                && !status.equals("failed") && !status.equals("expired");
    }
    private static void render(GuiGraphics graphics) {
        Minecraft mc = Minecraft.getInstance();
        FindConfig config = OledaFind.config();
        // 定格捕捉窗口中跳过自家 HUD,防烤进照片
        if (cn.oleda.find.localflight.TakeoffMask.isCapturing()) return;
        if (cn.oleda.find.localflight.RiptideFireworkController.hudVisible(mc)
                && !cn.oleda.find.localflight.LocalFlightManager.isRunning()) {
            renderRiptideFireworkHud(graphics, mc);
            return;
        }
        // 本地飞行(beta)状态行最优先:运行中时独立渲染,不依赖 bot 服务总开关与 API 订单状态
        if (cn.oleda.find.localflight.LocalFlightManager.isRunning()) {
            // 遮罩可见时一切由遮罩画(含进度/loading),这里跳过(防重叠、防烤进照片)
            if (cn.oleda.find.localflight.TakeoffMask.isVisible()) return;
            // 收尾态:遮罩已淡出关屏、但飞行状态还没复位的那 1~2 拍,这里绝不能补画一次。
            // 遮罩关屏时会 clearHudOverrides 把 maskTextFade 复位成 1,于是底栏会以**满亮度**
            // 闪一下——用户报的"进度条又闪一下"就是它。收尾交给遮罩,本层不插手。
            var lfState = cn.oleda.find.localflight.LocalFlightManager.state();
            // CINE_ARRIVAL 必须一起排除:遮罩是在揭示满 3200ms 时关屏的,而导演要到 3550ms
            // 才 DONE —— 中间那约 350ms 状态仍是 CINE_ARRIVAL,漏掉它的话遮罩已经消失、
            // 这层却顶上满亮度补画一次底栏 + loading 扫光(用户报的"黑幕没了 loading 还在动")。
            if (lfState == cn.oleda.find.localflight.LocalFlightManager.State.CINE_ARRIVAL
                    || lfState == cn.oleda.find.localflight.LocalFlightManager.State.CINE_OUT
                    || lfState == cn.oleda.find.localflight.LocalFlightManager.State.ARRIVED) {
                return;
            }
            renderLocalFlight(graphics, mc);
            return;
        }
        if (config == null || !config.fastArrivalEnabled) return;
        String status = FastArrivalClient.currentStatus();
        boolean active = isActive();
        if (!active) return;
        displayed += (FastArrivalClient.currentProgress() - displayed) * 0.18f;
        int x = mc.getWindow().getGuiScaledWidth() - 335, width = 330, y = mc.getWindow().getGuiScaledHeight() - 49;
        int barWidth = 200;
        int fill = Math.max(0, Math.min(barWidth, (int) (barWidth * displayed)));
        String phase = FastArrivalPhase.label(FastArrivalClient.currentPhase(), status);
        String activity = FastArrivalPhase.activityLabel(FastArrivalClient.currentActivity());
        String bot = FastArrivalClient.currentBotId().isBlank() ? "--" : FastArrivalClient.currentBotId();
        // 第一排：动作 + 由哪个 bot 前往
        String actionText = activity.isBlank() ? (phase.isBlank() ? "--" : phase) : activity;
        int queuePos = FastArrivalClient.currentQueuePosition();
        boolean queuedShown = "queued".equals(status) && queuePos > 0;
        if (queuedShown) actionText = "排队第" + queuePos + "位等bot空闲";
        String statusText = queuedShown
                ? "动作: " + actionText
                : "动作: " + actionText + " 由Bot" + bot + "前往";
        String metricsText = String.format(Locale.ROOT, "%.0f%% 剩余 %.0fm 预计 %s 速度 %.0fm/s", displayed * 100.0f, FastArrivalClient.currentRemainingDistance(), formatEta(FastArrivalClient.currentEtaSeconds()), FastArrivalClient.currentSpeed());
        // 字小一点：仅文字做 0.8 缩放；进度条/按钮保持原大小。
        float scale = 0.8f;
        graphics.pose().pushMatrix();
        graphics.pose().scale(scale, scale);
        int sx = (int) (x / scale);
        int sy = (int) ((y + 24) / scale); // 文字部分整体再下移 10px
        int sWidth = (int) (width / scale);
        int barX = x + width - barWidth;
        int bottomY = sy + (int) (9 / scale);
        // 第一排：状态右对齐
        cn.oleda.find.HudText.draw(graphics, mc.font, statusText,
                sx + sWidth - cn.oleda.find.HudText.width(mc.font, statusText), sy, 0xFFF0F0F0, true);
        // 最后一排：进度左对齐到进度条左端，右侧先[模式]标签 4 秒、之后轮播 tips
        int metricsX = (int) (barX / scale);
        cn.oleda.find.HudText.draw(graphics, mc.font, metricsText, metricsX, bottomY, 0xFFBDBDBD, true);
        long now = System.currentTimeMillis();
        boolean modeShown = now < modeShownUntil;
        String rightText = modeShown
                ? "[" + currentModeLabel() + "模式]"
                : currentTip(config, now);
        int rightX = sx + sWidth - cn.oleda.find.HudText.width(mc.font, rightText);
        cn.oleda.find.HudText.draw(graphics, mc.font, rightText, rightX, bottomY,
                modeShown ? 0xFFE0E0E0 : 0xFFBDBDBD, true);
        graphics.pose().popMatrix();
        // 进度条:雾紫底 + 睡莲青→莫奈紫渐变填充(按整条位置取色,填充增长时渐变稳定)
        graphics.fill(barX, y + 42, barX + barWidth, y + 46, BOT_BAR_BACKDROP);
        int segments = 12;
        for (int i = 0; i < segments; i++) {
            int segStart = barX + barWidth * i / segments;
            int segEnd = Math.min(barX + fill, barX + barWidth * (i + 1) / segments);
            if (segEnd <= segStart) continue;
            graphics.fill(segStart, y + 42, segEnd, y + 46,
                    lerpColor(BOT_BAR_FROM, BOT_BAR_TO, (float) (i + 1) / segments));
        }
        if (FastArrivalClient.awaitingConfirmation()) {
            graphics.fill(x, y + 51, x + 92, y + 67, BTN_ACCEPT); graphics.fill(x + 98, y + 51, x + 150, y + 67, BTN_REJECT);
            cn.oleda.find.HudText.draw(graphics, mc.font, "接受传送", x + 16, y + 56, BTN_TEXT, true);
            cn.oleda.find.HudText.draw(graphics, mc.font, "拒绝", x + 113, y + 56, BTN_TEXT, true);
        }
    }

    private static void renderRiptideFireworkHud(
            GuiGraphics graphics, Minecraft mc) {
        var state = cn.oleda.find.localflight.RiptideFireworkController.hudState(mc);
        String status = cn.oleda.find.localflight.RiptideFireworkHudText.status(
                state.autoAssist(), state.ready(), state.charging(), state.clickIntervalMs());
        String metrics = cn.oleda.find.localflight.RiptideFireworkHudText.metrics(
                state.speedMps(), state.peakMps());

        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        float scale = 0.8f;
        int panelWidth = 260;
        int panelHeight = 28;
        int x = sw - 12 - panelWidth;
        int y = sh - 12 - panelHeight;
        graphics.fill(x, y, x + panelWidth, y + panelHeight, RIPTIDE_PANEL_BG);
        graphics.fill(x, y + panelHeight - 2, x + panelWidth, y + panelHeight,
                RIPTIDE_BAR_BG);
        float barFraction = state.ready() ? 1f : state.charging() ? .55f : 0f;
        graphics.fill(x, y + panelHeight - 2,
                x + Math.max(0, Math.min(panelWidth, Math.round(panelWidth * barFraction))),
                y + panelHeight, RIPTIDE_BAR_FROM);
        graphics.pose().pushMatrix();
        graphics.pose().scale(scale, scale);
        int sx = (int) (x / scale);
        int sy = (int) (y / scale);
        cn.oleda.find.HudText.draw(
                graphics, mc.font, "激流烟花", sx + 7, sy + 5, RIPTIDE_TEXT_MAIN, true);
        cn.oleda.find.HudText.draw(
                graphics, mc.font, metrics,
                (int) ((x + panelWidth - 7) / scale)
                        - cn.oleda.find.HudText.width(mc.font, metrics),
                sy + 5, RIPTIDE_TEXT_DIM, true);
        cn.oleda.find.HudText.draw(
                graphics, mc.font, status, sx + 7, sy + 18,
                state.autoAssist() ? RIPTIDE_BAR_FROM : RIPTIDE_TEXT_DIM, true);
        graphics.pose().popMatrix();
    }

    /** 本地飞行 HUD(巡航与黑遮罩同款:全屏底部通栏,不再用右上小面板)。 */
    private static void renderLocalFlight(GuiGraphics graphics, Minecraft mc) {
        drawFullscreenProgress(graphics, mc,
                mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
    }

    /**
     * 逐帧实时进度(〇.9.30):渲染时按玩家实时位置重算,不吃 20Hz tick 节流;
     * 数字仍用 tick 真值(诚实)。
     *
     * <p>这就是进度条的目标值 —— <b>真实进度,不套缓动曲线</b>(2026-12-13 用户口径:套上
     * 慢-快-慢的曲线后,匀速飞行时条前半段慢、中段快、末段又慢;非线性只留在条追随目标的
     * 移动里,见 {@link #silkyBarProgress})。全局本地飞行进度条统一走这里
     * (全屏通栏 + 右上小面板)。
     */
    private static double frameLiveProgress(Minecraft mc) {
        try {
            double start = cn.oleda.find.localflight.LocalFlightManager.flightStartDistM();
            var target = cn.oleda.find.localflight.LocalFlightManager.target();
            if (mc == null || mc.player == null || target == null || start <= 0) {
                return Math.max(0, Math.min(1, cn.oleda.find.localflight.LocalFlightManager.flightProgress()));
            }
            double dx = target.getX() + 0.5 - mc.player.getX();
            double dz = target.getZ() + 0.5 - mc.player.getZ();
            double raw = 1 - Math.sqrt(dx * dx + dz * dz) / start;
            return CineMath.clamp01((float) raw);
        } catch (RuntimeException e) {
            return Math.max(0, Math.min(1, cn.oleda.find.localflight.LocalFlightManager.flightProgress()));
        }
    }

    /**
     * 无极丝滑条(渲染帧率):真实进度(逐帧重算)经 wall-clock 平滑跟随,
     * 长途下 1px 台阶被摊成连续滑动;数字仍用 tick 真值,不弄虚作假。
     */
    private static double silkyBarProgress(Minecraft mc) {
        double target = frameLiveProgress(mc);
        // 单调夹紧:显示过的最大值只增不减(见 silkyCeil 的说明)。
        if (silkyCeil < 0 || target > silkyCeil) silkyCeil = target;
        else target = silkyCeil;
        long nowNs = System.nanoTime();
        double dt = silkyBarNs == 0 ? 0 : (nowNs - silkyBarNs) / 1_000_000_000.0;
        silkyBarNs = nowNs;
        return SILKY_BAR.update(target, dt);
    }

    /**
     * 本地飞行完整面板(黑遮罩复用):状态行 + 指标行 + 进度条 + tips。
     * 布局/配色与右下角 bot 面板同款,锚点(x,y)为面板左上角。
     */
    public static void drawLocalFlightPanel(GuiGraphics graphics, Minecraft mc, int x, int y) {
        int width = 330, barWidth = 200;
        String phase = localizePhase(cn.oleda.find.localflight.LocalFlightManager.statusLine());
        String statusText = "动作: " + (phase.isBlank() ? "--" : phase);
        double progress = cn.oleda.find.localflight.LocalFlightManager.flightProgress();
        double remaining = cn.oleda.find.localflight.LocalFlightManager.flightRemainingM();
        double speed = cn.oleda.find.localflight.LocalFlightManager.flightSpeedMps();
        // 预计时间用 LocalFlightManager 的口径(步行段按步行速度算,见 flightEtaSeconds)
        double etaSeconds = cn.oleda.find.localflight.LocalFlightManager.flightEtaSeconds();
        String metricsText = String.format(Locale.ROOT, "%.0f%% 剩余 %.0fm 预计 %s 速度 %.0fm/s",
                progress * 100.0, Math.max(0, remaining),
                etaSeconds > 0 ? formatEta(etaSeconds) : "计算中", speed);
        float scale = 0.8f;
        graphics.pose().pushMatrix();
        graphics.pose().scale(scale, scale);
        int sx = (int) (x / scale), sy = (int) ((y + 10) / scale);
        int sWidth = (int) (width / scale);
        // 第一排:状态右对齐(同右下角面板)
        cn.oleda.find.HudText.draw(graphics, mc.font, statusText,
                sx + sWidth - cn.oleda.find.HudText.width(mc.font, statusText), sy, 0xFFF0F0F0, true);
        // 第二排:指标 + tips(渐变流动)
        int bottomY = sy + (int) (16 / scale);
        int metricsX = (int) ((x + width - barWidth) / scale);
        cn.oleda.find.HudText.draw(graphics, mc.font, metricsText, metricsX, bottomY, 0xFFBDBDBD, true);
        String tip = currentTip(OledaFind.config(), System.currentTimeMillis());
        int rightX = sx + sWidth - cn.oleda.find.HudText.width(mc.font, tip);
        try {
            drawGradientFlow(graphics, mc.font, tip, rightX, bottomY, System.currentTimeMillis());
        } catch (RuntimeException ignored) {
            cn.oleda.find.HudText.draw(graphics, mc.font, tip, rightX, bottomY, 0xFFBDBDBD, true);
        }
        graphics.pose().popMatrix();
        // 进度条:雾紫底 + 睡莲青→莫奈紫渐变(同右下角);填充用无极丝滑进度(全局统一)
        int barX = x + width - barWidth;
        graphics.fill(barX, y + 36, barX + barWidth, y + 40, BAR_BACKDROP);
        double barProgress = silkyBarProgress(mc);
        int fill = Math.max(0, Math.min(barWidth, (int) Math.round(barWidth * barProgress)));
        int segments = 48;
        for (int i = 0; i < segments; i++) {
            int segStart = barX + barWidth * i / segments;
            int segEnd = Math.min(barX + fill, barX + barWidth * (i + 1) / segments);
            if (segEnd <= segStart) continue;
            graphics.fill(segStart, y + 36, segEnd, y + 40, lerpColor(BAR_FROM, BAR_TO, (float) (i + 1) / segments));
        }
    }

    /**
     * 全屏底部进度(遮罩内用):底部条带 + 全宽 6px 进度条 + 文字行(左 tips / 右指标),无动作行。
     * 原生尺寸绘制(文字不缩放),sw/sh 为当前 Gui 缩放宽高。
     */
    public static void drawFullscreenProgress(GuiGraphics graphics, Minecraft mc, int sw, int sh) {
        drawFullscreenProgress(graphics, mc, sw, sh, false);
    }

    /**
     * 全屏底部进度(遮罩内用):底部条带 + 全宽 6px 进度条 + 文字行(左 tips / 右指标),无动作行。
     * 原生尺寸绘制(文字不缩放),sw/sh 为当前 Gui 缩放宽高。
     * barHidden=true 时只画 Loading 扫光盒(到达压黑段:黑幕已全不透明,亮进度条横在全黑上很难看)。
     */
    public static void drawFullscreenProgress(GuiGraphics graphics, Minecraft mc, int sw, int sh, boolean barHidden) {
        drawFullscreenProgress(graphics, mc, sw, sh, barHidden, maskTextFade, false, 0f);
    }

    /** Draws the same progress treatment for the onboarding preview, without flight-state data. */
    public static void drawPreview(GuiGraphics graphics, int width, int height, float progress) {
        drawFullscreenProgress(graphics, Minecraft.getInstance(), width, height, false, 1f, true, progress);
    }

    private static void drawFullscreenProgress(GuiGraphics graphics, Minecraft mc, int sw, int sh,
                                               boolean barHidden, float fade, boolean preview, float progressOverride) {
        if (mc == null || sw <= 0 || sh <= 0) return;
        double progress = preview ? (Float.isFinite(progressOverride) ? Math.max(0, Math.min(1, progressOverride)) : 0)
                : Math.max(0, Math.min(1, cn.oleda.find.localflight.LocalFlightManager.flightProgress()));
        double remaining = preview ? 1680
                : Math.max(0, cn.oleda.find.localflight.LocalFlightManager.flightRemainingM());
        double speed = preview ? 42 : cn.oleda.find.localflight.LocalFlightManager.flightSpeedMps();
        // 1) 底部条带:960x92 纹理按 sw/960 等比缩放到全宽,贴底(背景层,不动)
        float s = sw / 960.0f;
        int stripH = Math.max(8, Math.round(92 * sw / 960.0f));
        int barH = 6, barY = sh - barH;
        if (!barHidden) {
            graphics.pose().pushMatrix();
            graphics.pose().scale(s, s);
            graphics.blit(RenderPipelines.GUI_TEXTURED, PROGRESS_STRIP,
                    0, Math.round((sh - stripH) / s), 0, 0, 960, 92, 960, 92, withAlpha(0xFFFFFF, fade));
            graphics.pose().popMatrix();
            // 2) 全宽进度条:6px 贴底不动,黑底 + 白→灰 48 段填充(填充用无极丝滑进度)
            graphics.fill(0, barY, sw, sh, withAlpha(FS_BAR_BG, fade));
            double barProgress = preview ? progress : silkyBarProgress(mc);
            int fill = Math.max(0, Math.min(sw, (int) Math.round(sw * barProgress)));
            int segments = 48;
            for (int i = 0; i < segments; i++) {
                int segStart = sw * i / segments;
                int segEnd = Math.min(fill, sw * (i + 1) / segments);
                if (segEnd <= segStart) continue;
                graphics.fill(segStart, barY, segEnd, sh,
                        withAlpha(lerpColor(FS_FILL_FROM, FS_FILL_TO, (float) (i + 1) / segments), fade));
            }
        }
        // 3) 文字行收紧(〇.9.30):基线贴进度条上方,Loading 盒叠在文字行上,三者成簇;
        // 间距微调:文字行距进度条 15px,Loading 盒距文字行 11px(截图验收:太贴就再加)
        // 到达后组件渐隐只留 loading;锁定段文字按遮罩慢显系数渐显。
        long now = System.currentTimeMillis();
        int baseline = barY - 15;
        if (preview || !maskLoadingOnly) {
            FindConfig cfg = OledaFind.config();
            String tip = cfg == null ? "Tips:可乐猫是猫" : currentTip(cfg, now);
            if (fade > 0.02f) {
                drawFullscreenTip(graphics, mc.font, tip, 12, baseline, now, fade);
                // 前传(传送/中继)期间进度必然是 0%，改显示状态文字 —— 否则玩家看着一根不动的
                // 0% 条会以为卡死了(用户口径 2026-09-26「传送后卡住,进度条不动」)。
                String metricsText;
                if (preview) {
                    metricsText = String.format(Locale.ROOT, "%.0f%% 剩余 %.0fm 预计 %s 速度 %.0fm/s",
                            progress * 100.0, remaining, formatEta(remaining / speed), speed);
                } else if (cn.oleda.find.localflight.LocalFlightManager.isPreTransit()) {
                    metricsText = cn.oleda.find.localflight.LocalFlightManager.statusLine();
                } else {
                    double etaSeconds = cn.oleda.find.localflight.LocalFlightManager.flightEtaSeconds();
                    metricsText = String.format(Locale.ROOT, "%.0f%% 剩余 %.0fm 预计 %s 速度 %.0fm/s",
                            progress * 100.0, remaining,
                            etaSeconds > 0 ? formatEta(etaSeconds) : "计算中", speed);
                }
                cn.oleda.find.HudText.draw(graphics, mc.font, metricsText,
                        sw - 12 - cn.oleda.find.HudText.width(mc.font, metricsText), baseline,
                        withAlpha(FS_TXT_DIM, fade), true);
            }
        }
        if (fade > 0.02f) {
            drawLoadingSweep(graphics, mc, sw, sh, System.currentTimeMillis(), baseline, fade);
        }
    }

    /**
     * 纯遮罩模式 · 起飞前那一屏(用户口径 2026-09-26):全黑之上**只留右下角一簇** ——
     * 上排一句人话状态(正在传送 / 正在寻路至起飞点 / 正在对准…),下排原版的 Loading 小件。
     *
     * <p>这一屏要一直盖到起飞为止(传送 → 装备 → 扫描 → 寻路 → 对准 → 点火),
     * 所以状态文字是这个阶段唯一的「还活着」反馈;起飞后由
     * {@link TakeoffMask} 渐显切换到全屏通栏 + 壁纸 + 进度条。
     */
    public static void drawBlackoutBadge(GuiGraphics graphics, Minecraft mc, int sw, int sh, float fade, String status) {
        if (mc == null || sw <= 0 || sh <= 0) return;
        float f = Math.max(0f, Math.min(1f, fade));
        if (f <= 0.02f) return;
        int boxH = mc.font.lineHeight + 12;   // 与 drawLoadingSweep 的盒高一致
        int boxBottom = sh - 10;
        int boxTop = boxBottom - boxH;
        if (status != null && !status.isBlank()) {
            // 灰字(FS_TXT_DIM,与右下角指标行同色),并且**留足一行的间距** ——
            // 原来只留 6px,而 drawString 的 y 是文字**顶边**,字高 ~9px + 阴影就会压到盒子上沿
            // (用户口径 2026-09-26 附截图:「文字改为灰色,上移,目前重叠了」)。
            String s = localizePhase(status);
            cn.oleda.find.HudText.draw(graphics, mc.font, s,
                    sw - 12 - cn.oleda.find.HudText.width(mc.font, s),
                    boxTop - mc.font.lineHeight - 6, withAlpha(FS_TXT_DIM, f), true);
        }
        // drawLoadingSweep 把盒子画在 textBaseline-11 之上、高 lineHeight+12 —— 反推基线让盒子贴底
        drawLoadingSweep(graphics, mc, sw, sh, System.currentTimeMillis(), boxBottom + 11, f);
    }

    /** Loading 扫光小件:叠在文字行上方(收紧布局),BOX 矩形扫过,逐字 TXT 盖字(无阴影,防散光重影)。
     *  fade=统一渐显系数(用户要求"加载标志也低速渐显";旧版整盒硬弹出)。 */
    private static void drawLoadingSweep(GuiGraphics graphics, Minecraft mc, int sw, int sh, long now, int textBaseline, float fade) {
        float f = Math.max(0f, Math.min(1f, fade));
        if (f <= 0.02f) return;
        String text = "Loading...";
        int textW = cn.oleda.find.HudText.width(mc.font, text);
        int padX = Math.round(textW * 0.3f);
        int[] box = loadingBox(textW, mc.font.lineHeight, sw, textBaseline);
        int boxL = box[0], boxT = box[1], boxR = box[2], boxB = box[3];
        int boxW = boxR - boxL;
        // 0) 盒子背景 = 进度条(用户口径 2026-12-20):整块盒底当进度条本体,40% 不透明的白按进度从左往右填,
        //    画在扫光和文字下面(「图层在动画下方」)。这一段没有可显示的进度时什么都不画,盒子还是原来的样子。
        double progress = cn.oleda.find.localflight.LocalFlightManager.loadingBoxProgress();
        if (progress >= 0) {
            graphics.fill(boxL, boxT, boxR, boxB, barColor(LOADING_BOX_TRACK_OPACITY, f));
            int fill = (int) Math.round(boxW * Math.max(0, Math.min(1, progress)));
            if (fill > 0) {
                graphics.fill(boxL, boxT, boxL + fill, boxB, barColor(LOADING_BOX_FILL_OPACITY, f));
            }
        }
        int tx = boxL + padX;
        int ty = boxT + 6;
        long t = Math.floorMod(now, 1150L);
        // 1) 全量暗字(无阴影:白盒上阴影会重影散光)
        cn.oleda.find.HudText.draw(graphics, mc.font, text, tx, ty, withAlpha(0xFF4D4D4D, f), false);
        // 2) 拖尾
        int[] dts = {45, 90, 135};
        double[] alphas = {0.31, 0.16, 0.08};
        for (int i = 0; i < dts.length; i++) {
            long tt = t - dts[i];
            if (tt < 0) continue;
            int[] rect = sweepRectAt(boxL, boxR, boxW, tt);
            if (rect == null) continue;
            int l = rect[0], r = rect[1];
            if (r <= l) continue;
            int color = (((int) (alphas[i] * 255 * f)) << 24) | 0xFFFFFF;
            graphics.fill(l, boxT, r, boxB, color);
        }
        // 3) 当前矩形 + 逐字亮字
        int[] cur = sweepRectAt(boxL, boxR, boxW, t);
        if (cur == null) return;
        int l = cur[0], r = cur[1];
        if (r <= l) return;
        graphics.fill(l, boxT, r, boxB, withAlpha(0xFFDFDFDF, f));
        int pen = tx;
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            int w = cn.oleda.find.HudText.width(mc.font, ch);
            int center = pen + w / 2;
            if (center >= l && center <= r) {
                cn.oleda.find.HudText.draw(graphics, mc.font, ch, pen, ty, withAlpha(0xFF1F1F1F, f), false);
            }
            pen += w;
        }
    }

    private static int[] sweepRectAt(int boxL, int boxR, int boxW, long t) {
        if (t < 0) return null;
        if (t < 430) {
            double u = t / 430.0;
            double e = 1.0 - (1.0 - u) * (1.0 - u);
            return new int[]{boxL, boxL + (int) Math.round(boxW * e)};
        }
        if (t < 715) return new int[]{boxL, boxR};
        if (t < 1000) {
            double u = (t - 715) / 285.0;
            double e = u * u;
            return new int[]{boxL + (int) Math.round(boxW * e), boxR};
        }
        return null;
    }

    /** Loading 扫光盒的矩形 {左, 上, 右, 下};扫光、文字和背景进度条都在这个矩形里画。 */
    private static int[] loadingBox(int textW, int lineHeight, int sw, int textBaseline) {
        int padX = Math.round(textW * 0.3f);
        int boxW = textW + padX * 2;
        int boxB = textBaseline - 11;
        return new int[]{sw - 12 - boxW, boxB - (lineHeight + 12), sw - 12, boxB};
    }

    /** 白色 + 给定不透明度(再乘遮罩的渐显系数)。 */
    private static int barColor(float opacity, float fade) {
        return ((int) (opacity * 255 * fade) << 24) | 0xFFFFFF;
    }

    /** 控制器阶段英文名转中文显示(仅替换已知枚举词,其余原样)。 */
    private static String localizePhase(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.replace("ASCEND", "上升").replace("CRUISE", "巡航").replace("APPROACH", "逼近")
                .replace("DESCEND", "降落").replace("ARRIVED", "已到达").replace("EMERGENCY", "应急")
                .replace("WALK_TO_TARGET", "步行至目标")
                .replace("FAILED", "失败");
    }

    /** 当前模式:点位选择界面下单(waypoint)金色,结构点模式(/xfind)橙色,其余为传送模式(睡莲青)。 */
    private static String currentModeLabel() {
        String source = FastArrivalClient.currentSource();
        if ("waypoint".equals(source)) return "点位";
        return "structure_point".equals(source) ? "结构点" : "传送";
    }

    /** 真随机 tips:每 6s 从列表里随机抽一条(种子来自 new Random(),非时间取模),避免连续重复。
     *  旧实现 index=now/6000%size 是纯顺序轮播,观感"可预测",非随机。 */
    private static final java.util.Random TIPS_RANDOM = new java.util.Random();
    private static int lastTipIndex = -1;
    private static int activeTipIndex = 0;
    private static long tipSwitchAt;
    private static String currentTip(FindConfig config, long now) {
        java.util.List<String> tips = config.tips;
        if (tips == null || tips.isEmpty()) return "Tips:可乐猫是猫"; // 配置为空也绝不空白
        if (now >= tipSwitchAt || activeTipIndex >= tips.size()) {
            int n = tips.size();
            int idx = TIPS_RANDOM.nextInt(n);
            if (n > 1) { while (idx == lastTipIndex) idx = TIPS_RANDOM.nextInt(n); }
            lastTipIndex = idx;
            activeTipIndex = idx;
            tipSwitchAt = now + TIPS_ROTATION_MS;
        }
        return tips.get(activeTipIndex);
    }
    /** 仅为全屏飞行左下角 tips 做交叉淡化，沿用整层遮罩的透明度与原文字锚点。 */
    private static void drawFullscreenTip(GuiGraphics graphics, Font font, String tip,
                                           int x, int y, long now, float fade) {
        if (displayedFullscreenTip == null) {
            displayedFullscreenTip = tip;
        } else if (!displayedFullscreenTip.equals(tip)) {
            outgoingFullscreenTip = displayedFullscreenTip;
            displayedFullscreenTip = tip;
            fullscreenTipChangedAt = now;
        }
        float mix = 1f;
        if (outgoingFullscreenTip != null) {
            float t = Math.max(0f, Math.min(1f, (now - fullscreenTipChangedAt) / (float) TIPS_CROSSFADE_MS));
            mix = t * t * (3f - 2f * t);
            if (t >= 1f) outgoingFullscreenTip = null;
        }
        // 不提交极低 alpha 的文字，避免外置字体渲染器将透明色当作默认不透明色。
        if (outgoingFullscreenTip != null && fade * (1f - mix) >= 4f / 255f) {
            cn.oleda.find.HudText.draw(graphics, font, outgoingFullscreenTip, x, y,
                    withAlpha(FS_TXT_MAIN, fade * (1f - mix)), true);
        }
        if (fade * mix >= 4f / 255f) {
            cn.oleda.find.HudText.draw(graphics, font, displayedFullscreenTip, x, y,
                    withAlpha(FS_TXT_MAIN, fade * mix), true);
        }
    }

    /** 莫奈渐变(玫瑰粉→莫奈紫)+ 随时间从左往右流动。 */
    private static void drawGradientFlow(GuiGraphics graphics, Font font, String text, int x, int y, long now) {
        if (text == null || text.isEmpty()) return;
        float flow = (float) ((now % TIPS_FLOW_MS) / (double) TIPS_FLOW_MS);
        int pen = x;
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            float p = ((float) i / Math.max(1, text.length() - 1) + flow) % 1.0f;
            cn.oleda.find.HudText.draw(graphics, font, ch, pen, y,
                    lerpColor(TIPS_FROM, TIPS_TO, p), true);
            pen += cn.oleda.find.HudText.width(font, ch);
        }
    }
    private static int lerpColor(int from, int to, float t) {
        int r = (int) (((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * t);
        int g = (int) (((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * t);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (0xFF << 24) | (r << 16) | (g << 8) | b;
    }
    private static String formatEta(double seconds) { if (!Double.isFinite(seconds) || seconds < 0.0) return "计算中"; long total = Math.max(0L, Math.round(seconds)); return String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60); }
}
