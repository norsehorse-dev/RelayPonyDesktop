import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import javax.swing.*;

/**
 * Opens the system dialogs RelayPony uses, picks something in each with real key presses and reports
 * what came back. The native trial runs it twice: under Java, to record what Windows' dialog code
 * looks up, and as a native program, to show the pickers work there.
 */
public class DialogProbe {
    private static int failed = 0;
    private static Robot robot;

    private interface Step { boolean run() throws Exception; }

    private static void step(String name, Step s) {
        boolean ok = false;
        String why = "";
        try { ok = s.run(); } catch (Throwable t) { why = "  " + t; }
        System.out.println((ok ? "ok    " : "FAIL  ") + name + why);
        System.out.flush();
        if (!ok) failed++;
    }

    /** Presses a key again and again until the step is over, since a dialog takes its time to open. */
    private static Thread press(int key) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000);
                while (true) { robot.keyPress(key); robot.keyRelease(key); Thread.sleep(1500); }
            } catch (InterruptedException e) { /* the step is over */ }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static File[] fileDialog(File start, int mode, boolean many) {
        FileDialog d = new FileDialog((Frame) null, "Probe", mode);
        d.setMultipleMode(many);
        d.setDirectory(start.getParent());
        d.setFile(start.getName());
        Thread keys = press(KeyEvent.VK_ENTER);
        d.setVisible(true);
        keys.interrupt();
        return d.getFiles();
    }

    public static void main(String[] args) throws Exception {
        // A dialog nobody answers must not hang the build.
        Thread limit = new Thread(() -> {
            try { Thread.sleep(150_000); } catch (InterruptedException e) { return; }
            System.out.println("FAIL  gave up waiting for a dialog");
            Runtime.getRuntime().halt(3);
        });
        limit.setDaemon(true);
        limit.start();

        File dir = Files.createTempDirectory("dialog-probe").toFile();
        File file = new File(dir, "pick me.txt");
        Files.writeString(file.toPath(), "hello");
        robot = new Robot();
        SwingUtilities.invokeAndWait(() -> {
            // What Compose does at startup, which decides how the folder picker looks.
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception e) { throw new RuntimeException(e); }
        });

        step("file picker", () -> { File[] f = fileDialog(file, FileDialog.LOAD, true); return f.length == 1 && f[0].getName().equals("pick me.txt"); });
        step("save picker", () -> { File[] f = fileDialog(new File(dir, "backup.age"), FileDialog.SAVE, false); return f.length == 1; });
        step("folder picker", () -> {
            int[] answer = { -9 };
            Thread keys = press(KeyEvent.VK_ESCAPE);
            SwingUtilities.invokeAndWait(() -> {
                JFileChooser c = new JFileChooser();
                c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                c.setCurrentDirectory(dir);
                answer[0] = c.showOpenDialog(null);
            });
            keys.interrupt();
            return answer[0] == JFileChooser.CANCEL_OPTION;
        });
        Clipboard clip = Toolkit.getDefaultToolkit().getSystemClipboard();
        step("clipboard text", () -> {
            clip.setContents(new StringSelection("RP2|日本語"), null);
            return "RP2|日本語".equals(clip.getData(DataFlavor.stringFlavor));
        });
        step("clipboard picture", () -> {
            BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
            clip.setContents(new Transferable() {
                public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[] { DataFlavor.imageFlavor }; }
                public boolean isDataFlavorSupported(DataFlavor f) { return DataFlavor.imageFlavor.equals(f); }
                public Object getTransferData(DataFlavor f) { return img; }
            }, null);
            return clip.getData(DataFlavor.imageFlavor) instanceof Image;
        });
        step("open folder", () -> { Desktop.getDesktop().open(dir); return true; });
        System.exit(failed == 0 ? 0 : 1);
    }
}
