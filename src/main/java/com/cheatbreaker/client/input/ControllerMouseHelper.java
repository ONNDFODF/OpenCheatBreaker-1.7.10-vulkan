package com.cheatbreaker.client.input;

import com.cheatbreaker.client.CheatBreaker;
import com.cheatbreaker.client.event.SimpleEvent28;
import com.google.common.util.concurrent.AtomicDouble;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.java.games.input.AbstractController;
import net.java.games.input.WinTabDevice;
import net.java.games.input.Component.Identifier.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MouseHelper;
import org.lwjgl.input.Mouse;

public class ControllerMouseHelper extends MouseHelper {
    public AtomicDouble pendingDeltaX = new AtomicDouble();
    public AtomicDouble pendingDeltaY = new AtomicDouble();
    public AtomicBoolean controllerActive = new AtomicBoolean(false);
    public Set<AbstractController> controllers = ConcurrentHashMap.newKeySet();
    public ScheduledExecutorService pollingExecutor;
    public ControllerInputEnvironment controllerInputEnvironment;
    public int mismatchCount = 0;
    public int directSwitchVotes = 0;
    public boolean initialized = false;

    public void onRawInputMismatch() {
        if (this.mismatchCount > 5) {
            this.directSwitchVotes++;
            if (this.directSwitchVotes > 4) {
                CheatBreaker.getInstance().getKeybindSettings().inputMode.changeValue("Direct");
            }

            this.loadMouseControllers();
        }
    }

    public void checkRawInput() {
        if (!this.initialized) {
            int dX = Mouse.getDX();
            int dY = Mouse.getDY();
            if ((Math.abs(dX) > 5 || Math.abs(dY) > 5) && !this.controllerActive.get()) {
                this.mismatchCount++;
                this.onRawInputMismatch();
            } else if (this.controllerActive.get()) {
                this.mismatchCount = 0;
                this.directSwitchVotes = 0;
            }
        }
    }

    public ControllerMouseHelper() {
        CheatBreaker.getInstance().getEventBus().checkClass2(SimpleEvent28.class, this::onSimpleEvent28);
    }

    public void pollControllers() {
        if (Minecraft.getMinecraft().currentScreen == null && this.controllers != null) {
            if (this.controllers.isEmpty()) {
                this.loadMouseControllers();
                if (this.controllers.isEmpty()) {
                    return;
                }
            }

            this.controllerActive.set(false);
            String stringValue = CheatBreaker.getInstance().getKeybindSettings().usedMouse.getStringValue();
            this.controllers.stream().filter(abstractController -> "ALL".equals(stringValue) || abstractController.getName().equals(stringValue)).forEach(abstractController -> {
                abstractController.poll();
                if (abstractController instanceof net.java.games.input.Mouse) {
                    net.java.games.input.Mouse mouse = (net.java.games.input.Mouse)abstractController;
                    this.pendingDeltaX.addAndGet(mouse.getX().getPollData());
                    this.pendingDeltaY.addAndGet(mouse.getY().getPollData());
                } else {
                    WinTabDevice winTabDevice = (WinTabDevice)abstractController;
                    this.pendingDeltaX.addAndGet(winTabDevice.getComponent(Axis.X).getPollData());
                    this.pendingDeltaY.addAndGet(winTabDevice.getComponent(Axis.Y).getPollData());
                }

                this.controllerActive.set(this.controllerActive.get() || this.pendingDeltaX.get() != 0.0 || this.pendingDeltaY.get() != 0.0);
            });
            this.checkRawInput();
        }
    }

    public void startPolling() {
        // pylon 后端下不要起 JInput 轮询线程。
        // pylon 的 MouseSdl.pollMouse 已经把一帧内每个 SDL_EVENT_MOUSE_MOTION 的 xrel/yrel 累加进
        // accumDx/accumDy，Mouse.getDX() 拿到的是完整位移、不丢事件，天然是事件驱动的最高频率 ——
        // 比这里 Runtime.availableProcessors() 个线程按 mousePollingRate 轮询更准，也不浪费 CPU。
        // 而 JInput 的 DirectAndRawInputEnvironmentPlugin 会 RegisterRawInputDevices 抢走 WM_INPUT，
        // SDL 就收不到鼠标按键状态了。
        if (yt.ren.astatine.input.WindowFocus.isSdlBackend()) {
            yt.ren.astatine.input.WindowFocus.noteRawInputBypassed("startPolling");
            return;
        }
        if (CheatBreaker.getInstance().getKeybindSettings().rawMouseInput.getBooleanValue()) {
            this.stopPolling();
            this.pollingExecutor = Executors.newScheduledThreadPool(Runtime.getRuntime().availableProcessors());
            int n = (int)(1000.0F / CheatBreaker.getInstance().getKeybindSettings().mousePollingRate.getIntValue() * 1000.0F);
            this.pollingExecutor.scheduleAtFixedRate(this::pollControllers, 0L, n, TimeUnit.MICROSECONDS);
        }
    }

    public void stopPolling() {
        if (this.pollingExecutor != null && !this.pollingExecutor.isShutdown()) {
            this.pollingExecutor.shutdown();

            try {
                if (!this.pollingExecutor.awaitTermination(60L, TimeUnit.SECONDS)) {
                    this.pollingExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                this.pollingExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void mouseXYChange() {
        // 位移一律走 pylon（SDL 的相对位移）。
        // pylon 的 MouseSdl.pollMouse 把一帧内所有 SDL_EVENT_MOUSE_MOTION 的 xrel/yrel 累积进 accumDx/accumDy，
        // getDX()/getDY() 拿到的就是完整位移、不丢事件 —— raw mouse 的精度 pylon 本来就给了。
        // 原来这里走 JInput 的 DirectAndRawInputEnvironmentPlugin，它会 RegisterRawInputDevices 抢走 WM_INPUT，
        // SDL 就收不到鼠标按键状态：Mouse.isButtonDown() 恒 false，世界里点不了（但 Mouse.next() 的事件流还在，
        // 所以 GUI 能点）。开关留着，语义变成"用 pylon 的累积位移"。
        if (yt.ren.astatine.input.WindowFocus.isSdlBackend()) {
            yt.ren.astatine.input.WindowFocus.noteRawInputBypassed("mouseXYChange");
            super.mouseXYChange();
        } else if (CheatBreaker.getInstance().getKeybindSettings().rawMouseInput.getBooleanValue()) {
            this.deltaX = (int)this.pendingDeltaX.getAndSet(0.0);
            this.deltaY = (int)(-this.pendingDeltaY.getAndSet(0.0));
        } else {
            super.mouseXYChange();
        }
    }

    public void onSimpleEvent28(SimpleEvent28 simpleEvent28) {
        Minecraft.getMinecraft().mouseHelper = this;
        this.startPolling();
    }

    public void loadMouseControllers() {
        if (!this.initialized) {
            // pylon/SDL3 后端下绝不能让 JInput 的 raw input 起来：Windows 上它用 RegisterRawInputDevices 抢走
            // WM_INPUT，正在用 SDL 事件队列的窗口就收不到鼠标消息了 —— 世界里挖不动、放不了方块。
            // 这条路径是唯一会加载 DirectAndRawInputEnvironmentPlugin 的地方，堵在这里最省事。
            if (yt.ren.astatine.input.WindowFocus.isSdlBackend()) {
                yt.ren.astatine.input.WindowFocus.noteRawInputBypassed("loadMouseControllers");
                return;
            }
            this.initialized = true;
            this.controllerInputEnvironment = new ControllerInputEnvironment();
            this.controllerInputEnvironment.scanPluginPaths();
            this.controllers = Arrays.stream(this.controllerInputEnvironment.getControllers())
                .filter(controller -> controller instanceof net.java.games.input.Mouse || controller instanceof WinTabDevice)
                .map(AbstractController.class::cast)
                .collect(Collectors.toSet());
            CheatBreaker.getInstance()
                .getKeybindSettings()
                .usedMouse
                .setStringValues(Stream.concat(Stream.of("ALL"), this.controllers.stream().map(AbstractController::getName)).toArray(String[]::new));
            this.initialized = false;
        }
    }
}
