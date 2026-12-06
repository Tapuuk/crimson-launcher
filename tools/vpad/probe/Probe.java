import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.List;

/**
 * Prints every input device the way an app sees it, one JSON object per line. Runs on the device through
 * app_process, so the answers come from the real InputManager and not from parsing dumpsys.
 */
public final class Probe {
    private static final int[] KEYS = {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_MODE,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    };

    public static void main(String[] args) {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            StringBuilder b = new StringBuilder();
            b.append("{\"id\":").append(id)
                .append(",\"name\":").append(quote(d.getName()))
                .append(",\"vendor\":").append(d.getVendorId())
                .append(",\"product\":").append(d.getProductId())
                .append(",\"sources\":").append(d.getSources())
                .append(",\"virtual\":").append(d.isVirtual())
                .append(",\"gamepad\":").append(has(d, InputDevice.SOURCE_GAMEPAD))
                .append(",\"joystick\":").append(has(d, InputDevice.SOURCE_JOYSTICK))
                .append(",\"isPad\":").append(!d.isVirtual() && (has(d, InputDevice.SOURCE_GAMEPAD) || has(d, InputDevice.SOURCE_JOYSTICK)));
            boolean[] present = d.hasKeys(KEYS);
            b.append(",\"keys\":[");
            boolean first = true;
            for (int i = 0; i < KEYS.length; i++) {
                if (!present[i]) continue;
                if (!first) b.append(',');
                b.append(quote(KeyEvent.keyCodeToString(KEYS[i])));
                first = false;
            }
            b.append("],\"axes\":[");
            first = true;
            List<InputDevice.MotionRange> ranges = d.getMotionRanges();
            for (InputDevice.MotionRange r : ranges) {
                if ((r.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) continue;
                if (!first) b.append(',');
                b.append(quote(MotionEvent.axisToString(r.getAxis())));
                first = false;
            }
            b.append("]}");
            System.out.println(b);
        }
    }

    private static boolean has(InputDevice d, int source) {
        return (d.getSources() & source) == source;
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\');
            if (c >= 0x20) b.append(c);
        }
        return b.append('"').toString();
    }
}
