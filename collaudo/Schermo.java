import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.Method;

/**
 * Legge a richiesta che cosa c'è sullo schermo. Fa lo stesso lavoro di "uiautomator dump" ma senza aspettare che
 * l'immagine si fermi: con il mirino acceso non si ferma mai e ogni lettura costerebbe 10 secondi.
 *
 * Gira nel telefono con app_process (vedi collaudo.py). A ogni riga ricevuta risponde con un elemento per riga e poi
 * "--fine--".
 */
public class Schermo {

    private static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), false);

    @SuppressWarnings("deprecation")
    public static void main(String[] args) throws Exception {
        // Da Android 16 l'accesso allo schermo pretende un thread principale con la sua coda, che qui nessuno crea
        Looper.prepareMainLooper();
        HandlerThread thread = new HandlerThread("schermo");
        thread.start();
        Object connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
        UiAutomation ui = UiAutomation.class
                .getDeclaredConstructor(Looper.class, Class.forName("android.app.IUiAutomationConnection"))
                .newInstance(thread.getLooper(), connection);
        call(ui, "connect");
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(info);

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String line;
        while ((line = in.readLine()) != null && !line.equals("x")) {
            // Da Android 14 la memoria degli elementi già letti si può svuotare; prima basta rinfrescare la radice
            try {
                call(ui, "clearCache");
            } catch (ReflectiveOperationException ignored) {
            }
            try {
                AccessibilityNodeInfo root = front(ui);
                if (root != null) {
                    root.refresh();
                    walk(root, 0);
                }
            } catch (RuntimeException e) {
                OUT.println("!" + e);
            }
            OUT.println("--fine--");
            OUT.flush();
        }
        call(ui, "disconnect");
        System.exit(0);
    }

    /** La finestra che si vede. Dopo i tocchi a caso Android può credere ancora attiva la tendina delle notifiche, già chiusa. */
    private static AccessibilityNodeInfo front(UiAutomation ui) {
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (root != null && !"com.android.systemui".contentEquals(clean(root.getPackageName()))) return root;
        for (AccessibilityWindowInfo w : ui.getWindows()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && w.isFocused() && w.getRoot() != null) return w.getRoot();
        }
        return root;
    }

    private static void call(UiAutomation ui, String name) throws ReflectiveOperationException {
        Method m = UiAutomation.class.getMethod(name);
        m.invoke(ui);
    }

    private static void walk(AccessibilityNodeInfo node, int depth) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        OUT.println(clean(node.getViewIdResourceName()) + "\t" + clean(node.getText()) + "\t"
                + clean(node.getContentDescription()) + "\t" + clean(node.getPackageName()) + "\t"
                + clean(node.getClassName()) + "\t" + (node.isEnabled() ? 1 : 0) + (node.isSelected() ? "s" : "") + "\t"
                + r.left + "\t" + r.top + "\t" + r.right + "\t" + r.bottom);
        if (depth > 60) return;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser()) walk(child, depth + 1);
        }
    }

    private static String clean(CharSequence s) {
        return s == null ? "" : s.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }
}
