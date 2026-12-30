package de.soderer.restclient.helper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map.Entry;

import de.soderer.network.dns.DnsClient;
import de.soderer.network.dns.DnsInformation;
import de.soderer.network.dns.DnsInformation.Section;
import de.soderer.network.dns.DnsInformation.SectionType;
import de.soderer.network.dns.DnsRecord;
import de.soderer.network.dns.DnsResolver;
import de.soderer.utilities.LangResources;

/**
 * Formats {@link DnsInformation} as text for the response view of the GUI and for the command line.
 */
public final class DnsInformationFormatter {
	/** Longer names do not widen the name column of all other records */
	private static final int MAX_NAME_COLUMN_WIDTH = 45;

	private DnsInformationFormatter() {
		// Only static methods
	}

	/**
	 * Formats DNS information in the current language.
	 *
	 * @param information the information to format
	 * @param dkimText section with the DKIM keys, which is inserted after the mail policies, or null
	 * @return multiline text, the records are listed like in a zone file: name, TTL in seconds, type, value
	 */
	public static String format(final DnsInformation information, final String dkimText) {
		final StringBuilder text = new StringBuilder();
		text.append(LangResources.get("dnsInformationFor", information.host())).append("\n");
		if (!information.queriedName().equalsIgnoreCase(information.host())) {
			text.append(LangResources.get("dnsQueriedName", information.queriedName())).append("\n");
		}
		final List<String> dnsServers = information.dnsServers().stream().map(DnsClient::formatServer).toList();
		text.append(LangResources.get("dnsServers", String.join(", ", dnsServers))).append("\n");
		if (information.answeringDnsServer() != null && dnsServers.size() > 1) {
			text.append(LangResources.get("dnsAnsweringServer", DnsClient.formatServer(information.answeringDnsServer()))).append("\n");
		}
		if (information.finalResolver() != null) {
			final DnsResolver finalResolver = information.finalResolver();
			text.append(LangResources.get("dnsFinalResolver", finalResolver.ipAddress() + (finalResolver.hostName() == null ? "" : " (" + finalResolver.hostName() + ")"))).append("\n");
		} else if (information.errorMessage() == null) {
			text.append(LangResources.get("dnsFinalResolver", LangResources.get("dnsFinalResolverUnknown"))).append("\n");
		}
		if (!information.systemAddresses().isEmpty()) {
			text.append(LangResources.get("dnsSystemAddresses", String.join(", ", information.systemAddresses()))).append("\n");
		}
		if (information.authenticated()) {
			text.append(LangResources.get("dnsAuthenticated")).append("\n");
		}
		if (information.errorMessage() != null) {
			text.append("\n").append(LangResources.get("dnsNotAvailable", information.errorMessage())).append("\n");
		}

		for (final Section section : information.sections()) {
			appendSection(text, section);
			if (section.type() == SectionType.MAIL_POLICIES && dkimText != null) {
				text.append(dkimText);
			}
		}
		return text.toString();
	}

	private static void appendSection(final StringBuilder text, final Section section) {
		text.append("\n=== ").append(getTitle(section)).append(" ===\n");
		if (section.nonExistent()) {
			text.append(LangResources.get("dnsNameNotFound", section.name())).append("\n");
			if (section.records().isEmpty()) {
				// Listing all types as missing would be pointless for a name that does not exist
				appendFailedQueries(text, section);
				return;
			}
		}

		int nameWidth = 0;
		int ttlWidth = 0;
		int typeWidth = 0;
		for (final DnsRecord dnsRecord : section.records()) {
			if (dnsRecord.name().length() <= MAX_NAME_COLUMN_WIDTH) {
				nameWidth = Math.max(nameWidth, dnsRecord.name().length());
			}
			ttlWidth = Math.max(ttlWidth, Long.toString(dnsRecord.ttlSeconds()).length());
			typeWidth = Math.max(typeWidth, dnsRecord.getTypeName().length());
		}
		for (final DnsRecord dnsRecord : section.records()) {
			text.append(padRight(dnsRecord.name(), nameWidth)).append("  ");
			text.append(padRight(Long.toString(dnsRecord.ttlSeconds()), ttlWidth)).append("  ");
			text.append(padRight(dnsRecord.getTypeName(), typeWidth)).append("  ");
			text.append(dnsRecord.value()).append("\n");
		}

		if (!section.emptyQueries().isEmpty()) {
			text.append(LangResources.get("dnsNoEntries", String.join(", ", section.emptyQueries()))).append("\n");
		}
		appendFailedQueries(text, section);
	}

	private static void appendFailedQueries(final StringBuilder text, final Section section) {
		if (!section.failedQueries().isEmpty()) {
			final List<String> failures = new ArrayList<>();
			for (final Entry<String, String> failedQuery : section.failedQueries().entrySet()) {
				failures.add(failedQuery.getKey() + " (" + failedQuery.getValue() + ")");
			}
			text.append(LangResources.get("dnsFailedQueries", String.join(", ", failures))).append("\n");
		}
	}

	private static String getTitle(final Section section) {
		switch (section.type()) {
			case ZONE:
				return LangResources.get("dnsSectionZone", section.name());
			case MAIL_POLICIES:
				return LangResources.get("dnsSectionMailPolicies", section.name());
			case REVERSE:
				return LangResources.get("dnsSectionReverse");
			case HOST:
			default:
				return LangResources.get("dnsSectionHost", section.name());
		}
	}

	private static String padRight(final String value, final int width) {
		return value + " ".repeat(Math.max(0, width - value.length()));
	}
}
