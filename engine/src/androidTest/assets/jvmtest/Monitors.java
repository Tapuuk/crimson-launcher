import java.io.FileWriter;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWVidMode;

/**
 * Asks GLFW about its monitors the way Minecraft's ScreenManager does, before and after a window goes fullscreen, and
 * writes one line per check to the file named by its first argument.
 */
public class Monitors {
    public static void main(String[] args) throws Exception {
        if (!GLFW.glfwInit()) throw new IllegalStateException("glfwInit failed");
        long window = 0x7a3f10L;
        PointerBuffer monitors = GLFW.glfwGetMonitors();
        long primary = GLFW.glfwGetPrimaryMonitor();
        StringBuilder out = new StringBuilder();
        out.append("monitors ").append(monitors.limit()).append('\n');
        out.append("primary listed ").append(listed(monitors, primary)).append('\n');
        GLFWVidMode.Buffer modes = GLFW.glfwGetVideoModes(primary);
        out.append("modes ").append(modes == null ? 0 : modes.limit()).append('\n');
        GLFWVidMode current = GLFW.glfwGetVideoMode(primary);
        out.append("current ").append(current.width()).append('x').append(current.height()).append('\n');
        out.append("windowed monitor ").append(GLFW.glfwGetWindowMonitor(window)).append('\n');
        GLFW.glfwSetWindowMonitor(window, primary, 0, 0, current.width(), current.height(), current.refreshRate());
        long fullscreen = GLFW.glfwGetWindowMonitor(window);
        out.append("fullscreen monitor listed ").append(fullscreen != 0 && listed(monitors, fullscreen)).append('\n');
        GLFW.glfwSetWindowMonitor(window, 0L, 0, 0, current.width(), current.height(), -1);
        out.append("back to windowed ").append(GLFW.glfwGetWindowMonitor(window)).append('\n');
        try (FileWriter w = new FileWriter(args[0])) {
            w.write(out.toString());
        }
    }

    private static boolean listed(PointerBuffer monitors, long monitor) {
        for (int i = 0; i < monitors.limit(); i++) if (monitors.get(i) == monitor) return true;
        return false;
    }
}
