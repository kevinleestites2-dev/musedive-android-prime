// Copyright 2026 Kev & Muse Co
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.room;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Muse's room probe helper. Runs as shell (uid 2000) via app_process, started by
 * MuseDive Prime over its own wireless-ADB connection. Probe ceiling: check shell
 * display permissions, create an EMPTY trusted virtual display, report it, destroy
 * it. No app is ever launched into the room by this helper.
 *
 * Protocol (stdout, one line each, flushed):
 *   HELPER pid=<pid> uid=<uid>
 *   PERM <name> granted|denied|error:<msg>
 *   ROOM_CREATED id=<displayId> flags=<flags>
 *   ROOM_CREATE_FAILED <error>
 *   ROOM_DESTROYED
 * stdin lines: "destroy" -> release display, print ROOM_DESTROYED, exit 0.
 * EOF -> release and exit. If the process is killed, the display dies with it.
 */
public final class RoomProbeHelper {

    // DisplayManager virtual-display flag values (hidden constants, stable in AOSP).
    private static final int FLAG_PUBLIC = 1 << 0;
    private static final int FLAG_PRESENTATION = 1 << 1;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    private static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;
    private static final int FLAG_OWN_FOCUS = 1 << 14;
    private static final int FLAG_DEVICE_DISPLAY_GROUP = 1 << 15;

    private static final String[] PERMISSIONS = {
            "android.permission.ADD_TRUSTED_DISPLAY",
            "android.permission.ADD_ALWAYS_UNLOCKED_DISPLAY",
            "android.permission.CAPTURE_VIDEO_OUTPUT",
            "android.permission.INJECT_EVENTS",
    };

    private RoomProbeHelper() {
    }

    public static void main(String[] args) {
        System.out.println("HELPER pid=" + Process.myPid() + " uid=" + Process.myUid());
        System.out.flush();
        try {
            Looper.prepareMainLooper();
        } catch (Throwable ignored) {
            // app_process may already have a looper prepared.
        }
        Context context = shellContext(systemContext());
        checkPermissions(context);

        VirtualDisplay display = null;
        ImageReader reader = null;
        try {
            HandlerThread drain = new HandlerThread("room-drain");
            drain.start();
            reader = ImageReader.newInstance(720, 1280, PixelFormat.RGBA_8888, 3);
            reader.setOnImageAvailableListener(r -> {
                try (Image image = r.acquireLatestImage()) {
                    // Drain frames so the empty room never stalls.
                } catch (Throwable ignored) {
                }
            }, new Handler(drain.getLooper()));
            Surface surface = reader.getSurface();
            int flags = FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY
                    | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT
                    | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED
                    | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED
                    | FLAG_TOUCH_FEEDBACK_DISABLED | FLAG_OWN_FOCUS
                    | FLAG_DEVICE_DISPLAY_GROUP;
            display = createVirtualDisplay(context, surface, flags);
            if (display == null || display.getDisplay() == null) {
                System.out.println("ROOM_CREATE_FAILED null display");
                System.out.flush();
                return;
            }
            System.out.println("ROOM_CREATED id=" + display.getDisplay().getDisplayId()
                    + " flags=" + flags
                    + " displayFlags=0x" + Integer.toHexString(display.getDisplay().getFlags())
                    + " trusted=" + ((display.getDisplay().getFlags() & 0x80) != 0));
            System.out.flush();
            setImeHide(display.getDisplay().getDisplayId());

            BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = in.readLine()) != null) {
                if ("destroy".equals(line.trim())) {
                    break;
                }
            }
        } catch (Throwable t) {
            System.out.println("ROOM_CREATE_FAILED " + describe(t));
            System.out.flush();
        } finally {
            if (display != null) {
                try {
                    display.release();
                } catch (Throwable ignored) {
                }
                System.out.println("ROOM_DESTROYED");
                System.out.flush();
            }
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static VirtualDisplay createVirtualDisplay(Context context, Surface surface, int flags) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        return dm.createVirtualDisplay("MusesRoomProbe", 720, 1280, 320, surface, flags);
    }

    private static void checkPermissions(Context context) {
        for (String permission : PERMISSIONS) {
            String result;
            try {
                int granted = context.checkPermission(permission, Process.myPid(), Process.myUid());
                result = granted == PackageManager.PERMISSION_GRANTED ? "granted" : "denied";
            } catch (Throwable t) {
                result = "error:" + describe(t);
            }
            System.out.println("PERM " + permission + " " + result);
        }
        System.out.flush();
    }

    private static Context systemContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Field current = activityThread.getDeclaredField("sCurrentActivityThread");
            current.setAccessible(true);
            Object thread = current.get(null);
            if (thread == null) {
                Constructor<?> constructor = activityThread.getDeclaredConstructor();
                constructor.setAccessible(true);
                thread = constructor.newInstance();
                current.set(null, thread);
                Field systemThread = activityThread.getDeclaredField("mSystemThread");
                systemThread.setAccessible(true);
                systemThread.setBoolean(thread, true);
            }
            Method getSystemContext = activityThread.getDeclaredMethod("getSystemContext");
            getSystemContext.setAccessible(true);
            return (Context) getSystemContext.invoke(thread);
        } catch (Throwable t) {
            throw new IllegalStateException("no system context: " + describe(t), t);
        }
    }

    /** DisplayManagerService validates package against calling uid; shell owns com.android.shell. */
    private static Context shellContext(Context base) {
        return new ContextWrapper(base) {
            @Override
            public String getPackageName() {
                return "com.android.shell";
            }

            @Override
            public String getOpPackageName() {
                return "com.android.shell";
            }

            @Override
            public AttributionSource getAttributionSource() {
                return new AttributionSource.Builder(Process.myUid())
                        .setPackageName("com.android.shell")
                        .build();
            }
        };
    }

    private static void setImeHide(int displayId) {
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) serviceManager
                    .getMethod("getService", String.class).invoke(null, "window");
            Class<?> stub = Class.forName("android.view.IWindowManager$Stub");
            Object windowManager = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            windowManager.getClass()
                    .getMethod("setDisplayImePolicy", int.class, int.class)
                    .invoke(windowManager, displayId, 2); // DISPLAY_IME_POLICY_HIDE
            System.out.println("IME_POLICY_HIDE ok");
        } catch (Throwable t) {
            System.out.println("IME_POLICY_HIDE failed: " + describe(t));
        }
        System.out.flush();
    }

    private static String describe(Throwable t) {
        Throwable cause = t.getCause() != null ? t.getCause() : t;
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message != null ? ": " + message : "");
    }
}
