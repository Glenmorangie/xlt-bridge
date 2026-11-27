package com.xceptance.jmxrunner.core;

import java.util.Collection;

/**
 * Native Groovy extension module providing property accessors for Java collections
 * in Groovy and JSR-223 scripts (e.g. enabling 'arr.size' and 'arr.length' natively without parentheses).
 */
public class GroovyCollectionExtension
{
    /**
     * Provides native 'collection.size' property access in Groovy.
     * 
     * @param self the collection
     * @return the number of elements in the collection
     */
    public static int getSize(Collection<?> self)
    {
        return self.size();
    }

    /**
     * Provides native 'collection.length' property access for scripts originating from JavaScript.
     * 
     * @param self the collection
     * @return the number of elements in the collection
     */
    public static int getLength(Collection<?> self)
    {
        return self.size();
    }
}
