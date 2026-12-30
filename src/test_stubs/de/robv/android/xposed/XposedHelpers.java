package de.robv.android.xposed;

/** JVM test double: returns a non-null shadow class so guarded hook installers run. */
public final class XposedHelpers {
    public static Class<?> findClass(String className, ClassLoader classLoader) throws ClassNotFoundException {
        return XposedHelpers.class;
    }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        return null;
    }
    public static Object callMethod(Object obj, String methodName, Object... args) {
        return null;
    }
    public static int getIntField(Object obj, String fieldName) {
        return 0;
    }
    public static Object getObjectField(Object obj, String fieldName) {
        return null;
    }
}
