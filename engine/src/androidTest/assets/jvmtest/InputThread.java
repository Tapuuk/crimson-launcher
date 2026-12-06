import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.util.Map;
import org.lwjgl.glfw.GLFW;

/**
 * Polls GLFW on one thread and writes the name of the thread each mouse button callback runs on to the file named
 * by its first argument, which it stops on once a file of the same name plus ".stop" exists.
 */
public class InputThread {
    private static File out;

    private static synchronized void line(String text) {
        try (FileWriter w = new FileWriter(out, true)) {
            w.write(text + "\n");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        out = new File(args[0]);
        File stop = new File(args[0] + ".stop");
        if (!GLFW.glfwInit()) throw new IllegalStateException("glfwInit failed");
        Field windows = GLFW.class.getDeclaredField("mGLFWWindowMap");
        windows.setAccessible(true);
        ((Map<Long, Object>) windows.get(null)).put(1L, null);
        GLFW.glfwSetMouseButtonCallback(1L, (window, button, action, mods) -> line("click " + Thread.currentThread().getName()));
        Thread poller = new Thread(() -> {
            line("ready");
            while (!stop.exists()) {
                GLFW.glfwPollEvents();
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "probe-poller");
        poller.start();
        poller.join();
    }
}
