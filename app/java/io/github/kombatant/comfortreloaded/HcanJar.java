package io.github.kombatant.comfortreloaded;

import java.io.File;

/**
 * The daemon's single class loader for {@code /system/framework/com.hkmc.ext.hcan.jar} (the HSCAN adapter
 * and its AIDL stubs), shared by {@link GenFiveCar} and the cabin probe.
 *
 * Dalvik never unloads a class loader that has defined classes, and each one keeps the jar and its dex
 * open, so a loader per lookup would pile up classes and file descriptors for the life of the daemon.
 * It is made once, here, as a precaution. (The "Too many open files" that killed the car link on 0.3.0-0.3.3
 * was not this loader but Android 4.4.2's accepted-socket leak, see {@link CarLinkServer#adoptAcceptedFd}.)
 */
final class HcanJar {
    static final String PATH = "/system/framework/com.hkmc.ext.hcan.jar";

    /** makes the loader; replaceable by host tests, which have no Dalvik */
    interface Factory {
        ClassLoader create(String jar, ClassLoader parent) throws Exception;
    }

    static final Factory PATH_CLASS_LOADER = new Factory() {
        @Override
        public ClassLoader create(String jar, ClassLoader parent) throws Exception {
            return (ClassLoader) Class.forName("dalvik.system.PathClassLoader")
                    .getConstructor(String.class, ClassLoader.class).newInstance(jar, parent);
        }
    };

    // test hooks (package-private): the jar path and the factory
    static String path = PATH;
    static Factory factory = PATH_CLASS_LOADER;

    private static ClassLoader loader;

    private HcanJar() {}

    /** the shared loader; the APK's own loader when the jar is missing or can't be loaded */
    static synchronized ClassLoader loader() {
        if (loader != null) return loader;
        ClassLoader base = HcanJar.class.getClassLoader();
        ClassLoader l = base;
        if (new File(path).isFile()) {
            try {
                l = factory.create(path, base);
            } catch (Throwable t) {
                DaemonLog.log("hcan jar unavailable: " + t);
                l = base;
            }
        }
        // cached even on failure: trying again on every lookup would make a new loader each time
        loader = l;
        return l;
    }

    /** host tests only */
    static synchronized void resetForTest() {
        loader = null;
        path = PATH;
        factory = PATH_CLASS_LOADER;
    }
}
