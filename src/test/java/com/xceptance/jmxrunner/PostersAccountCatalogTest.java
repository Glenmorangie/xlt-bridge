package com.xceptance.jmxrunner;

import com.xceptance.jmxrunner.core.JMXTestCase;

/**
 * XLT load test case executing the Posters Account &amp; Catalog browsing JMeter test plan
 * ({@code data/jmx/posters_account_catalog.jmx}).
 */
public class PostersAccountCatalogTest extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/jmx/posters_account_catalog.jmx";
    }
}
