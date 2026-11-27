package com.xceptance.jmxrunner.core;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.Thread.UncaughtExceptionHandler;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.apache.jmeter.JMeter;
import org.apache.jmeter.config.CSVDataSet;
import org.apache.jmeter.control.TransactionController;
import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.save.SaveService;
import org.apache.jmeter.threads.JMeterContextService;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jorphan.collections.HashTree;
import org.apache.jorphan.collections.SearchByClass;
import org.junit.Test;

import com.xceptance.xlt.api.engine.RequestData;
import com.xceptance.xlt.api.engine.Session;
import com.xceptance.xlt.api.tests.AbstractTestCase;

/**
 * An abstract base test case that bridges Apache JMeter test plans (.jmx files)
 * into the Xceptance LoadTest (XLT) framework.
 * <p>
 * Subclasses define the path to their respective JMX file via {@link #getJmxFilePath()}
 * and can be executed both as standard JUnit tests and as XLT load test cases.
 * </p>
 */
public abstract class JMXTestCase extends AbstractTestCase
{
    static
    {
        // Enforce in-memory preferences to prevent Windows registry access failures in headless/sandboxed mode
        if (System.getProperty("java.util.prefs.PreferencesFactory") == null)
        {
            System.setProperty("java.util.prefs.PreferencesFactory", InMemoryPreferencesFactory.class.getName());
        }
    }

    /**
     * A thread-safe global flag to track whether the JMeter environment and configurations
     * have been fully initialized inside the current JVM.
     */
    private static boolean jmeterInitialized = false;

    /**
     * Returns the path to the JMX test plan file to execute.
     * Must be implemented by concrete test subclasses.
     * 
     * @return relative or absolute path to the .jmx test plan file
     */
    protected abstract String getJmxFilePath();

    /**
     * Executes the configured JMeter JMX test plan and bridges its execution
     * metrics to XLT in real-time.
     * 
     * @throws Exception if any initialization, loading, or execution error occurs
     */
    @Test
    public void testJmx() throws Exception
    {
        // Register uncaught exception handler to capture crashes in background threads
        UncaughtExceptionHandler originalHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
        {
            System.err.println("UNCAUGHT EXCEPTION in thread \"" + t.getName() + "\":");
            e.printStackTrace();
        });

        try
        {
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

            // Remove disabled elements and replace test plan GUI items, matching standard JMeter execution
            JMeter.convertSubTree(testPlanTree);

            // Auto-resolve CSV Data Set Config file paths to ensure correct loading on all agents
            SearchByClass<CSVDataSet> csvSearcher = new SearchByClass<>(CSVDataSet.class);
            testPlanTree.traverse(csvSearcher);
            for (CSVDataSet csv : csvSearcher.getSearchResults())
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
                        candidate = new File("data/csv", filename);
                    }
                    if (!candidate.exists())
                    {
                        candidate = new File("data/csv", baseName);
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
            // We add our listener as a child of the TestPlan so it receives events for all samplers.
            Object rootElement = testPlanTree.getArray()[0];
            testPlanTree.add(rootElement, xltListener);

            // Ensure all Transaction Controllers generate parent samples and include timer
            // durations so they can be mapped directly to XLT Actions with accurate timeframe alignments.
            SearchByClass<TransactionController> tcSearcher = new SearchByClass<>(TransactionController.class);
            testPlanTree.traverse(tcSearcher);
            for (TransactionController tc : tcSearcher.getSearchResults())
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
                    JMeterContextService.endTest();
                }
                catch (Throwable t)
                {
                    System.err.println("Error ending JMeter context: " + t.getMessage());
                }

                // Clean up resources; metrics have been logged to XLT in real-time
                metricsQueue.clear();
            }
        }
        finally
        {
            Thread.setDefaultUncaughtExceptionHandler(originalHandler);
        }
    }

    /**
     * Initializes the Apache JMeter environment using properties files extracted
     * dynamically from classpath JAR resources to keep the project self-contained.
     * 
     * @throws Exception if configuration extraction or loading fails
     */
    private static synchronized void initJMeter() throws Exception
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

        // Extract required JMeter properties from package resources into target bin folder
        extractResource("/bin/jmeter.properties", new File(binDir, "jmeter.properties"));
        extractResource("/bin/saveservice.properties", new File(binDir, "saveservice.properties"));
        extractResource("/bin/upgrade.properties", new File(binDir, "upgrade.properties"));

        // Initialize JMeter configuration paths
        JMeterUtils.setJMeterHome(jmeterHome.getAbsolutePath());
        JMeterUtils.loadJMeterProperties(new File(binDir, "jmeter.properties").getAbsolutePath());

        // Ensure Rhino is used for __javaScript and JSR-223 JavaScript on modern JDKs
        JMeterUtils.setProperty("javascript.use_rhino", "true");

        // Ensure headless mode execution (disables GUI components)
        System.setProperty("java.awt.headless", "true");

        // Set locale to English for consistent parsing and logging
        Locale.setDefault(Locale.ENGLISH);
        JMeterUtils.setLocale(Locale.ENGLISH);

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
     * @throws IOException if resource extraction fails
     */
    private static void extractResource(String resourcePath, File targetFile) throws IOException
    {
        if (targetFile.getParentFile() != null && !targetFile.getParentFile().exists())
        {
            targetFile.getParentFile().mkdirs();
        }

        try (InputStream in = JMXTestCase.class.getResourceAsStream(resourcePath))
        {
            if (in != null)
            {
                Files.copy(in, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return;
            }
        }

        // Try classloader lookup fallback
        String alternatePath = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        ClassLoader cl = JMXTestCase.class.getClassLoader();
        InputStream altIn = (cl != null) ? cl.getResourceAsStream(alternatePath) : ClassLoader.getSystemResourceAsStream(alternatePath);
        if (altIn == null)
        {
            throw new FileNotFoundException("Required JMeter resource not found in classpath: " + resourcePath);
        }
        try (altIn)
        {
            Files.copy(altIn, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
