package com.zangtiles;

/** Desktop twin of the app's Game object: same native methods and callbacks. */
public class Game {
    public static volatile int frames = 0;
    public static final StringBuilder texts = new StringBuilder();
    public static volatile String quit = null;

    static void onFrame() { synchronized (Game.class) { frames++; Game.class.notifyAll(); } }
    static void onText(int kind, String text) { synchronized (texts) { texts.append("[" + kind + "] " + text + "\n"); } }
    static void onSound(int id) { synchronized (texts) { texts.append("[snd] " + id + "\n"); } }
    static void onQuit(String text) { quit = text; synchronized (Game.class) { Game.class.notifyAll(); } }

    public static native void nativeRun(String libPath);
    public static native void nativeKey(int key);
    public static native void nativeTap(int x, int y);
    public static native void nativeLook(int x, int y);
    public static native void nativeSave();
    public static native void nativeStopTravel();
    public static native int nativeFrame(byte[] out, int[] ctx);
}
