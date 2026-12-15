package de.soderer.restclient.worker;

import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import javax.net.ssl.TrustManager;

import de.soderer.network.HttpRequest;
import de.soderer.network.HttpResponse;
import de.soderer.network.HttpUtilities;
import de.soderer.network.HttpVersion;
import de.soderer.restclient.ipversion.IpVersionEnforcement;
import de.soderer.restclient.ipversion.IpVersionMode;
import de.soderer.utilities.LangResources;
import de.soderer.restclient.helper.RandomParameterResolver;
import de.soderer.utilities.worker.WorkerParentSimple;
import de.soderer.utilities.worker.WorkerSimple;

/**
 * Worker executing one HTTP request, used for the single "Send request" execution, the OpenAPI download,
 * the command line mode and each run of the worker pool load test.
 *
 * <p>
 * The request is copied from a template on construction, resolving all random parameter placeholders
 * ({@code ${rnd:...}}, see {@link RandomParameterResolver}) with fresh values, so every worker instance sends
 * its own variant of the request.
 * </p>
 */
public class ExecuteHttpRequestWorker extends WorkerSimple<HttpResponse> {
	private final HttpRequest httpRequest;
	private final Proxy proxy;
	private final TrustManager trustManager;
	private final boolean deactivateHostnameVerification;
	private final IpVersionMode ipVersionMode;
	private final RandomParameterResolver randomParameterResolver = new RandomParameterResolver();

	/**
	 * Creates the worker with a copy of the request template.
	 *
	 * @param parent parent receiving progress signals, or null for none
	 * @param httpRequestTemplate request to copy; random parameter placeholders are resolved in the copy
	 * @param proxy proxy to use, {@link Proxy#NO_PROXY} for a direct connection, or null for the default
	 * @param trustManager trust manager for TLS connections, or null for the default
	 * @param deactivateHostnameVerification true to skip the TLS hostname (CN) verification
	 * @throws Exception if a random parameter placeholder is invalid, or if the template uses a request body
	 *         stream, a download stream or a download file, which cannot be shared by several runs
	 */
	public ExecuteHttpRequestWorker(final WorkerParentSimple parent, final HttpRequest httpRequestTemplate, final Proxy proxy, final TrustManager trustManager, final boolean deactivateHostnameVerification) throws Exception {
		this(parent, httpRequestTemplate, proxy, trustManager, deactivateHostnameVerification, IpVersionMode.AUTO);
	}

	/**
	 * Creates the worker with a copy of the request template, enforcing an IP version for the connection.
	 *
	 * @param parent parent receiving progress signals, or null for none
	 * @param httpRequestTemplate request to copy; random parameter placeholders are resolved in the copy
	 * @param proxy proxy to use, {@link Proxy#NO_PROXY} for a direct connection, or null for the default
	 * @param trustManager trust manager for TLS connections, or null for the default
	 * @param deactivateHostnameVerification true to skip the TLS hostname (CN) verification
	 * @param ipVersionMode IP version to use for the connection (with a proxy: for the connection to the proxy),
	 *        null or {@link IpVersionMode#AUTO} for no restriction
	 * @throws Exception if a random parameter placeholder is invalid, if the template uses a request body
	 *         stream, a download stream or a download file, which cannot be shared by several runs, or if the
	 *         IP version cannot be enforced (resolver not installed, or an IP address literal of the other
	 *         IP version in the URL)
	 */
	public ExecuteHttpRequestWorker(final WorkerParentSimple parent, final HttpRequest httpRequestTemplate, final Proxy proxy, final TrustManager trustManager, final boolean deactivateHostnameVerification, final IpVersionMode ipVersionMode) throws Exception {
		super(parent);

		// Fail before anything is sent, instead of silently connecting with the wrong IP version
		IpVersionEnforcement.checkAvailable(ipVersionMode);

		this.proxy = proxy;
		this.trustManager = trustManager;
		this.deactivateHostnameVerification = deactivateHostnameVerification;
		this.ipVersionMode = ipVersionMode == null ? IpVersionMode.AUTO : ipVersionMode;

		httpRequest = new HttpRequest(httpRequestTemplate.getRequestMethod(), randomParameterResolver.resolve(httpRequestTemplate.getUrl()));

		for (final Entry<String, String> entry : httpRequestTemplate.getHeaders().entrySet()) {
			httpRequest.addHeader(randomParameterResolver.resolve(entry.getKey()), randomParameterResolver.resolve(entry.getValue()));
		}

		for (final Entry<String, List<Object>> entry : httpRequestTemplate.getUrlParameters().entrySet()) {
			for (final Object value : entry.getValue()) {
				if (value != null && value instanceof String) {
					httpRequest.addUrlParameter(randomParameterResolver.resolve(entry.getKey()), randomParameterResolver.resolve((String) value));
				} else {
					httpRequest.addUrlParameter(randomParameterResolver.resolve(entry.getKey()), value);
				}
			}
		}

		for (final Entry<String, List<Object>> entry : httpRequestTemplate.getPostParameters().entrySet()) {
			for (final Object value : entry.getValue()) {
				if (value != null && value instanceof String) {
					httpRequest.addPostParameter(randomParameterResolver.resolve(entry.getKey()), randomParameterResolver.resolve((String) value));
				} else {
					httpRequest.addPostParameter(randomParameterResolver.resolve(entry.getKey()), value);
				}
			}
		}

		if (httpRequestTemplate.getRequestBody() != null) {
			httpRequest.setRequestBody(randomParameterResolver.resolve(httpRequestTemplate.getRequestBody()));
		}

		for (final Entry<String, String> entry : httpRequestTemplate.getCookieData().entrySet()) {
			httpRequest.addCookieData(randomParameterResolver.resolve(entry.getKey()), randomParameterResolver.resolve(entry.getValue()));
		}

		for (final HttpRequest.UploadFileAttachment uploadFileAttachment : httpRequestTemplate.getUploadFileAttachments()) {
			httpRequest.addUploadFileData(
					randomParameterResolver.resolve(uploadFileAttachment.getHtmlInputName()),
					randomParameterResolver.resolve(uploadFileAttachment.getFileName()),
					uploadFileAttachment.getData());
		}

		httpRequest.setMaxRedirects(httpRequestTemplate.getMaxRedirects());
		httpRequest.setConnectionTimeoutMillis(httpRequestTemplate.getConnectTimeoutMillis());
		httpRequest.setReadTimeoutMillis(httpRequestTemplate.getReadTimeoutMillis());
		httpRequest.setEncoding(httpRequestTemplate.getEncoding());
		httpRequest.setHttpVersion(httpRequestTemplate.getHttpVersion());

		if (this.ipVersionMode != IpVersionMode.AUTO) {
			IpVersionEnforcement.checkUrlHost(httpRequest.getUrl(), this.ipVersionMode);

			// The JVM keeps idle keep-alive connections per host and port only, regardless of their IP version.
			// Closing the connection after this request prevents, that a following request with another IP version
			// reuses it. Only for HTTP/1.1: java.net.http.HttpClient (HTTP/2) rejects "Connection" as restricted header.
			if (httpRequest.getHttpVersion() != HttpVersion.HTTP_2 && !containsHeader(httpRequest, "Connection")) {
				httpRequest.addHeader("Connection", "close");
			}
		}

		if (httpRequestTemplate.getDownloadTarget() != null) {
			// Also relevant for the single "send request" execution, not just the worker
			// pool load test - both go through this same class (see RestClientDialog).
			httpRequest.setDownloadTarget(httpRequestTemplate.getDownloadTarget());
		}

		/*
		 * The following three fields are deliberately NOT copied onto the cloned
		 * "httpRequest" - unlike everything else copied above, they cannot be safely
		 * shared/reused, since this worker may run several times in parallel (worker
		 * pool load test):
		 * - requestBodyContentStream: an InputStream can only be consumed once, so
		 *   reusing the very same stream instance across (potentially parallel) worker
		 *   runs would either fail outright or silently send a truncated/empty body
		 *   for all but the first run (same reasoning as the redirect-body handling in
		 *   HttpUtilities.executeHttpRequest, which refuses to re-send such a body).
		 * - downloadStream/downloadFile: an OutputStream/File is not safely writable by
		 *   several worker runs at once (data corruption from concurrent writes) -
		 *   unlike "downloadTarget" above, they have no built-in collision handling,
		 *   since they are meant for a single explicit, programmatic call.
		 * Silently dropping them would leave the request looking fine while quietly
		 * sending no body / not downloading, so they fail fast here instead.
		 */
		if (httpRequestTemplate.getRequestBodyContentStream() != null) {
			throw new Exception("RequestBodyContentStream cannot be used with " + ExecuteHttpRequestWorker.class.getSimpleName()
					+ ", because it may run this request more than once (e.g. for a worker pool load test) and an InputStream can only be consumed once");
		}
		if (httpRequestTemplate.getDownloadStream() != null) {
			throw new Exception("DownloadStream cannot be used with " + ExecuteHttpRequestWorker.class.getSimpleName()
					+ ", because it may run this request more than once (e.g. for a worker pool load test) and a single OutputStream cannot be safely written to by several runs");
		}
		if (httpRequestTemplate.getDownloadFile() != null) {
			throw new Exception("DownloadFile cannot be used with " + ExecuteHttpRequestWorker.class.getSimpleName()
					+ ", because it may run this request more than once (e.g. for a worker pool load test) and a single target file cannot be safely written to by several runs - use DownloadTarget instead, which handles this via ascending name collision numbering");
		}
	}

	/**
	 * Returns the IP version enforced for the connection.
	 *
	 * @return the IP version mode, {@link IpVersionMode#AUTO} for no restriction
	 */
	public IpVersionMode getIpVersionMode() {
		return ipVersionMode;
	}

	private static boolean hasCause(final Throwable throwable, final Class<? extends Throwable> causeClass) {
		Throwable current = throwable;
		while (current != null) {
			if (causeClass.isInstance(current)) {
				return true;
			}
			current = current.getCause() == current ? null : current.getCause();
		}
		return false;
	}

	private static String getHost(final String url) {
		try {
			final String host = URI.create(url.trim()).getHost();
			return host != null ? host : url;
		} catch (@SuppressWarnings("unused") final Exception e) {
			return url;
		}
	}

	private static boolean containsHeader(final HttpRequest httpRequest, final String headerName) {
		for (final String existingHeaderName : httpRequest.getHeaders().keySet()) {
			if (headerName.equalsIgnoreCase(existingHeaderName)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Returns the values the random parameter placeholders of this request were replaced with.
	 *
	 * @return placeholder text mapped to its replacement values, in order of appearance
	 */
	public Map<String, List<String>> getRandomParameterReplacements() {
		return randomParameterResolver.getResolvedValues();
	}

	/**
	 * Executes the HTTP request.
	 *
	 * @return the response, or null if the worker was canceled
	 * @throws Exception if the request fails
	 */
	@Override
	public HttpResponse work() throws Exception {
		if (parent != null) {
			parent.changeTitle("HTTP Request");
		}

		HttpResponse httpResponse = null;

		try {
			itemsToDo = 1;
			itemsDone = 0;

			// DNS lookups are done in the calling thread, so the resolver filters them by this thread's mode
			IpVersionEnforcement.setCurrentMode(ipVersionMode);
			try {
				httpResponse = HttpUtilities.executeHttpRequest(httpRequest, proxy, trustManager, deactivateHostnameVerification);
			} catch (final Exception e) {
				// The JVM replaces the resolver's message by the plain host name, which does not explain the cause
				if (ipVersionMode != IpVersionMode.AUTO && hasCause(e, UnknownHostException.class)) {
					throw new Exception(LangResources.get("ipVersionHostNotResolvable", getHost(httpRequest.getUrl()), ipVersionMode.getDisplayName()), e);
				}
				throw e;
			} finally {
				IpVersionEnforcement.clearCurrentMode();
			}

			// With a proxy, the reported address may be the proxy's one, so it is only checked for direct connections
			if (httpResponse != null && ipVersionMode != IpVersionMode.AUTO && IpVersionEnforcement.isDirectConnection(proxy, httpRequest.getUrl())) {
				IpVersionEnforcement.checkConnectedAddress(httpResponse.getIpAddress(), ipVersionMode);
			}
			itemsDone++;

			signalProgress(true);
		} catch (final Exception e) {
			if (cancel) {
				return null;
			} else {
				throw new Exception("Error: " + e.getMessage(), e);
			}
		}

		signalProgress(true);

		if (cancel) {
			return null;
		} else {
			return httpResponse;
		}
	}

	/**
	 * Cancels the worker and the running HTTP request.
	 *
	 * @return result of the worker cancellation
	 */
	@Override
	public boolean cancel() {
		final boolean result = super.cancel();
		httpRequest.cancel();
		return result;
	}

	/**
	 * No result text, the result is the returned response.
	 *
	 * @return always null
	 */
	@Override
	public String getResultText() {
		return null;
	}
}
