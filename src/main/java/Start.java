import com.cheatbreaker.client.util.OperatingSystemDetector;
import java.util.Arrays;
import net.minecraft.client.main.Main;
import optifine.Utils.OS;

public class Start {
    public static <T> T[] getObjectArray(T[] values, T[] values2) {
        Object[] copyOf = Arrays.copyOf(values, values.length + values2.length);
        System.arraycopy(values2, 0, copyOf, values.length, values2.length);
        return (T[])copyOf;
    }

    public static void main(String[] strs) {
        if (OperatingSystemDetector.getOS() == OS.MACOS) {
            System.setProperty("apple.awt.application.name", "CheatBreaker- 1.7.10");
        }

        // pylon 用 SDL3 接管 LWJGL2 的 Display（窗口 + 鼠标键盘 + 呈现）。
        // 必须在任何 Display.create() 之前把 GPU surface 装上：pylon 建窗口时会回调它的 createWindow，
        // 那里初始化 Vulkan 并把 SDL 窗口的 HWND 交给 native 建 surface。
        // 这样窗口从来没有被 SetPixelFormat 过，Vulkan 才能在上面建 swapchain。
        pl.tomgirl.pylon.window.DisplaySdl.instance()
            .setSurface(new yt.ren.astatine.window.VulkanSurface());

        Main.main(getObjectArray(new String[]{"--version", "CheatBreaker", "--assetIndex", "1.7.10", "--userProperties", "{}"}, strs));
    }
}
