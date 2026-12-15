package de.soderer.restclient.ipversion;

import java.util.Locale;

import de.soderer.utilities.LangResources;
import de.soderer.utilities.StringUtilities;

/**
 * IP protocol version to use for the connection of an HTTP request.
 *
 * <p>
 * {@link #AUTO} leaves the choice to the operating system and JVM (usual behavior), {@link #IPV4} and
 * {@link #IPV6} enforce the respective address family (see {@link IpVersionEnforcement}).
 * </p>
 */
public enum IpVersionMode {
	/** No restriction, the JVM default address selection is used */
	AUTO("Auto"),

	/** Only IPv4 addresses are used for the connection */
	IPV4("IPv4"),

	/** Only IPv6 addresses are used for the connection */
	IPV6("IPv6");

	private final String displayName;

	IpVersionMode(final String displayName) {
		this.displayName = displayName;
	}

	/**
	 * Returns the name used in the GUI, presets, export files and on the command line.
	 *
	 * @return display name like "IPv4"
	 */
	public String getDisplayName() {
		return displayName;
	}

	/**
	 * Returns the mode following this one, used by the toggle button in the GUI (Auto, IPv4, IPv6, Auto, ...).
	 *
	 * @return the next mode
	 */
	public IpVersionMode next() {
		return values()[(ordinal() + 1) % values().length];
	}

	/**
	 * Parses an IP version mode as stored in presets and export files or given on the command line.
	 * Accepts "auto", "any", "4", "6", "IPv4", "IPv6", "IPV4_ONLY", "ipv6-only" etc., ignoring case.
	 *
	 * @param value the text to parse, may be null
	 * @return the mode, {@link #AUTO} for a null or blank value
	 * @throws IllegalArgumentException if the value is no known IP version mode
	 */
	public static IpVersionMode parse(final String value) {
		if (StringUtilities.isBlank(value)) {
			return AUTO;
		}
		final String normalizedValue = value.trim().toUpperCase(Locale.ROOT)
				.replaceFirst("^IP[ _-]?V?", "")
				.replaceFirst("[ _-]?ONLY$", "");
		switch (normalizedValue) {
			case "AUTO":
			case "ANY":
			case "DEFAULT":
				return AUTO;
			case "4":
				return IPV4;
			case "6":
				return IPV6;
			default:
				throw new IllegalArgumentException(LangResources.get("unsupportedIpVersion", value));
		}
	}

	@Override
	public String toString() {
		return displayName;
	}
}
