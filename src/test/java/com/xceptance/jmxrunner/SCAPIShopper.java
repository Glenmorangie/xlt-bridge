package com.xceptance.jmxrunner;

import com.xceptance.jmxrunner.core.JMXTestCase;

/**
 * XLT load test case executing the SCAPI Shopper simulation JMeter test plan
 * ({@code data/jmx/SCAPIShopper_sim.jmx}).
 */
public class SCAPIShopper extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/jmx/SCAPIShopper_sim.jmx";
    }
}
