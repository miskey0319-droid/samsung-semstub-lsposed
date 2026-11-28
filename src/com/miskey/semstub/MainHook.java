package com.miskey.semstub;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;

import dalvik.system.DexClassLoader;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Provides android.os.SemSystemProperties (a Samsung framework class) to
 * Samsung apps running on non-Samsung ROMs.
 *
 * Strategy (v1.2):
 *   1) primary : inject a tiny stub dex into the app's own DexPathList.dexElements,
 *                so the app's classloader *owns* the class (no ART loader mismatch)
 *   2) fallback: hook ClassLoader.loadClass (with re-entrancy guard)
 *
 * author: xiaoman & miskey0319
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "SemStub";
    private static final String TARGET_CLASS = "android.os.SemSystemProperties";
    private static final String DEX_NAME = "semstub.dex";

    private static final String[] TARGETS = {
            "com.osp.app.signin",
            "com.samsung.android.app.watchmanager",
            "com.samsung.wearable.watchuniteplugin",
            "com.sec.android.app.shealth",
            "com.samsung.android.shealthmonitor"
    };

    private static volatile Class<?> sStub;
    private static volatile boolean sFailed;
    private static volatile boolean sInjected;
    private static final ThreadLocal<Boolean> LOADING = new ThreadLocal<Boolean>();

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!isTarget(lpparam.packageName)) return;
        XposedBridge.log(TAG + ": entering " + lpparam.packageName);

        // priority 1: Application may already be attached at callback time -> inject right away
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                inject((Context) app, lpparam.packageName);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": immediate inject skipped (" + t + ")");
        }

        // primary path: wait until Application.attach() so we have a real Context
        try {
            XposedBridge.hookAllMethods(android.app.Application.class, "attach",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object ctx = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                                if (ctx instanceof Context) {
                                    inject((Context) ctx, lpparam.packageName);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": attach hook error " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": cannot hook Application.attach " + t);
        }

        // fallback path is always armed; it no-ops once injection succeeded
        armLoadClassHook(lpparam.packageName);
    }

    /* ---------------- primary path ---------------- */

    private static synchronized void inject(Context ctx, String pkg) {
        if (sInjected) return;
        try {
            ClassLoader appLoader = ctx.getClassLoader();
            if (appLoader == null) return;

            // already resolvable? nothing to do
            try {
                Class.forName(TARGET_CLASS, false, appLoader);
                sInjected = true;
                XposedBridge.log(TAG + ": " + TARGET_CLASS + " already resolvable in " + pkg);
                return;
            } catch (Throwable ignored) {
            }

            File dir = ctx.getCodeCacheDir();
            if (dir == null) dir = ctx.getCacheDir();
            File f = new File(dir, DEX_NAME);
            if (!f.exists() || f.length() == 0) {
                byte[] dex = android.util.Base64.decode(StubDex.B64, android.util.Base64.NO_WRAP);
                FileOutputStream fos = new FileOutputStream(f);
                try {
                    fos.write(dex);
                } finally {
                    fos.close();
                }
                f.setReadOnly();
            } else {
                f.setReadOnly();
            }

            DexClassLoader dcl = new DexClassLoader(f.getAbsolutePath(), null, null, appLoader);

            Field pathListField = findField(appLoader.getClass(), "pathList");
            if (pathListField == null) {
                XposedBridge.log(TAG + ": pathList field not found, fallback to hook");
                return;
            }
            Object appPathList = pathListField.get(appLoader);
            Field elementsField = findField(appPathList.getClass(), "dexElements");
            if (elementsField == null) {
                XposedBridge.log(TAG + ": dexElements field not found, fallback to hook");
                return;
            }
            Object[] appElements = (Object[]) elementsField.get(appPathList);

            Object dclPathList = pathListField.get(dcl);
            Object[] stubElements = (Object[]) elementsField.get(dclPathList);
            if (stubElements == null || stubElements.length == 0) {
                XposedBridge.log(TAG + ": no stub elements, fallback to hook");
                return;
            }

            Class<?> compType = appElements.getClass().getComponentType();
            Object[] merged = (Object[]) Array.newInstance(compType,
                    appElements.length + stubElements.length);
            System.arraycopy(stubElements, 0, merged, 0, stubElements.length);
            System.arraycopy(appElements, 0, merged, stubElements.length, appElements.length);
            elementsField.set(appPathList, merged);

            Class<?> c = Class.forName(TARGET_CLASS, true, appLoader);
            sInjected = true;
            XposedBridge.log(TAG + ": injected into " + pkg + " -> " + c
                    + " loadedBy=" + c.getClassLoader());
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": injection failed in " + pkg + " : " + t);
        }
    }

    private static Field findField(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /* ---------------- fallback path ---------------- */

    private static void armLoadClassHook(final String pkg) {
        try {
            XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sInjected || sFailed) return;
                    if (param.args == null || param.args.length < 1) return;
                    Object name = param.args[0];
                    if (!(name instanceof String)) return;
                    if (!TARGET_CLASS.equals(name)) return;
                    if (Boolean.TRUE.equals(LOADING.get())) return;

                    LOADING.set(Boolean.TRUE);
                    try {
                        ClassLoader cl = (param.thisObject instanceof ClassLoader)
                                ? (ClassLoader) param.thisObject : null;
                        Class<?> c = loadStub(cl);
                        if (c != null) {
                            param.setResult(c);
                            XposedBridge.log(TAG + ": served " + TARGET_CLASS + " to " + pkg);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": serve failed " + t);
                    } finally {
                        LOADING.remove();
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": armLoadClassHook failed " + t);
        }
    }

    private static Class<?> loadStub(ClassLoader parent) {
        Class<?> c = sStub;
        if (c != null) return c;
        synchronized (MainHook.class) {
            if (sStub != null) return sStub;
            if (sFailed) return null;
            try {
                c = Class.forName(TARGET_CLASS, true, MainHook.class.getClassLoader());
                sStub = c;
                XposedBridge.log(TAG + ": stub loaded " + c + " loadedBy=" + c.getClassLoader());
            } catch (Throwable t) {
                sFailed = true;
                XposedBridge.log(TAG + ": stub load FAILED " + t);
            }
            return sStub;
        }
    }

    private static boolean isTarget(String pkg) {
        for (String t : TARGETS) {
            if (t.equals(pkg)) return true;
        }
        return false;
    }
}
