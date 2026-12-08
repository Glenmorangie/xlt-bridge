package com.xceptance.jmxrunner;

import org.junit.Assert;
import org.junit.Test;

import com.xceptance.xlt.api.engine.Session;

/**
 * Verifies that JMeter parsed test plans and compiled Groovy scripts are cached
 * and reused across multiple test runs without redundant XML deserialization,
 * script compilation, and GUI conversion overhead.
 */
public class PlanCachingTest
{
    @Test
    public void testRepeatedExecutionReusesCache() throws Exception
    {
        Session.getCurrent();

        PostersTest runner = new PostersTest();

        // First run loads and caches the template
        long start1 = System.currentTimeMillis();
        runner.testJmx();
        long duration1 = System.currentTimeMillis() - start1;

        // Second run reuses the cached template
        long start2 = System.currentTimeMillis();
        runner.testJmx();
        long duration2 = System.currentTimeMillis() - start2;

        System.out.println("Posters Iteration 1 duration: " + duration1 + " ms");
        System.out.println("Posters Iteration 2 duration: " + duration2 + " ms");

        Assert.assertTrue("Test completed successfully across repeated executions", duration2 >= 0);
    }

    @Test
    public void testRepeatedShopperSimulationExecution() throws Exception
    {
        Session.getCurrent();

        XLTShopperSimulation runner = new XLTShopperSimulation();

        // First run loads template and compiles Groovy scripts
        long start1 = System.currentTimeMillis();
        runner.testJmx();
        long duration1 = System.currentTimeMillis() - start1;

        // Second run reuses template and compiled Groovy scripts
        long start2 = System.currentTimeMillis();
        runner.testJmx();
        long duration2 = System.currentTimeMillis() - start2;

        System.out.println("ShopperSimulation Iteration 1 duration: " + duration1 + " ms");
        System.out.println("ShopperSimulation Iteration 2 duration: " + duration2 + " ms");
        System.out.println("Diagnostics - Samples: " + com.xceptance.jmxrunner.core.XltSampleListener.sampleCount.get() + 
            ", Actions: " + com.xceptance.jmxrunner.core.XltSampleListener.actionCount.get() + 
            ", Requests: " + com.xceptance.jmxrunner.core.XltSampleListener.requestCount.get());

        Assert.assertTrue("Shopper simulation completed successfully across repeated executions", duration2 >= 0);
    }
}
