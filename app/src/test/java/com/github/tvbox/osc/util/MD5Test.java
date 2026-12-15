package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** 复审 2026-12-15 配置高 #3：静态 MessageDigest 并发竞态 + encode(null) NPE。 */
public class MD5Test {

    @Test
    public void encodeKnownVectorsAndNull() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", MD5.encode(""));
        assertEquals("900150983cd24fb0d6963f7d28e17f72", MD5.encode("abc"));
        assertNull(MD5.encode(null));
    }

    @Test
    public void string2MD5KnownVectorAndEmpty() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", MD5.string2MD5("abc"));
        assertNull(MD5.string2MD5(null));
        assertNull(MD5.string2MD5(""));
    }

    @Test
    public void concurrentEncodeAndString2MD5StayCorrect() throws Exception {
        final String[] inputs = {
                "https://example.com/config.json",
                "https://example.com/spider.jar",
                "category_child_source#home",
                "abcdefghijklmnopqrstuvwxyz"
        };
        final String[] expected = new String[inputs.length];
        for (int i = 0; i < inputs.length; i++) expected[i] = MD5.encode(inputs[i]);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int round = 0; round < 200; round++) {
                futures.add(pool.submit(new Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        for (int i = 0; i < inputs.length; i++) {
                            if (!expected[i].equals(MD5.encode(inputs[i]))) return false;
                            if (!expected[i].equals(MD5.string2MD5(inputs[i]))) return false;
                        }
                        return true;
                    }
                }));
            }
            for (Future<Boolean> f : futures) assertEquals(Boolean.TRUE, f.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
