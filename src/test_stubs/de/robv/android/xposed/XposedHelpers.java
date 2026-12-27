package de.robv.android.xposed;

/** JVM test double: returns a non-null shadow class so guarded hook installers run. */
public final class XposedHelpers {
    public static Class<?> findClass(String className, ClassLoader classLoader) throws ClassNotFoundException {
        return XposedHelpers.class;
    }
}
