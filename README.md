# JMeter-to-XLT Execution Bridge

The **JMeter-to-XLT Execution Bridge** allows you to execute Apache JMeter `.jmx` test plans directly within the high-performance **Xceptance LoadTest (XLT)** framework. This bridge enables you to leverage XLT's scalable, distributed load generation, real-time reporting, and detailed Result Browser history without needing to rewrite your existing JMeter scripts.

---

## 🚀 Key Features

* **Native XLT Report Integration**: Translates JMeter HTTP Samplers into XLT `RequestData` and JMeter Transaction Controllers into XLT `ActionData`. Detailed request and response payloads (headers, cookies, body, query parameters) are recorded and rendered in the standard XLT Result Browser.
* **GC & Performance Optimized**: 
  * **Singleton Environment Initialization**: Heavy property parsing, directory structures, and classloading are initialized exactly once per JVM lifetime, maximizing throughput.
  * **Stop-The-World GC Elimination**: JVM arguments are configured to use G1GC and ignore JMeter's internal calls to `System.gc()`, resulting in **0 Full GCs** during load tests.
* **Auto-Resolving CSV Data Sets**: Automatically resolves configured paths of `CSV Data Set Config` elements by searching adjacent locations (next to JMX, inside the suite's `data/` or `config/` folders, or the root workspace).
* **Minimal Console Verbosity**: Suppresses verbose engine console logs during load tests, preventing log buffer pollution and enhancing agent CPU efficiency.

---

## 🛠️ How to Use

### 1. Structure the Test Suite
Place your `.jmx` file and any associated `.csv` data files in the `data/` directory of your XLT project:
```text
bridge/
├── classes/
├── config/
│   ├── jvmargs.cfg
│   └── project.properties
├── data/
│   ├── posters.jmx
│   └── users.csv
├── src/
└── pom.xml
```

### 2. Create the JUnit Wrapper Class
Create a test class that extends `com.xceptance.jmxrunner.JMXTestCase` and implements `getJmxFilePath()` pointing to your test plan:

```java
package com.xceptance.jmxrunner;

/**
 * Executes the Posters load test plan via the XLT bridge.
 */
public class PostersTest extends JMXTestCase
{
    @Override
    protected String getJmxFilePath()
    {
        return "data/posters.jmx";
    }
}
```
*(Note: Maintain the Allman bracing style for consistency with the rest of the project codebase).*

### 3. Configure Load Profile
Configure the active test classes and the user counts in `config/project.properties`:

```properties
# Enable the bridge test cases
com.xceptance.xlt.loadtests = PostersTest

# Define classes and concurrent user load
com.xceptance.xlt.loadtests.PostersTest.class = com.xceptance.jmxrunner.PostersTest
com.xceptance.xlt.loadtests.PostersTest.users = 10

# Set duration (in seconds)
com.xceptance.xlt.loadtests.default.measurementPeriod = 300
```

### 4. Execute the Test

For detailed instructions on running your tests locally and executing distributed load tests, please refer to the official [XLT Documentation](https://docs.xceptance.com).

---

## 📊 XLT Reports & Result Browser

Executing test plans through this bridge automatically generates standard, highly detailed XLT reports:

1. **High-Level Statistics**: Transaction throughput, error rates, agent CPU utilization, and JVM memory statistics.
2. **Transaction Analysis**: Breaks down runtimes for both parent transactions (Transaction Controllers) and child requests (Samplers).
3. **Result Browser History**: If a transaction fails or debug mode is enabled, XLT creates a complete transaction history directory:
   - Navigate to `results/<TestCase>/<User>/output/<Timestamp>/index.html`.
   - Displays interactive mockups of the HTTP responses, complete headers, request payload details, and error sources.

---

## ⚠️ Important Considerations

> [!IMPORTANT]
> **Disable Explicit Garbage Collection**
> JMeter's `StandardJMeterEngine` calls `System.gc()` when resetting or stopping the engine. During a load test, this will trigger a Full GC on every virtual user transaction iteration. Always deploy the bridge with `config/jvmargs.cfg` containing `-XX:+DisableExplicitGC`.

> [!WARNING]
> **Headless Execution**
> The bridge enforces `System.setProperty("java.awt.headless", "true")`. Test plans using GUI listeners or visual elements will run in headless mode. Remove visual reporters (e.g., View Results Tree) from your JMX files prior to load testing to avoid unnecessary heap usage.

> [!NOTE]
> **Classpath & Extensions**
> If your JMeter test plan uses third-party plugins (e.g., Custom Thread Groups, custom sampler components), you **must** register those dependencies in the suite's `pom.xml` so that Maven resolves them on the agent classpaths.
