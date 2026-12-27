package de.soderer.restclient.helper;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.interfaces.RSAKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map.Entry;

import de.soderer.network.dkim.DkimKey;
import de.soderer.network.dkim.DkimKeyClient;
import de.soderer.network.dkim.DkimPrivateKeyReader;
import de.soderer.network.dkim.DkimProblem;
import de.soderer.network.dkim.DkimSearchResult;
import de.soderer.network.dns.DnsClient;
import de.soderer.utilities.LangResources;
import de.soderer.utilities.StringUtilities;

/**
 * Looks up the DKIM keys of a domain in DNS, optionally compares them with a private key, and creates the text
 * for the response view of the GUI and for the command line.
 */
public final class DkimCheck {
	/**
	 * Result of a DKIM check.
	 *
	 * @param text multiline text in the current language
	 * @param successful true if a usable key was found, and it belongs to the private key (if one was given)
	 * @param durationMillis duration of the DNS queries in milliseconds
	 */
	public record DkimCheckResult(String text, boolean successful, long durationMillis) {
	}

	private DkimCheck() {
		// Only static methods
	}

	/**
	 * Splits a list of selectors separated by commas, semicolons or blanks.
	 *
	 * @param selectors the selectors, may be null
	 * @return the single selectors, empty if there is none
	 */
	public static List<String> splitSelectors(final String selectors) {
		final List<String> result = new ArrayList<>();
		if (selectors != null) {
			for (final String selector : selectors.split("[,;\\s]+")) {
				if (StringUtilities.isNotBlank(selector)) {
					result.add(selector);
				}
			}
		}
		return result;
	}

	/**
	 * Executes the check. This takes up to some seconds, so it should not be called in the GUI thread.
	 *
	 * @param domain the signing domain
	 * @param selectors the selectors to look up, empty to try the usual ones of common mail servers and providers
	 * @param privateKey private key to compare with the keys found, or null
	 * @param privateKeyPath path of the private key file for the output, null without private key
	 * @return the result
	 * @throws IllegalArgumentException if the domain or a selector is not valid
	 * @throws IOException if no DNS server answered
	 * @throws InterruptedException if the current thread is interrupted
	 */
	public static DkimCheckResult execute(final String domain, final List<String> selectors, final PrivateKey privateKey, final String privateKeyPath) throws IOException, InterruptedException {
		final DkimSearchResult searchResult = new DkimKeyClient().findKeys(domain, selectors);

		final StringBuilder text = new StringBuilder();
		text.append(LangResources.get("dkimKeysOf", searchResult.domain())).append("\n");
		text.append(LangResources.get("dnsServers", String.join(", ", searchResult.dnsServers().stream().map(DnsClient::formatServer).toList()))).append("\n");
		text.append(selectors.isEmpty()
				? LangResources.get("dkimCommonSelectorsSearched", searchResult.searchedSelectors().size())
				: LangResources.get("dkimSelectorsSearched", String.join(", ", searchResult.searchedSelectors()))).append("\n");
		if (privateKey != null) {
			text.append(LangResources.get("dkimPrivateKeyFile", privateKeyPath, describePrivateKey(privateKey))).append("\n");
		}
		text.append("\n");

		boolean successful = false;
		final List<String> matchingSelectors = new ArrayList<>();
		final StringBuilder keysText = new StringBuilder();
		for (final DkimKey key : searchResult.keys()) {
			final boolean matches = appendKey(keysText, key, privateKey);
			if (matches) {
				matchingSelectors.add(key.getSelector());
			}
			successful |= key.isUsable() && (privateKey == null || matches);
		}

		appendSummary(text, searchResult, selectors.isEmpty(), privateKey, matchingSelectors);
		text.append(keysText);
		if (privateKey != null && matchingSelectors.isEmpty()) {
			appendExpectedRecord(text, privateKey);
		}
		return new DkimCheckResult(text.toString(), successful, searchResult.durationMillis());
	}

	/**
	 * Searches the DKIM keys with usual selectors and creates a section for the DNS information of a domain. This
	 * takes up to some seconds, so it should not be called in the GUI thread.
	 *
	 * @param domain the signing domain
	 * @return multiline text in the current language, contains an error message if no DNS server answered
	 * @throws InterruptedException if the current thread is interrupted
	 */
	public static String createOverview(final String domain) throws InterruptedException {
		final StringBuilder text = new StringBuilder();
		text.append("\n=== ").append(LangResources.get("dkimKeysOf", domain)).append(" ===\n");
		try {
			final DkimSearchResult searchResult = new DkimKeyClient().findKeys(domain, List.of());
			text.append(LangResources.get("dkimCommonSelectorsSearched", searchResult.searchedSelectors().size())).append("\n");
			if (searchResult.keys().isEmpty()) {
				text.append(LangResources.get(searchResult.noKeysExist() ? "dnsDkimNoKeysExist" : "dnsDkimNoKeyFound")).append("\n");
			}
			appendSearchNotes(text, searchResult, true);
			for (final DkimKey key : searchResult.keys()) {
				text.append("\n").append(LangResources.get("dkimSelector", key.getSelector())).append(":\n");
				appendKeyDetails(text, key, null);
			}
		} catch (final IOException e) {
			text.append(LangResources.get("dnsNotAvailable", e.getMessage())).append("\n");
		}
		return text.toString();
	}

	private static void appendSummary(final StringBuilder text, final DkimSearchResult searchResult, final boolean isCommonSelectorSearch, final PrivateKey privateKey, final List<String> matchingSelectors) {
		if (searchResult.keys().isEmpty()) {
			text.append(LangResources.get(searchResult.noKeysExist() ? "dkimNoKeysExist" : "dkimNoKeyFound")).append("\n");
		} else if (privateKey == null) {
			text.append(LangResources.get("dkimKeysFound", String.join(", ", searchResult.keys().stream().map(DkimKey::getSelector).toList()))).append("\n");
		} else if (matchingSelectors.isEmpty()) {
			text.append(LangResources.get("dkimPrivateKeyMatchesNone")).append("\n");
		} else {
			text.append(LangResources.get("dkimPrivateKeyMatches", String.join(", ", matchingSelectors))).append("\n");
		}

		appendSearchNotes(text, searchResult, isCommonSelectorSearch);
	}

	private static void appendSearchNotes(final StringBuilder text, final DkimSearchResult searchResult, final boolean isCommonSelectorSearch) {
		if (searchResult.wildcardRecordText() != null) {
			text.append(LangResources.get("dkimWildcard", toPrintable(searchResult.wildcardRecordText()))).append("\n");
		}
		if (!searchResult.failedSelectors().isEmpty()) {
			final List<String> failures = new ArrayList<>();
			for (final Entry<String, String> failedSelector : searchResult.failedSelectors().entrySet()) {
				failures.add(failedSelector.getKey() + " (" + failedSelector.getValue() + ")");
			}
			text.append(LangResources.get("dnsFailedQueries", String.join(", ", failures))).append("\n");
		}
		if (isCommonSelectorSearch && !searchResult.noKeysExist()) {
			text.append(LangResources.get("dkimSearchIncompleteHint")).append("\n");
		}
	}

	/**
	 * Appends the data of a single key.
	 *
	 * @return true if the private key belongs to this key
	 */
	private static boolean appendKey(final StringBuilder text, final DkimKey key, final PrivateKey privateKey) {
		text.append("\n=== ").append(LangResources.get("dkimSelector", key.getSelector())).append(" ===\n");
		return appendKeyDetails(text, key, privateKey);
	}

	private static boolean appendKeyDetails(final StringBuilder text, final DkimKey key, final PrivateKey privateKey) {
		text.append(key.getRecordName()).append("\n");
		if (key.getAliasTarget() != null) {
			text.append(LangResources.get("dkimAlias", key.getAliasTarget())).append("\n");
		}
		if (key.getPublicKey() != null) {
			text.append(LangResources.get("dkimPublicKey", formatKeyType(key.getKeyType()), key.getKeyBits())).append("\n");
		}
		for (final DkimProblem problem : DkimProblem.values()) {
			if (key.getProblems().contains(problem)) {
				text.append(LangResources.get(problem.isError() ? "dkimError" : "dkimWarning", LangResources.get("dkimProblem_" + problem.name()))).append("\n");
			}
		}

		boolean matches = false;
		if (privateKey != null && key.getPublicKey() != null) {
			try {
				matches = key.matches(privateKey);
				text.append(LangResources.get(matches ? "dkimMatch" : "dkimNoMatch")).append("\n");
			} catch (final GeneralSecurityException e) {
				text.append(LangResources.get("dkimMatchNotPossible", e.getMessage())).append("\n");
			}
		}
		text.append(toPrintable(key.getRecordText())).append("\n");
		return matches;
	}

	private static void appendExpectedRecord(final StringBuilder text, final PrivateKey privateKey) {
		try {
			final String recordText = DkimPrivateKeyReader.createRecordText(privateKey);
			if (recordText != null) {
				text.append("\n=== ").append(LangResources.get("dkimExpectedRecord")).append(" ===\n").append(recordText).append("\n");
			}
		} catch (@SuppressWarnings("unused") final GeneralSecurityException e) {
			// Only additional information
		}
	}

	private static String describePrivateKey(final PrivateKey privateKey) {
		if (privateKey instanceof final RSAKey rsaKey) {
			return "RSA, " + rsaKey.getModulus().bitLength() + " Bit";
		} else {
			return "Ed25519";
		}
	}

	private static String formatKeyType(final String keyType) {
		return DkimKey.KEY_TYPE_ED25519.equals(keyType) ? "Ed25519" : keyType.toUpperCase(Locale.ROOT);
	}

	/**
	 * Replaces control characters of foreign data, which could manipulate the terminal output.
	 */
	private static String toPrintable(final String text) {
		return text.replaceAll("\\p{C}", "?");
	}
}
