package com.xceptance.jmxrunner.core;

import java.io.Serializable;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import org.apache.jmeter.samplers.SampleEvent;
import org.apache.jmeter.samplers.SampleListener;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.reporters.AbstractListenerElement;
import org.htmlunit.HttpMethod;
import org.htmlunit.WebRequest;
import org.htmlunit.WebResponse;
import org.htmlunit.WebResponseData;
import org.htmlunit.util.NameValuePair;

import com.xceptance.xlt.api.engine.ActionData;
import com.xceptance.xlt.api.engine.RequestData;
import com.xceptance.xlt.engine.SessionImpl;
import com.xceptance.xlt.engine.resultbrowser.RequestHistory;

/**
 * A custom JMeter listener implementing {@link SampleListener} that acts as a bridge
 * to translate and log JMeter execution results as native XLT metrics and Result Browser entries.
 */
public class XltSampleListener extends AbstractListenerElement implements SampleListener, Serializable
{
    /**
     * Serial version UID for serialization compatibility.
     */
    private static final long serialVersionUID = 1L;

    /**
     * A shared, static queue to hold metrics data when instances are cloned.
     */
    private static volatile Queue<RequestData> sharedQueue;

    /**
     * The local instance queue to hold metrics data.
     */
    private transient Queue<RequestData> queue;

    /**
     * Default constructor for JMeter engine deserialization and instantiation.
     */
    public XltSampleListener()
    {
        super();
    }

    /**
     * Constructs the listener and registers the specified metrics queue.
     * 
     * @param queue the queue to record request metrics
     */
    public XltSampleListener(Queue<RequestData> queue)
    {
        this.queue = queue;
        sharedQueue = queue;
    }

    /**
     * Registers a shared metrics queue for cloned instances of this listener.
     * 
     * @param queue the queue to share across cloned listener instances
     */
    public static void setSharedQueue(Queue<RequestData> queue)
    {
        sharedQueue = queue;
    }

    /**
     * Retrieves the active queue to report metrics, falling back to the shared queue if needed.
     * 
     * @return the active metrics queue
     */
    private Queue<RequestData> getQueue()
    {
        return queue != null ? queue : sharedQueue;
    }

    /**
     * Clones this listener instance, maintaining a reference to the active queue.
     * 
     * @return the cloned listener instance
     */
    @Override
    public Object clone()
    {
        XltSampleListener clone = (XltSampleListener) super.clone();
        clone.queue = this.queue;
        return clone;
    }

    /**
     * Callback invoked by JMeter when a sample is completed.
     * 
     * @param event the sample event containing the result details
     */
    @Override
    public void sampleOccurred(SampleEvent event)
    {
        SampleResult result = event.getResult();
        if (result == null)
        {
            return;
        }
        processResult(result);
    }

    /**
     * Processes a single SampleResult, dynamically mapping it to an XLT Action
     * or forwarding it to sub-results processing.
     * 
     * @param result the JMeter sample result to process
     */
    private void processResult(SampleResult result)
    {
        // Check if the result has no URL (non-HTTP request like transaction controllers or script samplers)
        if (result.getUrlAsString() == null || result.getUrlAsString().trim().isEmpty())
        {
            SampleResult[] subResults = result.getSubResults();
            // If it has child results, treat it as a Transaction Controller action
            if (subResults != null && subResults.length > 0)
            {
                String actionName = result.getSampleLabel();
                if (actionName == null || actionName.trim().isEmpty())
                {
                    actionName = "Transaction";
                }

                // Log the action data record with correct historical timestamps
                ActionData actionData = new ActionData(actionName);
                actionData.setTime(result.getStartTime());
                actionData.setRunTime((int) result.getTime());
                actionData.setFailed(!result.isSuccessful());

                try
                {
                    com.xceptance.xlt.api.engine.Session.getCurrent().getDataManager().logDataRecord(actionData);
                }
                catch (Throwable t)
                {
                    System.err.println("Error logging ActionData: " + t.getMessage());
                }

                // Process child results under this action name (accumulate requests in RequestHistory)
                for (SampleResult subResult : subResults)
                {
                    processChildResult(subResult, actionName);
                }

                // Register the action in RequestHistory (flushes and associates accumulated requests with this action)
                try
                {
                    SessionImpl session = (SessionImpl) com.xceptance.xlt.api.engine.Session.getCurrent();
                    RequestHistory requestHistory = session.getRequestHistory();
                    if (requestHistory != null)
                    {
                        requestHistory.add(actionName);
                    }
                }
                catch (Throwable t)
                {
                    System.err.println("Error registering action in RequestHistory: " + t.getMessage());
                }
            }
            // If it has no URL and no sub-results, it is a script sampler and we skip it.
            return;
        }

        // If it has a URL, this is a standalone HTTP sampler
        String actionName = result.getSampleLabel();
        if (actionName == null || actionName.trim().isEmpty())
        {
            actionName = "HTTP Action";
        }

        // Log the action data record with correct historical timestamps
        ActionData actionData = new ActionData(actionName);
        actionData.setTime(result.getStartTime());
        actionData.setRunTime((int) result.getTime());
        actionData.setFailed(!result.isSuccessful());

        try
        {
            com.xceptance.xlt.api.engine.Session.getCurrent().getDataManager().logDataRecord(actionData);
        }
        catch (Throwable t)
        {
            System.err.println("Error logging ActionData: " + t.getMessage());
        }

        // Log the request and process any resource sub-results (accumulate requests in RequestHistory)
        processRequest(result, actionName);

        SampleResult[] subResults = result.getSubResults();
        if (subResults != null)
        {
            for (SampleResult subResult : subResults)
            {
                processChildResult(subResult, actionName);
            }
        }

        // Register the action in RequestHistory (flushes and associates accumulated requests with this action)
        try
        {
            SessionImpl session = (SessionImpl) com.xceptance.xlt.api.engine.Session.getCurrent();
            RequestHistory requestHistory = session.getRequestHistory();
            if (requestHistory != null)
            {
                requestHistory.add(actionName);
            }
        }
        catch (Throwable t)
        {
            System.err.println("Error registering action in RequestHistory: " + t.getMessage());
        }
    }

    /**
     * Recursively processes child/sub-results of a parent sampler under the given XLT action context.
     * 
     * @param result     the child sample result to process
     * @param actionName the name of the parent XLT action
     */
    private void processChildResult(SampleResult result, String actionName)
    {
        // If this child result is an HTTP request (has URL), process and log it
        if (result.getUrlAsString() != null && !result.getUrlAsString().trim().isEmpty())
        {
            processRequest(result, actionName);
        }

        // Recursively process any nested sub-results
        SampleResult[] subResults = result.getSubResults();
        if (subResults != null)
        {
            for (SampleResult subResult : subResults)
            {
                processChildResult(subResult, actionName);
            }
        }
    }

    /**
     * Maps a JMeter SampleResult to XLT RequestData and logs it, then registers it in the
     * Result Browser's request history.
     * 
     * @param result     the completed sample result
     * @param actionName the associated parent action name
     */
    private void processRequest(SampleResult result, String actionName)
    {
        // Create standard XLT RequestData
        RequestData requestData = new RequestData(result.getSampleLabel());

        // Map timestamps and runtimes
        requestData.setTime(result.getStartTime());
        requestData.setRunTime(result.getTime());
        requestData.setFailed(!result.isSuccessful());

        // Parse response code cleanly
        try
        {
            String codeStr = result.getResponseCode();
            if (codeStr != null && !codeStr.trim().isEmpty())
            {
                requestData.setResponseCode(Integer.parseInt(codeStr.trim()));
            }
            else
            {
                requestData.setResponseCode(result.isSuccessful() ? 200 : 500);
            }
        }
        catch (NumberFormatException e)
        {
            requestData.setResponseCode(result.isSuccessful() ? 200 : 500);
        }

        // Set URL details
        requestData.setUrl(result.getUrlAsString());

        // Set request/response payload size
        requestData.setBytesReceived((int) result.getBytesAsLong());
        requestData.setBytesSent((int) result.getSentBytes());

        // Log the metrics record directly in real-time
        try
        {
            com.xceptance.xlt.api.engine.Session.getCurrent().getDataManager().logDataRecord(requestData);
        }
        catch (Throwable t)
        {
            System.err.println("Error logging RequestData: " + t.getMessage());
        }

        // Add request/response details to XLT's Result Browser history
        addToRequestHistory(result, requestData, actionName);

        // Queue the request data to be logged by the main XLT thread (retained as backup)
        Queue<RequestData> q = getQueue();
        if (q != null)
        {
            q.offer(requestData);
        }
    }

    /**
     * Adds the detailed request and response payload information of a sampler to the XLT
     * Result Browser's request history.
     * 
     * @param result      the JMeter sampler result
     * @param requestData the mapped XLT RequestData
     * @param actionName  the associated parent action name
     */
    private void addToRequestHistory(SampleResult result, RequestData requestData, String actionName)
    {
        try
        {
            SessionImpl session = (SessionImpl) com.xceptance.xlt.api.engine.Session.getCurrent();
            RequestHistory requestHistory = session.getRequestHistory();
            if (requestHistory == null)
            {
                return;
            }

            String urlStr = result.getUrlAsString();
            if (urlStr == null || urlStr.trim().isEmpty())
            {
                return;
            }

            URL url = new URL(urlStr);

            String methodStr = "GET";
            if (result instanceof org.apache.jmeter.protocol.http.sampler.HTTPSampleResult)
            {
                methodStr = ((org.apache.jmeter.protocol.http.sampler.HTTPSampleResult) result).getHTTPMethod();
            }
            if (methodStr == null || methodStr.trim().isEmpty())
            {
                methodStr = "GET";
            }
            HttpMethod method = HttpMethod.valueOf(methodStr.toUpperCase());

            WebRequest webRequest = new WebRequest(url, method);

            // Populate request headers if available
            String reqHeadersStr = result.getRequestHeaders();
            if (reqHeadersStr != null)
            {
                String[] lines = reqHeadersStr.split("\\r?\\n");
                for (String line : lines)
                {
                    int idx = line.indexOf(':');
                    if (idx > 0)
                    {
                        String name = line.substring(0, idx).trim();
                        String value = line.substring(idx + 1).trim();
                        webRequest.setAdditionalHeader(name, value);
                    }
                }
            }

            // Construct WebResponseData
            byte[] body = result.getResponseData();
            if (body == null)
            {
                body = new byte[0];
            }
            int statusCode = requestData.getResponseCode();
            String statusMessage = result.getResponseMessage();
            if (statusMessage == null || statusMessage.trim().isEmpty())
            {
                statusMessage = "OK";
            }

            List<NameValuePair> headersList = new ArrayList<>();
            String headersStr = result.getResponseHeaders();
            if (headersStr != null)
            {
                String[] lines = headersStr.split("\\r?\\n");
                for (String line : lines)
                {
                    int idx = line.indexOf(':');
                    if (idx > 0)
                    {
                        String name = line.substring(0, idx).trim();
                        String value = line.substring(idx + 1).trim();
                        // Skip Content-Encoding and Content-Length since JMeter provides already-decompressed body bytes
                        if (name.equalsIgnoreCase("Content-Encoding") || name.equalsIgnoreCase("Content-Length"))
                        {
                            continue;
                        }
                        headersList.add(new NameValuePair(name, value));
                    }
                }
            }

            WebResponseData responseData = new WebResponseData(
                body,
                statusCode,
                statusMessage,
                headersList
            );

            WebResponse webResponse = new WebResponse(
                responseData,
                webRequest,
                result.getTime()
            );

            requestHistory.add(actionName, webRequest, webResponse, requestData);
        }
        catch (Throwable t)
        {
            System.err.println("Error adding request to XLT RequestHistory: " + t.getMessage());
            t.printStackTrace();
        }
    }

    /**
     * Callback invoked by JMeter when a sample starts. (Not used by this bridge).
     * 
     * @param event the sample event
     */
    @Override
    public void sampleStarted(SampleEvent event)
    {
        // Not used
    }

    /**
     * Callback invoked by JMeter when a sample stops. (Not used by this bridge).
     * 
     * @param event the sample event
     */
    @Override
    public void sampleStopped(SampleEvent event)
    {
        // Not used
    }
}
