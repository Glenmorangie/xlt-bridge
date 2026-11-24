package com.xceptance.jmxrunner;

import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.save.SaveService;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jorphan.collections.HashTree;
import org.junit.Test;
import com.xceptance.xlt.api.engine.Session;
import com.xceptance.xlt.api.engine.RequestData;
import com.xceptance.xlt.api.tests.AbstractTestCase;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * An XLT JUnit test case that serves as a bridge to run an Apache JMeter test
 * plan (.jmx file)
 * inside the Xceptance LoadTest (XLT) 10 framework.
 */
public abstract class JMXTestCase extends AbstractTestCase
{
    /**
     * A thread-safe global flag to track whether the JMeter environment and configurations
     * have been fully initialized inside the current JVM.
     */
    private static boolean jmeterInitialized = false;

    /**
     * Returns the path to the JMX test plan file to execute.
     * Must be implemented by concrete subclasses.
     */
    protected abstract String getJmxFilePath();

    /**
     * Executes the configured JMeter JMX test plan and bridges its execution
     * metrics to XLT.
     * 
     * @throws Exception if any initialization, loading, or execution error occurs
     */
    @Test
    public void testJmx() throws Exception
    {
        // Register uncaught exception handler to capture crashes in background threads
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
        {
            System.err.println("UNCAUGHT EXCEPTION in thread \"" + t.getName() + "\":");
            e.printStackTrace();
        });

        // Read JMX file path dynamically
        String jmxPath = getJmxFilePath();
        if (jmxPath == null || jmxPath.trim().isEmpty())
        {
            throw new IllegalArgumentException("JMX file path is not configured.");
        }

        File jmxFile = new File(jmxPath);
        if (!jmxFile.exists() || !jmxFile.isFile())
        {
            throw new FileNotFoundException("JMX test plan file not found at: " + jmxFile.getAbsolutePath());
        }

        initJMeter();

        HashTree testPlanTree = SaveService.loadTree(jmxFile);

        // Auto-resolve CSV Data Set Config file paths to ensure correct loading on all agents
        org.apache.jorphan.collections.SearchByClass<org.apache.jmeter.config.CSVDataSet> csvSearcher = new org.apache.jorphan.collections.SearchByClass<>(
                org.apache.jmeter.config.CSVDataSet.class);
        testPlanTree.traverse(csvSearcher);
        for (org.apache.jmeter.config.CSVDataSet csv : csvSearcher.getSearchResults())
        {
            String filename = csv.getPropertyAsString("filename");
            if (filename != null && !filename.trim().isEmpty())
            {
                File csvFile = new File(filename);
                String baseName = csvFile.getName();
                
                File candidate = new File(filename);
                
                if (!candidate.exists() && jmxFile.getParentFile() != null)
                {
                    candidate = new File(jmxFile.getParentFile(), filename);
                }
                if (!candidate.exists() && jmxFile.getParentFile() != null)
                {
                    candidate = new File(jmxFile.getParentFile(), baseName);
                }
                if (!candidate.exists())
                {
                    candidate = new File("data", filename);
                }
                if (!candidate.exists())
                {
                    candidate = new File("data", baseName);
                }
                if (!candidate.exists())
                {
                    candidate = new File("config", filename);
                }
                if (!candidate.exists())
                {
                    candidate = new File("config", baseName);
                }
                if (!candidate.exists())
                {
                    candidate = new File(baseName);
                }

                csv.setProperty("filename", candidate.getAbsolutePath());
            }
        }

        // Create a queue to gather metrics thread-safely
        Queue<RequestData> metricsQueue = new ConcurrentLinkedQueue<>();

        // Inject our XLT listener into the test plan tree to capture samplers results
        XltSampleListener xltListener = new XltSampleListener(metricsQueue);

        // In JMeter HashTree structure, the first key at root is the TestPlan element.
        // We add our listener as a child of the TestPlan so it receives events for all
        // samplers.
        Object rootElement = testPlanTree.getArray()[0];
        testPlanTree.add(rootElement, xltListener);

        // Ensure all Transaction Controllers generate parent samples and include timer
        // durations so they can be mapped directly to XLT Actions with accurate timeframe alignments.
        org.apache.jorphan.collections.SearchByClass<org.apache.jmeter.control.TransactionController> tcSearcher = new org.apache.jorphan.collections.SearchByClass<>(
                org.apache.jmeter.control.TransactionController.class);
        testPlanTree.traverse(tcSearcher);
        for (org.apache.jmeter.control.TransactionController tc : tcSearcher.getSearchResults())
        {
            tc.setGenerateParentSample(true);
            tc.setIncludeTimers(true);
        }

        StandardJMeterEngine jmeter = new StandardJMeterEngine();
        jmeter.configure(testPlanTree);

        try
        {
            jmeter.run();
        }
        catch (Throwable e)
        {
            System.err.println("Exception during JMX execution: " + e.getMessage());
            e.printStackTrace();
            Session.getCurrent().setFailed();
            throw new RuntimeException(e);
        }
        finally
        {
            try
            {
                jmeter.reset();
            }
            catch (Throwable t)
            {
                System.err.println("Error resetting JMeter engine: " + t.getMessage());
            }
            try
            {
                org.apache.jmeter.threads.JMeterContextService.endTest();
            }
            catch (Throwable t)
            {
                System.err.println("Error ending JMeter context: " + t.getMessage());
            }

            // Clean up resources; metrics have been logged to XLT in real-time
            metricsQueue.clear();
        }
    }

    /**
     * Initializes the Apache JMeter environment using properties files extracted
     * dynamically from classpath JAR resources to keep the project self-contained.
     * 
     * @throws Exception if configuration extraction or loading fails
     */
    private synchronized void initJMeter() throws Exception
    {
        if (jmeterInitialized)
        {
            return;
        }

        File jmeterHome = new File("target/jmeter");
        File binDir = new File(jmeterHome, "bin");

        // Ensure target directories exist
        if (!binDir.exists())
        {
            binDir.mkdirs();
        }

        // Extract required JMeter properties from package resources into target bin
        // folder
        extractResource("/bin/jmeter.properties", new File(binDir, "jmeter.properties"));
        extractResource("/bin/saveservice.properties", new File(binDir, "saveservice.properties"));
        extractResource("/bin/upgrade.properties", new File(binDir, "upgrade.properties"));

        // Initialize JMeter configuration paths
        JMeterUtils.setJMeterHome(jmeterHome.getAbsolutePath());
        JMeterUtils.loadJMeterProperties(new File(binDir, "jmeter.properties").getAbsolutePath());

        // Ensure headless mode execution (disables GUI components)
        System.setProperty("java.awt.headless", "true");

        // Set locale to English for consistent parsing and logging
        JMeterUtils.initLocale();

        // Load JMX XML converters list
        SaveService.loadProperties();

        jmeterInitialized = true;
    }

    /**
     * Extracts a file from classpath resources and writes it to the local
     * filesystem.
     * 
     * @param resourcePath the source resource path on the classpath
     * @param targetFile   the target file on the local filesystem
     * @throws Exception if resource extraction fails
     */
    private void extractResource(String resourcePath, File targetFile) throws Exception {
        if (targetFile.exists() && targetFile.length() > 0) {
            return; // Optimize runtime by skipping already extracted files
        }

        try (InputStream in = JMXTestCase.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                // Try classloader lookup fallback
                String alternatePath = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
                try (InputStream altIn = JMXTestCase.class.getClassLoader().getResourceAsStream(alternatePath)) {
                    if (altIn == null) {
                        throw new FileNotFoundException(
                                "Required JMeter resource not found in classpath: " + resourcePath);
                    }
                    writeFile(altIn, targetFile);
                }
            } else {
                writeFile(in, targetFile);
            }
        }
    }

    /**
     * Helper method to write an input stream to a file.
     * 
     * @param in         the input stream
     * @param targetFile the target file
     * @throws Exception if writing fails
     */
    private void writeFile(InputStream in, File targetFile) throws Exception {
        try (FileOutputStream out = new FileOutputStream(targetFile)) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = in.read(buffer)) != -1) {
                out.write(buffer, 0, length);
            }
        }
    }
}
