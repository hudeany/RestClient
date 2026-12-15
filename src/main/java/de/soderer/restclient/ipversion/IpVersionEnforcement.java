package de.soderer.restclient.ipversion;

import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.Security;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import de.soderer.utilities.LangResources;
import de.soderer.utilities.StringUtilities;

/**
 * Enforces IPv4 or IPv6 for HTTP requests executed in the current thread.
 *
 * <p>
 * Java's HTTP APIs offer no per request setting for the address family. Therefore the custom DNS resolver
 * {@link IpVersionFilteringResolverProvider} (registered via META-INF/services, JEP 418) filters the resolved
 * addresses by the mode set for the current thread with {@link #setCurrentMode(IpVersionMode)}. Without a mode
 * set (or with {@link IpVersionMode#AUTO}) the JVM's builtin resolver is used unchanged.
 * </p>
 */
public final class IpVersionEnforcement {
	/** IPv4 address, optionally followed by a port */
	private static final Pattern IPV4_LITERAL_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?$");
	/** IPv6 address (at least two colons, so "host:port" never matches), optionally with an embedded IPv4 address */
	private static final Pattern IPV6_LITERAL_PATTERN = Pattern.compile("^[0-9a-fA-F.]*:[0-9a-fA-F.]*:[0-9a-fA-F:.]*$");

	private static final ThreadLocal<IpVersionMode> CURRENT_MODE = ThreadLocal.withInitial(() -> IpVersionMode.AUTO);

	private static volatile boolean initialized = false;
	private static volatile boolean resolverInstalled = false;

	private IpVersionEnforcement() {
		// Only static methods
	}

	/**
	 * Prepares the JVM for the IP version enforcement. Must be called at application start, before the first
	 * DNS lookup, in the main thread (its context class loader is used to find the custom resolver).
	 *
	 * <ul>
	 * <li>Disables the JVM's DNS cache: it is keyed by host name only, so a result filtered for IPv4 would
	 * otherwise be reused for a following IPv6 request to the same host (and vice versa). The operating
	 * system's DNS cache is still used.</li>
	 * <li>Triggers the loading of the custom resolver with a harmless lookup of "localhost", so its
	 * availability is known before the first request.</li>
	 * </ul>
	 */
	public static synchronized void initialize() {
		if (initialized) {
			return;
		}
		initialized = true;

		// Read only once by the JVM, on its first DNS lookup
		Security.setProperty("networkaddress.cache.ttl", "0");
		Security.setProperty("networkaddress.cache.negative.ttl", "0");

		try {
			// The JVM loads the resolver on its first lookup
			InetAddress.getByName("localhost");
		} catch (@SuppressWarnings("unused") final UnknownHostException e) {
			// Irrelevant, the lookup is only needed to load the resolver
		}
	}

	/**
	 * Called by the custom resolver, when the JVM installs it.
	 */
	public static void markResolverInstalled() {
		resolverInstalled = true;
	}

	/**
	 * Checks whether IPv4 or IPv6 can actually be enforced, i.e. the custom resolver is installed.
	 *
	 * @return true if the enforcement is available
	 */
	public static boolean isAvailable() {
		initialize();
		return resolverInstalled;
	}

	/**
	 * Checks, that the given mode can be enforced.
	 *
	 * @param ipVersionMode the requested mode, null is handled as {@link IpVersionMode#AUTO}
	 * @throws Exception if a mode other than {@link IpVersionMode#AUTO} is requested, but the custom resolver was not
	 *             installed by the JVM (e.g. missing META-INF/services entry in the jar file)
	 */
	public static void checkAvailable(final IpVersionMode ipVersionMode) throws Exception {
		if (ipVersionMode == null || ipVersionMode == IpVersionMode.AUTO) {
			return;
		} else if (!isAvailable()) {
			throw new Exception(LangResources.get("ipVersionResolverNotInstalled", ipVersionMode.getDisplayName()));
		}
	}

	/**
	 * Sets the mode for all DNS lookups of the current thread. Must be reset with {@link #clearCurrentMode()}
	 * in a finally block.
	 *
	 * @param ipVersionMode the mode, null is handled as {@link IpVersionMode#AUTO}
	 */
	public static void setCurrentMode(final IpVersionMode ipVersionMode) {
		CURRENT_MODE.set(ipVersionMode == null ? IpVersionMode.AUTO : ipVersionMode);
	}

	/**
	 * Returns the mode for DNS lookups of the current thread.
	 *
	 * @return the current mode, {@link IpVersionMode#AUTO} if none was set
	 */
	public static IpVersionMode getCurrentMode() {
		return CURRENT_MODE.get();
	}

	/**
	 * Resets the mode of the current thread to {@link IpVersionMode#AUTO}.
	 */
	public static void clearCurrentMode() {
		CURRENT_MODE.remove();
	}

	/**
	 * Detects the IP version of an IP address literal.
	 *
	 * @param address an IP address text like "192.168.0.1", "10.0.0.1:443", "[::1]", "[::1]:8443", "::1%eth0" or "host/10.0.0.1"
	 *            (format of {@link InetAddress#toString()}), may be null
	 * @return {@link IpVersionMode#IPV4} or {@link IpVersionMode#IPV6} (IPv4-mapped IPv6 addresses like
	 *         "::ffff:10.0.0.1" count as IPv4), or null if the text is no IP address literal (e.g. a host name)
	 */
	public static IpVersionMode getIpVersionOfLiteral(final String address) {
		if (StringUtilities.isBlank(address)) {
			return null;
		}
		String literal = address.trim();
		if (literal.contains("/")) {
			literal = literal.substring(literal.lastIndexOf('/') + 1);
		}
		if (literal.startsWith("[") && literal.contains("]")) {
			// Bracket notation, optionally followed by a port: "[::1]:8443"
			literal = literal.substring(1, literal.indexOf(']'));
		}
		if (literal.contains("%")) {
			// Zone id of a link local IPv6 address
			literal = literal.substring(0, literal.indexOf('%'));
		}

		if (IPV4_LITERAL_PATTERN.matcher(literal).matches()) {
			return IpVersionMode.IPV4;
		} else if (IPV6_LITERAL_PATTERN.matcher(literal).matches()) {
			if (literal.toLowerCase(Locale.ROOT).startsWith("::ffff:") && literal.contains(".")) {
				return IpVersionMode.IPV4;
			} else {
				return IpVersionMode.IPV6;
			}
		} else {
			return null;
		}
	}

	/**
	 * Checks, that the host of a request URL does not contradict the mode. A host name is always fine, but an
	 * IP address literal (e.g. "http://127.0.0.1/") is not resolved via DNS and so cannot be filtered.
	 *
	 * @param url the request URL
	 * @param ipVersionMode the requested mode
	 * @throws Exception if the URL contains an IP address literal of the other IP version
	 */
	public static void checkUrlHost(final String url, final IpVersionMode ipVersionMode) throws Exception {
		if (ipVersionMode == null || ipVersionMode == IpVersionMode.AUTO || StringUtilities.isBlank(url)) {
			return;
		}
		final String host;
		try {
			host = URI.create(url.trim()).getHost();
		} catch (@SuppressWarnings("unused") final IllegalArgumentException e) {
			// Not parseable here, the HTTP request itself reports the invalid URL
			return;
		}
		final IpVersionMode literalIpVersion = getIpVersionOfLiteral(host);
		if (literalIpVersion != null && literalIpVersion != ipVersionMode) {
			throw new Exception(LangResources.get("ipVersionUrlLiteralMismatch", host, ipVersionMode.getDisplayName()));
		}
	}

	/**
	 * Checks, that the IP address of a received response matches the mode. This is a safety net for cases
	 * where the custom resolver is bypassed, e.g. a reused keep-alive connection established before.
	 *
	 * @param ipAddress the IP address reported by the response, may be null or empty (no check then)
	 * @param ipVersionMode the requested mode
	 * @throws Exception if the address is of the other IP version
	 */
	public static void checkConnectedAddress(final String ipAddress, final IpVersionMode ipVersionMode) throws Exception {
		if (ipVersionMode == null || ipVersionMode == IpVersionMode.AUTO) {
			return;
		}
		final IpVersionMode addressIpVersion = getIpVersionOfLiteral(ipAddress);
		if (addressIpVersion != null && addressIpVersion != ipVersionMode) {
			throw new Exception(LangResources.get("ipVersionConnectedAddressMismatch", ipAddress, ipVersionMode.getDisplayName()));
		}
	}

	/**
	 * Checks whether a request is sent directly to the target host. Only then the IP version of the connection
	 * is the one of the target host. With a proxy, the mode only applies to the connection to the proxy.
	 *
	 * @param proxy the proxy given for the request, {@link Proxy#NO_PROXY} for a direct connection, or null for
	 *            the JVM default proxy selection
	 * @param url the request URL
	 * @return true if no proxy is used
	 */
	public static boolean isDirectConnection(final Proxy proxy, final String url) {
		if (proxy != null) {
			return proxy.type() == Proxy.Type.DIRECT;
		}
		try {
			final ProxySelector proxySelector = ProxySelector.getDefault();
			if (proxySelector == null) {
				return true;
			}
			final List<Proxy> proxies = proxySelector.select(URI.create(url.trim()));
			return proxies == null || proxies.isEmpty() || proxies.get(0).type() == Proxy.Type.DIRECT;
		} catch (@SuppressWarnings("unused") final Exception e) {
			return false;
		}
	}
}
