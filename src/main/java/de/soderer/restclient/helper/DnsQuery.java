package de.soderer.restclient.helper;

import java.io.IOException;

import de.soderer.network.dns.DnsInformation;
import de.soderer.network.dns.DnsInformation.Section;
import de.soderer.network.dns.DnsInformation.SectionType;
import de.soderer.network.dns.DnsInformationCollector;

/**
 * Queries all DNS information about a host including the DKIM keys of its domain, and creates the text for the
 * response view of the GUI and for the command line.
 */
public final class DnsQuery {
	/**
	 * Result of a DNS query.
	 *
	 * @param text multiline text in the current language
	 * @param ipAddress first IP address of the host, or null
	 * @param hostFound true if the host exists
	 * @param durationMillis duration of the DNS queries in milliseconds
	 */
	public record DnsQueryResult(String text, String ipAddress, boolean hostFound, long durationMillis) {
	}

	private DnsQuery() {
		// Only static methods
	}

	/**
	 * Executes the query. This takes up to some seconds, so it should not be called in the GUI thread.
	 *
	 * @param urlOrHost a URL, host name or IP address
	 * @return the result
	 * @throws IllegalArgumentException if the text contains no valid host
	 * @throws IOException if no DNS server is configured
	 * @throws InterruptedException if the current thread is interrupted
	 */
	public static DnsQueryResult execute(final String urlOrHost) throws IOException, InterruptedException {
		final long start = System.nanoTime();
		final DnsInformation dnsInformation = new DnsInformationCollector().withFinalResolverDetection(true).collect(urlOrHost);

		String dkimText = null;
		if (dnsInformation.errorMessage() == null) {
			// Like the mail policies the DKIM keys belong to the domain, which does not exist for IP addresses
			for (final Section section : dnsInformation.sections()) {
				if (section.type() == SectionType.MAIL_POLICIES) {
					dkimText = DkimCheck.createOverview(section.name());
				}
			}
		}

		return new DnsQueryResult(DnsInformationFormatter.format(dnsInformation, dkimText), dnsInformation.getFirstIpAddress(), dnsInformation.isHostFound(), (System.nanoTime() - start) / 1_000_000L);
	}
}
