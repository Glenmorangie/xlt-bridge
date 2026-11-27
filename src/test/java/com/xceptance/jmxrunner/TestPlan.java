package com.xceptance.jmxrunner;

import com.xceptance.jmxrunner.core.JMXTestCase;

/**
 * XLT load test case executing the generic Test Plan JMeter test plan
 * ({@code data/jmx/Test Plan.jmx}).
 */
public class TestPlan extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/jmx/Test Plan.jmx";
    }
}
