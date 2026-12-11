package com.xceptance.jmxrunner.core;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.apache.jmeter.JMeter;
import org.apache.jmeter.config.CSVDataSet;
import org.apache.jmeter.control.TransactionController;
import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.threads.AbstractThreadGroup;
import org.apache.jmeter.save.SaveService;
import org.apache.jmeter.testelement.TestElement;
import org.apache.jmeter.threads.JMeterContextService;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jmeter.util.JSR223TestElement;
import org.apache.jmeter.util.ScriptingTestElement;
import org.apache.jorphan.collections.HashTree;
import org.apache.jorphan.collections.ListedHashTree;
import org.apache.jorphan.collections.SearchByClass;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import com.github.benmanes.caffeine.cache.Cache;
import com.thoughtworks.xstream.XStream;
import com.xceptance.xlt.api.engine.Session;
import com.xceptance.xlt.api.util.XltLogger;
import com.xceptance.xlt.engine.SessionImpl;
import com.xceptance.xlt.api.tests.AbstractTestCase;
import sun.misc.Unsafe;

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
     * Cache for fully parsed, converted, and pre-configured JMeter test plan templates
     * keyed by canonical file path and last-modified timestamp.
     */
    private static final ConcurrentMap<String, HashTree> planTemplateCache = new ConcurrentHashMap<>();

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
        String jmxPath = getJmxFilePath();
        if (jmxPath == null || jmxPath.trim().isEmpty())
        {
            throw new IllegalArgumentException("JMX file path is not configured.");
        }

        // Retrieve cached pre-parsed template tree and deep-clone an isolated copy for this iteration
        HashTree testPlanTree = cloneTree(getOrLoadTemplateTree(jmxPath));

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
            Session currentSession = Session.getCurrent();
            if (currentSession != null)
            {
                currentSession.setFailed();
                if (currentSession instanceof SessionImpl)
                {
                    ((SessionImpl) currentSession).setFailReason(e);
                }
            }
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
        }

        Session session = Session.getCurrent();
        if (session.hasFailed())
        {
            Throwable failReason = null;
            if (session instanceof SessionImpl)
            {
                failReason = ((SessionImpl) session).getFailReason();
            }

            if (failReason instanceof AssertionError)
            {
                throw (AssertionError) failReason;
            }
            else if (failReason != null)
            {
                throw new AssertionError("JMeter test plan execution failed: " + failReason.getMessage(), failReason);
            }
            else
            {
                throw new AssertionError("JMeter test plan execution encountered one or more failed samples.");
            }
        }
    }

    /**
     * Retrieves or loads, converts, and pre-configures a JMeter test plan template for the given JMX path.
     * If already cached, returns the template immediately without hitting the filesystem.
     * 
     * @param jmxPath the JMX file path
     * @return the pre-configured {@link HashTree} template
     * @throws Exception if loading or conversion fails
     */
    protected static HashTree getOrLoadTemplateTree(String jmxPath) throws Exception
    {
        HashTree template = planTemplateCache.get(jmxPath);
        if (template != null)
        {
            return template;
        }

        File jmxFile = new File(jmxPath);
        if (!jmxFile.exists() || !jmxFile.isFile())
        {
            throw new FileNotFoundException("JMX test plan file not found at: " + jmxFile.getAbsolutePath());
        }

        template = getOrLoadTemplateTree(jmxFile);
        planTemplateCache.put(jmxPath, template);
        return template;
    }

    /**
     * Retrieves or loads, converts, and pre-configures a JMeter test plan template for the given JMX file.
     * The parsed structure is cached across all test threads and iterations to avoid redundant XML parsing,
     * regex processing, element conversions, and file path resolutions.
     * 
     * @param jmxFile the JMX file
     * @return the pre-configured {@link HashTree} template
     * @throws Exception if loading or conversion fails
     */
    protected static HashTree getOrLoadTemplateTree(File jmxFile) throws Exception
    {
        String cacheKey = jmxFile.getCanonicalPath() + "@" + jmxFile.lastModified();
        HashTree template = planTemplateCache.get(cacheKey);
        if (template != null)
        {
            return template;
        }

        synchronized (planTemplateCache)
        {
            template = planTemplateCache.get(cacheKey);
            if (template != null)
            {
                return template;
            }

            initJMeter();

            HashTree loadedTree = loadTestPlan(jmxFile);

            // Remove disabled elements and replace test plan GUI items, matching standard JMeter execution
            JMeter.convertSubTree(loadedTree);

            // Auto-resolve CSV Data Set Config file paths once during plan preparation
            SearchByClass<CSVDataSet> csvSearcher = new SearchByClass<>(CSVDataSet.class);
            loadedTree.traverse(csvSearcher);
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

            // Ensure all Transaction Controllers generate parent samples and include timer
            // durations so they can be mapped directly to XLT Actions with accurate timeframe alignments.
            SearchByClass<TransactionController> tcSearcher = new SearchByClass<>(TransactionController.class);
            loadedTree.traverse(tcSearcher);
            for (TransactionController tc : tcSearcher.getSearchResults())
            {
                tc.setGenerateParentSample(true);
                tc.setIncludeTimers(true);
            }

            // In load tests we do not stop immediately on errors; we accept and log errors while continuing execution.
            // Force on_sample_error to CONTINUE across all ThreadGroups dynamically in memory without touching .jmx files.
            SearchByClass<AbstractThreadGroup> tgSearcher = new SearchByClass<>(AbstractThreadGroup.class);
            loadedTree.traverse(tgSearcher);
            for (AbstractThreadGroup tg : tgSearcher.getSearchResults())
            {
                tg.setProperty(AbstractThreadGroup.ON_SAMPLE_ERROR, AbstractThreadGroup.ON_SAMPLE_ERROR_CONTINUE);
            }

            // Auto-compat legacy commons-lang imports in scripting elements to commons-lang3
            SearchByClass<ScriptingTestElement> scriptSearcher = new SearchByClass<>(ScriptingTestElement.class);
            loadedTree.traverse(scriptSearcher);
            for (ScriptingTestElement se : scriptSearcher.getSearchResults())
            {
                String script = se.getScript();
                if (script != null && script.contains("org.apache.commons.lang."))
                {
                    String updated = script.replace("org.apache.commons.lang.", "org.apache.commons.lang3.");
                    se.setScript(updated);
                    se.setProperty("script", updated);
                }
            }

            // Pre-attach our XLT listener directly to the TestPlan root of the template
            // so every cloned tree inherits it automatically without per-iteration insertion overhead.
            Object rootElement = loadedTree.getArray()[0];
            loadedTree.add(rootElement, new XltSampleListener());

            planTemplateCache.put(cacheKey, loadedTree);
            return loadedTree;
        }
    }

    /**
     * Recursively creates an independent deep clone of a JMeter {@link HashTree},
     * cloning every {@link TestElement} node key and its corresponding subtree while
     * preserving element ordering (e.g. for {@link ListedHashTree}).
     * 
     * @param sourceTree the source tree template
     * @return a completely independent, deep-cloned {@link HashTree}
     */
    private static HashTree cloneTree(HashTree sourceTree)
    {
        HashTree newTree = (sourceTree instanceof ListedHashTree) ? new ListedHashTree() : new HashTree();
        for (Object key : sourceTree.list())
        {
            Object clonedKey = (key instanceof TestElement) ? ((TestElement) key).clone() : key;
            HashTree subTree = sourceTree.getTree(key);
            if (subTree != null)
            {
                newTree.set(clonedKey, cloneTree(subTree));
            }
            else
            {
                newTree.add(clonedKey);
            }
        }
        return newTree;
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

        // Register uncaught exception handler once to capture crashes in background threads
        Thread.UncaughtExceptionHandler prevHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
        {
            System.err.println("UNCAUGHT EXCEPTION in thread \"" + t.getName() + "\":");
            e.printStackTrace();
            try
            {
                Session currentSession = Session.getCurrent();
                if (currentSession != null)
                {
                    currentSession.setFailed();
                    if (currentSession instanceof SessionImpl)
                    {
                        SessionImpl sessionImpl = (SessionImpl) currentSession;
                        if (sessionImpl.getFailReason() == null)
                        {
                            sessionImpl.setFailReason(e);
                        }
                    }
                }
            }
            catch (Throwable ignored)
            {
            }
            try
            {
                XltLogger.runTimeLogger.error("Uncaught exception in thread \"" + t.getName() + "\": " + e.getMessage(), e);
            }
            catch (Throwable ignored)
            {
            }
            if (prevHandler != null)
            {
                prevHandler.uncaughtException(t, e);
            }
        });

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

        // Install persistent cache for JSR-223 compiled scripts across iterations
        installPersistentScriptCache();

        jmeterInitialized = true;
    }

    /**
     * Installs a cache wrapper on JMeter's {@link JSR223TestElement#COMPILED_SCRIPT_CACHE}
     * that ignores {@code invalidateAll()} calls triggered by {@code testEnded()} between iterations.
     * This preserves compiled Groovy/JSR-223 scripts across the entire life of the XLT test run,
     * eliminating repetitive script compilation and dynamic class generation.
     */
    private static void installPersistentScriptCache()
    {
        try
        {
            Field cacheField = JSR223TestElement.class.getDeclaredField("COMPILED_SCRIPT_CACHE");
            cacheField.setAccessible(true);
            Cache<?, ?> origCache = (Cache<?, ?>) cacheField.get(null);
            if (origCache != null && !Proxy.isProxyClass(origCache.getClass()))
            {
                Field unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Unsafe unsafe = (Unsafe) unsafeField.get(null);

                Object base = unsafe.staticFieldBase(cacheField);
                long offset = unsafe.staticFieldOffset(cacheField);

                Cache<?, ?> proxyCache = (Cache<?, ?>) Proxy.newProxyInstance(
                    Cache.class.getClassLoader(),
                    new Class<?>[] { Cache.class },
                    (proxy, method, methodArgs) ->
                    {
                        if ("invalidateAll".equals(method.getName()))
                        {
                            // Ignore cache invalidation between iterations to preserve compiled Groovy scripts across the XLT run
                            return null;
                        }
                        try
                        {
                            return method.invoke(origCache, methodArgs);
                        }
                        catch (java.lang.reflect.InvocationTargetException ite)
                        {
                            Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                            if (cause instanceof Exception)
                            {
                                throw (Exception) cause;
                            }
                            if (cause instanceof Error)
                            {
                                throw (Error) cause;
                            }
                            throw ite;
                        }
                    }
                );

                unsafe.putObject(base, offset, proxyCache);
            }
        }
        catch (Throwable t)
        {
            LoggerFactory.getLogger(JMXTestCase.class).warn("Could not install persistent JSR223 script cache: {}", t.getMessage());
        }
    }

    /**
     * Loads the test plan from the given JMX file.
     * <p>
     * First attempts the standard {@link SaveService#loadTree(File)}. If XML parsing fails
     * (e.g. due to syntax glitches in the JMX file such as missing opening brackets in closing tags),
     * it sanitizes the XML in memory without altering the physical file on disk.
     * </p>
     * 
     * @param jmxFile the JMX file on disk
     * @return the loaded {@link HashTree}
     * @throws Exception if loading fails
     */
    private static HashTree loadTestPlan(File jmxFile) throws Exception
    {
        try
        {
            return SaveService.loadTree(jmxFile);
        }
        catch (Exception e)
        {
            LoggerFactory.getLogger(JMXTestCase.class).warn("Standard JMX loading failed for '{}' ({}); attempting in-memory sanitization...",
                jmxFile.getName(), e.getMessage());

            String content = Files.readString(jmxFile.toPath(), StandardCharsets.UTF_8);

            // Sanitize tags missing '<' on closing tags (e.g. 'XCDefaultRegexExtractor/stringProp>')
            String sanitized = content.replaceAll("([a-zA-Z0-9_.-]+)/([a-zA-Z0-9_.-]+>)", "$1</$2");

            // Upgrade legacy commons-lang packages to commons-lang3 in memory without altering the file on disk
            sanitized = sanitized.replace("org.apache.commons.lang.RandomStringUtils", "org.apache.commons.lang3.RandomStringUtils");

            Field jmxSaverField = SaveService.class.getDeclaredField("JMXSAVER");
            jmxSaverField.setAccessible(true);
            XStream jmxSaver = (XStream) jmxSaverField.get(null);

            Object scriptWrapper = jmxSaver.fromXML(sanitized);
            Field testPlanField = scriptWrapper.getClass().getDeclaredField("testPlan");
            testPlanField.setAccessible(true);
            return (HashTree) testPlanField.get(scriptWrapper);
        }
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
