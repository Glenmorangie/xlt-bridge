package com.xceptance.jmxrunner;

import com.xceptance.jmxrunner.core.JMXTestCase;

/**
 * XLT load test case executing the Posters sample store JMeter test plan
 * ({@code data/jmx/posters.jmx}).
 */
public class PostersTest extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/jmx/posters.jmx";
    }
}
