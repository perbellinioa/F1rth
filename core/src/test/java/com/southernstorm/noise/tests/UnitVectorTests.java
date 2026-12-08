package com.southernstorm.noise.tests;
import java.io.InputStream;
import org.junit.Assert;
import org.junit.Test;
/** Vendored test fixture from noise-c commit 5d0a74760320e5486ced302e36ccad91606aac43. */
public class UnitVectorTests {
    @Test public void testBasicVector() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/noise-c-basic.txt")) {
            Assert.assertNotNull(stream);
            VectorTests tests = new VectorTests(); tests.processInputStream(stream);
            Assert.assertEquals(0, tests.getFailed());
            Assert.assertTrue(tests.getTotal() - tests.getSkipped() > 0);
        }
    }
}
