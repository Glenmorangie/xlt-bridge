package com.xceptance.jmxrunner.core;

import java.util.HashMap;
import java.util.Map;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

/**
 * An in-memory {@link PreferencesFactory} implementation that prevents Java from
 * querying the Windows Registry (Software\JavaSoft\Prefs) or writing to host preferences.
 * <p>
 * This is essential for headless test execution in sandboxed, restricted, or CI/CD environments.
 * </p>
 */
public class InMemoryPreferencesFactory implements PreferencesFactory
{
    private static final Preferences SYSTEM_ROOT = new InMemoryPreferences(null, "");
    private static final Preferences USER_ROOT = new InMemoryPreferences(null, "");

    @Override
    public Preferences systemRoot()
    {
        return SYSTEM_ROOT;
    }

    @Override
    public Preferences userRoot()
    {
        return USER_ROOT;
    }

    /**
     * In-memory implementation of {@link AbstractPreferences} stored in memory maps.
     */
    public static class InMemoryPreferences extends AbstractPreferences
    {
        private final Map<String, String> entries = new HashMap<>();
        private final Map<String, InMemoryPreferences> children = new HashMap<>();

        public InMemoryPreferences(AbstractPreferences parent, String name)
        {
            super(parent, name);
        }

        @Override
        protected void putSpi(String key, String value)
        {
            entries.put(key, value);
        }

        @Override
        protected String getSpi(String key)
        {
            return entries.get(key);
        }

        @Override
        protected void removeSpi(String key)
        {
            entries.remove(key);
        }

        @Override
        protected void removeNodeSpi() throws BackingStoreException
        {
            // no-op
        }

        @Override
        protected String[] keysSpi() throws BackingStoreException
        {
            return entries.keySet().toArray(new String[0]);
        }

        @Override
        protected String[] childrenNamesSpi() throws BackingStoreException
        {
            return children.keySet().toArray(new String[0]);
        }

        @Override
        protected AbstractPreferences childSpi(String name)
        {
            return children.computeIfAbsent(name, n -> new InMemoryPreferences(this, n));
        }

        @Override
        protected void syncSpi() throws BackingStoreException
        {
        }

        @Override
        protected void flushSpi() throws BackingStoreException
        {
        }
    }
}
