package de.soderer.restclient.ipversion;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.List;
import java.util.stream.Stream;

/**
 * DNS resolver, which restricts the resolved addresses to IPv4 or IPv6, depending on the mode set for the
 * current thread via {@link IpVersionEnforcement#setCurrentMode(IpVersionMode)}. Without a mode set, all
 * lookups are passed to the JVM's builtin resolver unchanged.
 *
 * <p>
 * Registered in META-INF/services/java.net.spi.InetAddressResolverProvider and loaded by the JVM on its first
 * DNS lookup (custom resolver SPI, JEP 418).
 * </p>
 */
public final class IpVersionFilteringResolverProvider extends InetAddressResolverProvider {
	/**
	 * Creates the resolver wrapping the JVM's builtin resolver.
	 *
	 * @param configuration resolver configuration of the JVM
	 * @return the filtering resolver
	 */
	@Override
	public InetAddressResolver get(final Configuration configuration) {
		final InetAddressResolver builtinResolver = configuration.builtinResolver();
		IpVersionEnforcement.markResolverInstalled();
		return new IpVersionFilteringResolver(builtinResolver);
	}

	/**
	 * Returns the name of this resolver provider.
	 *
	 * @return the provider name
	 */
	@Override
	public String name() {
		return "de.soderer.restclient.ipversion";
	}

	private static final class IpVersionFilteringResolver implements InetAddressResolver {
		private final InetAddressResolver builtinResolver;

		private IpVersionFilteringResolver(final InetAddressResolver builtinResolver) {
			this.builtinResolver = builtinResolver;
		}

		@Override
		public Stream<InetAddress> lookupByName(final String host, final LookupPolicy lookupPolicy) throws UnknownHostException {
			final IpVersionMode ipVersionMode = IpVersionEnforcement.getCurrentMode();
			if (ipVersionMode == IpVersionMode.AUTO) {
				return builtinResolver.lookupByName(host, lookupPolicy);
			}

			final boolean ipv4 = ipVersionMode == IpVersionMode.IPV4;
			final int requiredCharacteristic = ipv4 ? LookupPolicy.IPV4 : LookupPolicy.IPV6;
			if ((lookupPolicy.characteristics() & requiredCharacteristic) == 0) {
				// e.g. IPv6 requested, but the JVM runs with -Djava.net.preferIPv4Stack=true or has no IPv6 stack
				throw new UnknownHostException(ipVersionMode.getDisplayName() + " is not available in this JVM (lookup of host '" + host + "')");
			}

			// Filtered again in case the builtin resolver ignores the policy
			final List<InetAddress> addresses = builtinResolver.lookupByName(host, LookupPolicy.of(requiredCharacteristic))
					.filter(address -> ipv4 ? address instanceof Inet4Address : address instanceof Inet6Address)
					.toList();
			if (addresses.isEmpty()) {
				throw new UnknownHostException("No " + ipVersionMode.getDisplayName() + " address found for host '" + host + "'");
			}
			return addresses.stream();
		}

		@Override
		public String lookupByAddress(final byte[] address) throws UnknownHostException {
			return builtinResolver.lookupByAddress(address);
		}
	}
}
