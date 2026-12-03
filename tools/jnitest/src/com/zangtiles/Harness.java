package com.zangtiles;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Drives the game through the Android bridge and saves screenshots.
 * Args: <libzangband.so> <game lib dir> <tiles.png> <outdir> steps...
 * Steps: k:<text>   type keys (\e = Esc, \n = Enter)
 *        tap:x,y    tap a screen cell     look:x,y  long-press a cell
 *        tapr:dx,dy tap relative to the player
 *        shot:name  save outdir/name.png  wait:ms   save   ctx (print context)
 */
public class Harness {
    static final int W = 80, H = 24, C = 24;
    static byte[] frame = new byte[W * H * 4];
    static int[] ctx = new int[12];
    static BufferedImage tiles;

    public static void main(String[] a) throws Exception {
        System.load(new File(a[0]).getAbsolutePath());
        tiles = ImageIO.read(new File(a[2]));
        String out = a[3];
        Thread t = new Thread(null, () -> Game.nativeRun(a[1]), "game", 16L << 20);
        t.setDaemon(true);
        t.start();
        settle(1500);
        for (int i = 4; i < a.length; i++) {
            String s = a[i];
            if (Game.quit != null) { System.out.println("QUIT: " + Game.quit); break; }
            if (s.startsWith("k:")) {
                String k = s.substring(2).replace("\\e", "\u001b").replace("\\n", "\r");
                for (char ch : k.toCharArray()) { Game.nativeKey(ch); settle(120); }
            } else if (s.startsWith("tap:")) {
                String[] p = s.substring(4).split(",");
                Game.nativeTap(Integer.parseInt(p[0]), Integer.parseInt(p[1]));
            } else if (s.startsWith("tapr:")) {
                String[] p = s.substring(5).split(",");
                Game.nativeFrame(frame, ctx);
                Game.nativeTap(ctx[0] + Integer.parseInt(p[0]), ctx[1] + Integer.parseInt(p[1]));
            } else if (s.startsWith("look:")) {
                String[] p = s.substring(5).split(",");
                Game.nativeFrame(frame, ctx);
                int x = p[0].startsWith("r") ? ctx[0] + Integer.parseInt(p[0].substring(1)) : Integer.parseInt(p[0]);
                int y = p[1].startsWith("r") ? ctx[1] + Integer.parseInt(p[1].substring(1)) : Integer.parseInt(p[1]);
                Game.nativeLook(x, y);
            } else if (s.startsWith("wait:")) {
                settle(Integer.parseInt(s.substring(5)));
            } else if (s.equals("save")) {
                Game.nativeSave();
            } else if (s.equals("ctx")) {
                Game.nativeFrame(frame, ctx);
                System.out.println("ctx " + java.util.Arrays.toString(ctx));
                System.out.println("top: " + row(0).trim());
            } else if (s.startsWith("shot:")) {
                settle(400);
                Game.nativeFrame(frame, ctx);
                ImageIO.write(render(), "png", new File(out, s.substring(5) + ".png"));
                System.out.println("shot " + s.substring(5) + " ctx " + java.util.Arrays.toString(ctx) + " top: " + row(0).trim());
            }
            settle(300);
        }
        synchronized (Game.texts) { System.out.print("TEXTS:\n" + Game.texts); }
        System.exit(0);
    }

    static void settle(int ms) throws InterruptedException { Thread.sleep(ms); }

    static int at(int x, int y, int k) { return frame[(y * W + x) * 4 + k] & 0xFF; }
    static boolean tile(int x, int y) { return (at(x, y, 0) & 0x80) != 0 && (at(x, y, 1) & 0x80) != 0; }
    static String row(int y) {
        StringBuilder b = new StringBuilder();
        for (int x = 0; x < W; x++) b.append(tile(x, y) ? ' ' : (char) Math.max(32, at(x, y, 1)));
        return b.toString();
    }

    static final Color[] COL = {
        new Color(0,0,0), Color.WHITE, Color.GRAY, new Color(255,128,0), new Color(200,30,30), new Color(0,160,70),
        new Color(60,90,255), new Color(140,80,20), new Color(90,90,90), new Color(200,200,200), new Color(230,60,230),
        Color.YELLOW, new Color(255,80,80), new Color(60,255,60), new Color(60,220,255), new Color(200,150,90) };

    static BufferedImage render() {
        BufferedImage im = new BufferedImage(W * C, H * C, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 18));
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            if (tile(x, y)) {
                int ta = at(x, y, 2), tc = at(x, y, 3);
                if ((ta & 0x80) != 0 && (tc & 0x80) != 0) draw(g, ta, tc, x, y);
                draw(g, at(x, y, 0), at(x, y, 1), x, y);
            } else {
                int ch = at(x, y, 1);
                if (ch > 32) { g.setColor(COL[at(x, y, 0) & 15]); g.drawString(String.valueOf((char) ch), x * C + 6, y * C + 18); }
            }
        }
        if (ctx[0] >= 0) { g.setColor(Color.CYAN); g.drawRect(ctx[0] * C, ctx[1] * C, C - 1, C - 1); }
        return im;
    }

    static void draw(Graphics2D g, int a, int c, int x, int y) {
        int sx = (c & 0x7F) * 32, sy = (a & 0x7F) * 32;
        g.drawImage(tiles, x * C, y * C, x * C + C, y * C + C, sx, sy, sx + 32, sy + 32, null);
    }
}
