package com.xceptance.jmxrunner;

import com.xceptance.jmxrunner.core.JMXTestCase;

/**
 * XLT load test case executing the XLT Shopper Simulation JMeter test plan
 * ({@code data/jmx/XLTShopperSimulation.jmx}).
 */
public class XLTShopperSimulation extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/jmx/XLTShopperSimulation.jmx";
    }
}

