// Copyright 2026 The Bone Authors
// Use of this source code is governed by the MIT license that can be found in
// the LICENSE file.

package org.chromium.bone;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/** Zero-dependency host-JVM test runner for Bone's pure-Java core modules. */
public final class TestRunner {
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Test {}

    public static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError(msg);
    }

    public static void assertEquals(Object expected, Object actual, String msg) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
        }
    }

    public static void assertEquals(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + " — expected <" + expected + "> but got <" + actual + ">");
        }
    }

    public static void assertFloatEquals(float expected, float actual, float eps, String msg) {
        if (Float.isNaN(actual) || Math.abs(expected - actual) > eps) {
            throw new AssertionError(
                    msg
                            + " — expected <"
                            + expected
                            + " ± "
                            + eps
                            + "> but got <"
                            + actual
                            + ">");
        }
    }

    public static void main(String[] args) throws Exception {
        int passed = 0;
        int failed = 0;
        long startNs = System.nanoTime();
        for (String className : args) {
            Class<?> cls = Class.forName(className);
            Method[] methods = cls.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method m : methods) {
                if (!m.isAnnotationPresent(Test.class)) continue;
                m.setAccessible(true);
                try {
                    Object instance = cls.getDeclaredConstructor().newInstance();
                    m.invoke(instance);
                    passed++;
                } catch (InvocationTargetException e) {
                    failed++;
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    System.err.println("FAIL " + cls.getSimpleName() + "." + m.getName() + ": " + cause);
                    cause.printStackTrace(System.err);
                }
            }
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        System.out.println(
                "Bone core tests: "
                        + passed
                        + " passed, "
                        + failed
                        + " failed ("
                        + elapsedMs
                        + " ms)");
        if (failed > 0) System.exit(1);
    }
}
