package de.soderer.restclient.helper;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Set;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.X509TrustManager;

import de.soderer.network.TlsCheckConfiguration;
import de.soderer.network.TlsCheckConfiguration.TlsCheckConfigurationType;
import de.soderer.network.tls.TlsCertificate;
import de.soderer.network.tls.TlsInformation;
import de.soderer.network.tls.TlsInformationCollector;
import de.soderer.network.tls.TlsProblem;
import de.soderer.network.tls.TlsVersionSupport;
import de.soderer.network.trustmanager.PemFileTrustManager;
import de.soderer.network.trustmanager.TrustManagerUtilities;
import de.soderer.network.trustmanager.TruststoreTrustManager;
import de.soderer.utilities.LangResources;

/**
 * Queries the TLS information of a server, especially its certificates, and creates the texts for the dialog of
 * the GUI and for the command line. The certificate is judged by the same TLS check as the one of the requests.
 */
public final class TlsQuery {
	/** Problems which depend on the trusted certificates */
	private static final Set<TlsProblem> TRUST_PROBLEMS = EnumSet.of(TlsProblem.SELF_SIGNED, TlsProblem.ISSUER_UNKNOWN, TlsProblem.NOT_TRUSTED);

	private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	/**
	 * Result of a TLS query.
	 *
	 * @param host the host name or IP address
	 * @param overview multiline text in the current language about the connection and the problems
	 * @param certificates the certificates in the order sent by the server, its own one first
	 * @param successful true if the connection is possible and the TLS check accepts the certificate
	 */
	public record TlsQueryResult(String host, String overview, List<CertificateDescription> certificates, boolean successful) {
		/**
		 * Returns the overview and all certificates as one text.
		 *
		 * @return multiline text in the current language
		 */
		public String getText() {
			final StringBuilder text = new StringBuilder(overview);
			for (final CertificateDescription certificateDescription : certificates) {
				appendTitle(text, certificateDescription.title());
				text.append(certificateDescription.text());
			}
			return text.toString();
		}
	}

	/**
	 * Certificate with its description.
	 *
	 * @param title title in the current language
	 * @param text multiline text in the current language
	 * @param certificate the certificate
	 */
	public record CertificateDescription(String title, String text, TlsCertificate certificate) {
	}

	/**
	 * TLS check used for the judgement.
	 *
	 * @param type the type of the TLS check
	 * @param checkHostName true if the host name is checked
	 * @param nothingRecorded true if a certificate is to be recorded, but there is none yet, so the next request accepts every certificate
	 */
	private record Check(TlsCheckConfigurationType type, boolean checkHostName, boolean nothingRecorded) {
		private boolean acceptsAll() {
			return type == TlsCheckConfigurationType.NoCheck || nothingRecorded;
		}

		/** Only a certain certificate or, if this is an authority, the certificates issued by it are accepted */
		private boolean isPinned() {
			return !nothingRecorded && (type == TlsCheckConfigurationType.SingleCertificate || isRecording(type));
		}

		/** Tells whether requests fail because of the problem */
		private boolean isError(final TlsProblem problem, final TlsInformation information) {
			if (problem == TlsProblem.HOST_NAME_MISMATCH) {
				return checkHostName;
			} else if (problem == TlsProblem.NO_ALTERNATIVE_NAMES) {
				// Unlike browsers the JDK still accepts the common name then
				return checkHostName && !information.host().equalsIgnoreCase(getCommonName(information.certificates().get(0)));
			} else {
				// E.g. an expired certificate is accepted, if it is trusted itself and not by its issuer
				return !acceptsAll() && information.trustError() != null && problem.isError();
			}
		}

		private boolean accepts(final TlsInformation information) {
			return information.handshakeError() == null && (acceptsAll() || information.trustError() == null) && information.problems().stream().noneMatch(problem -> isError(problem, information));
		}
	}

	private TlsQuery() {
		// Only static methods
	}

	/**
	 * Executes the query. This takes up to some seconds, so it should not be called in the GUI thread.
	 *
	 * @param urlOrHost a URL, host name or IP address, optionally with port
	 * @param proxy the proxy, null for the system's default proxy
	 * @param tlsCheckConfiguration the TLS check of the requests. Certificates are never recorded by this query
	 * @return the result
	 * @throws IllegalArgumentException if the text contains no valid host
	 * @throws IllegalStateException if the TLS check cannot be used, e.g. because of a missing file
	 * @throws Exception if there is no connection to the server
	 */
	public static TlsQueryResult execute(final String urlOrHost, final Proxy proxy, final TlsCheckConfiguration tlsCheckConfiguration) throws Exception {
		final Check check;
		final X509TrustManager trustManager;
		try {
			check = new Check(tlsCheckConfiguration.getType(), tlsCheckConfiguration.getCheckCn(), isNothingRecorded(tlsCheckConfiguration));
			// If every certificate is accepted, the Java truststore is of more interest for the reader
			trustManager = check.acceptsAll() ? TrustManagerUtilities.getDefaultTrustManager() : (X509TrustManager) tlsCheckConfiguration.getTrustManager();
		} catch (final Exception e) {
			throw new IllegalStateException(LangResources.get("tlsCheckNotUsable", LangResources.get(tlsCheckConfiguration.getType().name()), e.getClass().getSimpleName() + ": " + e.getMessage()), e);
		}

		final TlsInformation information = new TlsInformationCollector(proxy, trustManager).collect(urlOrHost);
		final boolean successful = check.accepts(information);
		return new TlsQueryResult(information.host(), formatOverview(information, proxy, check, successful), describeCertificates(information, check, Instant.now()), successful);
	}

	/**
	 * Creates the content of a PEM file.
	 *
	 * @param certificates the certificates
	 * @return the certificates in Base64 format with header and footer
	 * @throws CertificateEncodingException if a certificate cannot be encoded
	 */
	public static String createPem(final List<TlsCertificate> certificates) throws CertificateEncodingException {
		final StringBuilder pem = new StringBuilder();
		for (final TlsCertificate certificate : certificates) {
			pem.append("-----BEGIN CERTIFICATE-----\n");
			pem.append(Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(certificate.getCertificate().getEncoded()));
			pem.append("\n-----END CERTIFICATE-----\n");
		}
		return pem.toString();
	}

	/**
	 * Returns the common name of the owner of a certificate.
	 *
	 * @param certificate the certificate
	 * @return the common name, null if there is none
	 */
	public static String getCommonName(final TlsCertificate certificate) {
		try {
			for (final Rdn rdn : new LdapName(certificate.getCertificate().getSubjectX500Principal().getName()).getRdns()) {
				if ("CN".equalsIgnoreCase(rdn.getType())) {
					return rdn.getValue().toString();
				}
			}
			return null;
		} catch (@SuppressWarnings("unused") final InvalidNameException e) {
			return null;
		}
	}

	private static boolean isRecording(final TlsCheckConfigurationType type) {
		return type == TlsCheckConfigurationType.RecordingSingleCertificate || type == TlsCheckConfigurationType.RecordingToTrustStoreFile;
	}

	/**
	 * Checks whether a recording TLS check has no certificate yet. Its trust manager must not be used then, because it would write the file.
	 */
	private static boolean isNothingRecorded(final TlsCheckConfiguration tlsCheckConfiguration) throws Exception {
		final File file = tlsCheckConfiguration.getTrustoreOrPemFile();
		if (!isRecording(tlsCheckConfiguration.getType())) {
			return false;
		} else if (!file.exists() || file.length() == 0) {
			return true;
		} else if (tlsCheckConfiguration.getType() == TlsCheckConfigurationType.RecordingToTrustStoreFile) {
			return new TruststoreTrustManager(file, tlsCheckConfiguration.getTrustorePassword()).getAcceptedIssuers().length == 0;
		} else {
			// Throws an exception if the file contains no certificate
			return new PemFileTrustManager(file).getAcceptedIssuers().length == 0;
		}
	}

	private static String formatOverview(final TlsInformation information, final Proxy proxy, final Check check, final boolean successful) {
		final String checkName = LangResources.get(check.type().name());
		final StringBuilder text = new StringBuilder();
		text.append(LangResources.get("tlsInformationFor", (information.host().contains(":") ? "[" + information.host() + "]" : information.host()) + ":" + information.port())).append("\n");
		if (information.ipAddress() != null) {
			text.append(LangResources.get("tlsIpAddress", information.ipAddress())).append("\n");
		} else if (proxy != null && proxy.address() instanceof final InetSocketAddress proxyAddress) {
			text.append(LangResources.get("tlsViaProxy", proxyAddress.getHostString() + ":" + proxyAddress.getPort())).append("\n");
		}

		text.append("\n");
		if (information.handshakeError() != null) {
			text.append(LangResources.get("tlsHandshakeFailed", toPrintable(information.handshakeError()))).append("\n");
		} else if (!successful) {
			text.append(LangResources.get("tlsNotAccepted", checkName)).append("\n");
		} else if (check.nothingRecorded()) {
			text.append(LangResources.get("tlsNothingRecorded", checkName)).append("\n");
		} else if (check.acceptsAll()) {
			text.append(LangResources.get("tlsNotChecked", checkName)).append("\n");
		} else {
			text.append(LangResources.get("tlsAccepted", checkName)).append("\n");
		}
		for (final TlsProblem problem : information.problems()) {
			final String problemName = check.isPinned() && TRUST_PROBLEMS.contains(problem) ? "OTHER_CERTIFICATE" : problem.name();
			text.append(LangResources.get(check.isError(problem, information) ? "tlsError" : "tlsWarning", LangResources.get("tlsProblem_" + problemName))).append("\n");
		}

		if (information.version() != null) {
			appendTitle(text, LangResources.get("tlsConnection"));
			text.append(LangResources.get("tlsVersion", formatVersion(information.version()))).append("\n");
			text.append(LangResources.get("tlsCipherSuite", information.cipherSuite())).append("\n");
			text.append(LangResources.get("tlsApplicationProtocol", formatApplicationProtocol(information.applicationProtocol()))).append("\n");
		}

		appendTitle(text, LangResources.get("tlsVersions"));
		for (final Entry<String, TlsVersionSupport> versionSupport : information.versionSupport().entrySet()) {
			text.append(formatVersion(versionSupport.getKey())).append(": ").append(LangResources.get("tlsVersion_" + versionSupport.getValue().name())).append("\n");
		}
		return text.toString();
	}

	private static List<CertificateDescription> describeCertificates(final TlsInformation information, final Check check, final Instant now) {
		final String checkName = LangResources.get(check.type().name());
		final List<CertificateDescription> certificateDescriptions = new ArrayList<>();
		final List<TlsCertificate> certificates = information.certificates();
		for (int i = 0; i < certificates.size(); i++) {
			final StringBuilder text = new StringBuilder();
			appendCertificate(text, certificates.get(i), i == 0, now);
			if (i == 0) {
				if (check.type() != TlsCheckConfigurationType.SystemTrustStore && !check.acceptsAll()) {
					appendTrust(text, LangResources.get("tlsTrustedByCheck", checkName), information.trustError());
					appendTrust(text, LangResources.get("tlsTrustedByJava"), checkByJavaTruststore(certificates));
				} else {
					appendTrust(text, LangResources.get("tlsTrustedByJava"), information.trustError());
				}
			}
			certificateDescriptions.add(new CertificateDescription(i == 0 ? LangResources.get("tlsServerCertificate") : LangResources.get("tlsChainCertificate", i + 1), text.toString(), certificates.get(i)));
		}
		return certificateDescriptions;
	}

	private static void appendTrust(final StringBuilder text, final String label, final String trustError) {
		text.append(label).append(": ").append(trustError == null ? LangResources.get("tlsTrusted") : LangResources.get("tlsNotTrusted", toPrintable(trustError))).append("\n");
	}

	/**
	 * Checks the certificates against the truststore of the JVM.
	 *
	 * @return error message, null if they are trusted
	 */
	private static String checkByJavaTruststore(final List<TlsCertificate> certificates) {
		try {
			TrustManagerUtilities.getDefaultTrustManager().checkServerTrusted(certificates.stream().map(TlsCertificate::getCertificate).toArray(X509Certificate[]::new), "UNKNOWN");
			return null;
		} catch (final Exception e) {
			return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
		}
	}

	private static void appendTitle(final StringBuilder text, final String title) {
		text.append("\n=== ").append(title).append(" ===\n");
	}

	private static void appendCertificate(final StringBuilder text, final TlsCertificate certificate, final boolean isServerCertificate, final Instant now) {
		text.append(LangResources.get("tlsSubject", toPrintable(certificate.getSubject()))).append("\n");
		if (isServerCertificate && !certificate.getAlternativeNames().isEmpty()) {
			text.append(LangResources.get("tlsAlternativeNames", toPrintable(String.join(", ", certificate.getAlternativeNames())))).append("\n");
		}
		text.append(LangResources.get("tlsIssuer", toPrintable(certificate.getIssuer())));
		if (certificate.isSelfSigned()) {
			text.append(" (").append(LangResources.get("tlsSelfSigned")).append(")");
		}
		text.append("\n");
		text.append(LangResources.get("tlsValidFrom", TIME_FORMAT.format(certificate.getValidFrom()))).append("\n");
		final long remainingDays = Duration.between(now, certificate.getValidUntil()).toDays();
		text.append(LangResources.get("tlsValidUntil", TIME_FORMAT.format(certificate.getValidUntil()),
				now.isAfter(certificate.getValidUntil()) ? LangResources.get("tlsExpiredDays", -remainingDays) : LangResources.get("tlsRemainingDays", remainingDays))).append("\n");
		text.append(LangResources.get("tlsPublicKey", certificate.getKeyType() + (certificate.getKeyBits() > 0 ? ", " + certificate.getKeyBits() + " Bit" : ""))).append("\n");
		text.append(LangResources.get("tlsSignatureAlgorithm", certificate.getSignatureAlgorithm())).append("\n");
		text.append(LangResources.get("tlsSerialNumber", certificate.getSerialNumber())).append("\n");
		text.append(LangResources.get("tlsFingerprint", certificate.getSha256Fingerprint())).append("\n");
	}

	/**
	 * Formats the version name of the JDK, e.g. "TLSv1.3" as "TLS 1.3" and "TLSv1" as "TLS 1.0".
	 */
	private static String formatVersion(final String version) {
		return "TLSv1".equals(version) ? "TLS 1.0" : version.replace("TLSv", "TLS ");
	}

	private static String formatApplicationProtocol(final String applicationProtocol) {
		if (applicationProtocol == null) {
			return LangResources.get("tlsNoApplicationProtocol");
		} else if ("h2".equals(applicationProtocol)) {
			return "HTTP/2";
		} else {
			return "http/1.1".equals(applicationProtocol) ? "HTTP/1.1" : toPrintable(applicationProtocol);
		}
	}

	/**
	 * Replaces control characters of foreign data, which could manipulate the terminal output.
	 */
	private static String toPrintable(final String text) {
		return text.replaceAll("\\p{C}", "?");
	}
}
