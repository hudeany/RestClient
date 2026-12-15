package de.soderer.restclient.dlg;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import de.soderer.json.JsonNode;
import de.soderer.json.JsonObject;
import de.soderer.json.JsonWriter;
import de.soderer.json.schema.JsonSchemaDependencyResolver;
import de.soderer.json.schema.JsonSchemaExampleGenerator;
import de.soderer.network.HttpConstants;
import de.soderer.network.HttpContentType;
import de.soderer.network.HttpMethod;
import de.soderer.network.HttpRequest;
import de.soderer.network.HttpResponse;
import de.soderer.network.HttpUtilities;
import de.soderer.network.HttpVersion;
import de.soderer.network.TlsCheckConfiguration;
import de.soderer.network.TlsCheckConfiguration.TlsCheckConfigurationType;
import de.soderer.pac.utilities.ProxyConfiguration;
import de.soderer.pac.utilities.ProxyConfiguration.ProxyConfigurationType;
import de.soderer.restclient.RestClient;
import de.soderer.restclient.helper.IdpHelper;
import de.soderer.restclient.ipversion.IpVersionMode;
import de.soderer.restclient.worker.ExecuteHttpRequestWorker;
import de.soderer.swing.DropDown.MatchMode;
import de.soderer.swing.SwingColor;
import de.soderer.swing.modern.Button;
import de.soderer.swing.modern.ButtonStyle;
import de.soderer.swing.modern.ComboSelectionDialog;
import de.soderer.swing.modern.CredentialsDialog;
import de.soderer.swing.modern.DropDown;
import de.soderer.swing.modern.IconKind;
import de.soderer.swing.modern.ModernUi;
import de.soderer.swing.modern.ProgressDialog;
import de.soderer.swing.modern.QuestionDialog;
import de.soderer.swing.modern.SimpleInputDialog;
import de.soderer.utilities.Credentials;
import de.soderer.utilities.LangResources;
import de.soderer.utilities.Result;
import de.soderer.utilities.StringUtilities;
import de.soderer.utilities.worker.WorkerSimple;
import de.soderer.yaml.YamlReader;
import de.soderer.yaml.YamlToJsonConverter;

/**
 * Request editor of the main window: preset selection, proxy, redirects, HTTP method, HTTP version,
 * service URL, TLS check, service method, HTTP headers, URL parameters, HTML form parameters and request body.
 *
 * <p>
 * Also offers helpers to add authorization headers (basic auth, bearer token, IdP token), a Content-Type
 * or other standard headers, and to fill the request from an OpenAPI document. Selecting HTML form
 * parameters automatically adds a matching Content-Type header and disables the request body.
 * For WPAD and PAC file proxy settings the proxy determined for the current request URL can be shown.
 * </p>
 *
 * @serial exclude
 */
public class RequestComponent extends JPanel {
	private static final long serialVersionUID = -6541962730287135460L;

	/**
	 * HTTP methods offered in the method dropdown for every HTTP version and accepted by preset, YAML, cURL
	 * and OpenAPI imports. PATCH and CONNECT are missing because HttpURLConnection (used by HttpUtilities for
	 * HTTP/1.1) rejects them with a ProtocolException; OPTIONS and TRACE are deliberately not offered in the
	 * GUI. Importing any other method fails with an "unsupported HTTP method" error, see
	 * {@link #setHttpMethod(String)}.
	 */
	private static final List<String> HTTP_METHODS = List.of("GET", "POST", "PUT", "DELETE", "HEAD");

	/**
	 * HTTP methods additionally offered in the method dropdown while HTTP/2 is selected, which is sent via
	 * java.net.http.HttpClient. Same list as for the command line, see {@link RestClient#CLI_HTTP_METHODS_HTTP_2_ONLY}.
	 */
	private static final List<String> HTTP_2_ONLY_METHODS = RestClient.CLI_HTTP_METHODS_HTTP_2_ONLY;


	private static final int KEY_FIELD_WIDTH = 150;
	/** Width the name field keeps even when the list gets very narrow */
	private static final int KEY_FIELD_MIN_WIDTH = 80;
	/**
	 * Preferred width of the value field. Kept small on purpose: the value gets all remaining width via
	 * weightx anyway, but a preferred width matching a long text would make the row's preferred width exceed
	 * the available width, and GridBagLayout would then squeeze all fields down to their minimum sizes.
	 */
	private static final int VALUE_FIELD_PREFERRED_WIDTH = 50;
	private static final int LIST_HEIGHT = 92;
	private static final int MIN_RIGHT_BUTTON_WIDTH = 100;

	private DropDown presetCombo;
	private Button saveButton;
	private Button deleteButton;

	private final List<String> presetNames = new ArrayList<>();
	private Runnable presetSelectionListener;
	private Consumer<List<String>> presetsReorderedListener;

	private DropDown httpMethodCombo;
	private HintTextField serviceUrlText;
	private Button tlsCheckButton;
	private Button openApiButton;
	private HintTextField serviceMethodText;
	private DropDown proxyUrlCombo;
	private final List<String> proxyUrlPresets = new ArrayList<>();
	private JCheckBox followRedirectsButton;
	private JSpinner maxRedirectHopsSpinner;
	private Button showProxyButton;
	/** Toggles the requested HTTP version between HTTP/1.1 and HTTP/2, showing the current one as its text */
	private Button httpVersionButton;
	private HttpVersion httpVersion = HttpVersion.HTTP_1_1;
	/** Toggles the enforced IP version between Auto, IPv4 and IPv6, showing the current one as its text */
	private Button ipVersionButton;
	private IpVersionMode ipVersionMode = IpVersionMode.AUTO;
	private JTextArea requestBodyText;

	private String idpUrl = null;
	private String idpRealm = null;
	private String idpUsername = null;
	private char[] idpPassword = null;
	private boolean storeIdpCredentials = false;

	private KeyValueSection headerSection;
	private KeyValueSection urlParamSection;
	private KeyValueSection htmlFormParamSection;
	private Button htmlFormAddButton;

	private ViewportWidthPanel content;
	private JScrollPane outerScrolled;
	/** Row with fixed-size controls (redirects, proxy and version buttons), which determines the minimum width */
	private JPanel redirectsRow;
	private int contentRow = 0;

	private TlsCheckConfiguration tlsCheckConfiguration;

	/** Suppresses recursive status checks while checkRequestContentStatus() itself changes the headers */
	private boolean checkingRequestContentStatus = false;

	/**
	 * Creates the request editor with an empty GET request and the system truststore as TLS check.
	 */
	public RequestComponent() {
		super(new BorderLayout());

		tlsCheckConfiguration = new TlsCheckConfiguration(TlsCheckConfigurationType.SystemTrustStore, true);

		createOuterScrollArea();

		checkRequestContentStatus();
		updateShowProxyButtonState();
	}

	private Window getWindow() {
		return SwingUtilities.getWindowAncestor(this);
	}

	/**
	 * Returns the selected HTTP method.
	 *
	 * @return the HTTP method in upper case, or null while the typed text is no valid method
	 */
	public String getHttpMethod() {
		// DropDown returns null while the typed text is no valid entry (allowCustomValues=false)
		return httpMethodCombo.getText();
	}

	/**
	 * Selects an HTTP method.
	 *
	 * A method that is only supported with HTTP/2 (PATCH) switches the HTTP version to HTTP/2, so presets,
	 * YAML, cURL and OpenAPI imports with such a method work independent of the order in which method and
	 * version are set.
	 *
	 * @param method the HTTP method (case-insensitive), or null to keep the current one
	 * @throws IllegalArgumentException if the method is not supported, see {@link #isSupportedHttpMethod(String)}
	 */
	public void setHttpMethod(final String method) {
		if (method != null) {
			if (!isSupportedHttpMethod(method)) {
				// Silently keeping the previous method would send the request with a wrong method later on
				throw new IllegalArgumentException(LangResources.get("unsupportedHttpMethod", method));
			}
			final String normalizedMethod = method.trim().toUpperCase(Locale.ROOT);
			if (!isSupportedHttpMethod(normalizedMethod, httpVersion)) {
				// Also rebuilds the dropdown items, so the method is selectable afterwards
				setHttpVersion(HttpVersion.HTTP_2);
			}
			httpMethodCombo.setText(normalizedMethod);
		}

		checkRequestContentStatus();
	}

	/**
	 * Checks whether an HTTP method is supported with any HTTP version (also the ones only supported with
	 * HTTP/2, like PATCH).
	 *
	 * @param method the HTTP method (case-insensitive), may be null
	 * @return true if the method is supported
	 */
	public static boolean isSupportedHttpMethod(final String method) {
		return isSupportedHttpMethod(method, HttpVersion.HTTP_2);
	}

	/**
	 * Checks whether an HTTP method is offered in the method dropdown for the given HTTP version.
	 *
	 * @param method the HTTP method (case-insensitive), may be null
	 * @param httpVersion the requested HTTP version
	 * @return true if the method is supported with this HTTP version
	 */
	public static boolean isSupportedHttpMethod(final String method, final HttpVersion httpVersion) {
		if (method != null) {
			for (final String httpMethod : getAvailableHttpMethods(httpVersion)) {
				if (httpMethod.equalsIgnoreCase(method.trim())) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Returns the HTTP methods offered in the method dropdown for the given HTTP version.
	 *
	 * @param httpVersion the requested HTTP version
	 * @return the HTTP methods in display order
	 */
	private static List<String> getAvailableHttpMethods(final HttpVersion httpVersion) {
		if (httpVersion == HttpVersion.HTTP_2) {
			final List<String> httpMethods = new ArrayList<>(HTTP_METHODS);
			httpMethods.addAll(HTTP_2_ONLY_METHODS);
			return httpMethods;
		} else {
			return HTTP_METHODS;
		}
	}

	/**
	 * Rebuilds the method dropdown items for the current HTTP version. If the selected method is not
	 * available anymore (PATCH after switching back to HTTP/1.1), GET is selected instead.
	 */
	private void updateHttpMethodItems() {
		if (httpMethodCombo == null) {
			// Called by setHttpVersion() during createUI(), before the method dropdown exists
			return;
		}
		final String currentMethod = httpMethodCombo.getText();
		httpMethodCombo.setItems(getAvailableHttpMethods(httpVersion));
		if (currentMethod != null && isSupportedHttpMethod(currentMethod, httpVersion)) {
			httpMethodCombo.setText(currentMethod);
		} else {
			httpMethodCombo.setText(HTTP_METHODS.get(0));
		}
		checkRequestContentStatus();
	}

	/**
	 * Returns the selected HTTP version to request.
	 *
	 * @return the HTTP version, HTTP/1.1 by default
	 */
	public HttpVersion getHttpVersion() {
		return httpVersion;
	}

	/**
	 * Selects the HTTP version to request and updates the methods offered in the method dropdown (PATCH only
	 * with HTTP/2). If the selected method is not supported by the new version, GET is selected instead.
	 *
	 * @param httpVersion the HTTP version, null for HTTP/1.1
	 * @throws IllegalArgumentException for HTTP/1.0, which cannot be requested
	 */
	public void setHttpVersion(final HttpVersion httpVersion) {
		if (httpVersion == HttpVersion.HTTP_1_0) {
			throw new IllegalArgumentException(LangResources.get("unsupportedHttpVersion", httpVersion.getProtocolName()));
		}
		this.httpVersion = httpVersion == null ? HttpVersion.HTTP_1_1 : httpVersion;
		httpVersionButton.setText(this.httpVersion.getProtocolName());
		updateHttpMethodItems();
	}

	/**
	 * Returns the selected IP version to enforce for the connection.
	 *
	 * @return the IP version mode, {@link IpVersionMode#AUTO} by default
	 */
	public IpVersionMode getIpVersionMode() {
		return ipVersionMode;
	}

	/**
	 * Selects the IP version to enforce for the connection.
	 *
	 * @param ipVersionMode the IP version mode, null for {@link IpVersionMode#AUTO}
	 */
	public void setIpVersionMode(final IpVersionMode ipVersionMode) {
		this.ipVersionMode = ipVersionMode == null ? IpVersionMode.AUTO : ipVersionMode;
		ipVersionButton.setText(getIpVersionButtonText(this.ipVersionMode));
	}

	private static String getIpVersionButtonText(final IpVersionMode ipVersionMode) {
		return ipVersionMode == IpVersionMode.AUTO ? LangResources.get("ipVersionAuto") : ipVersionMode.getDisplayName();
	}

	/**
	 * Parses an HTTP version as stored in presets and export files or given in the GUI. Accepts the
	 * protocol name ("HTTP/2", "HTTP/1.1"), the enum name ("HTTP_2") and the plain version number
	 * ("2", "2.0", "1.1").
	 *
	 * @param value the HTTP version text, may be null
	 * @return the HTTP version, null for a blank value
	 * @throws IllegalArgumentException if the value is no HTTP version that can be requested
	 */
	public static HttpVersion parseHttpVersion(final String value) {
		if (StringUtilities.isBlank(value)) {
			return null;
		}
		final String versionNumber = value.trim().toUpperCase(Locale.ROOT).replaceFirst("^HTTP[/_ -]?", "").replace('_', '.');
		switch (versionNumber) {
			case "1.1":
				return HttpVersion.HTTP_1_1;
			case "2":
			case "2.0":
				return HttpVersion.HTTP_2;
			default:
				throw new IllegalArgumentException(LangResources.get("unsupportedHttpVersion", value));
		}
	}

	/**
	 * Sets the TLS check configuration and updates the TLS check button text.
	 *
	 * @param tlsCheckConfiguration the TLS check configuration
	 */
	public void setTlsCheckConfiguration(final TlsCheckConfiguration tlsCheckConfiguration) {
		this.tlsCheckConfiguration = tlsCheckConfiguration;
		updateTlsCheckButtonText();
	}

	/**
	 * Returns the TLS check configuration.
	 *
	 * @return the TLS check configuration
	 */
	public TlsCheckConfiguration getTlsCheckConfiguration() {
		return tlsCheckConfiguration;
	}

	/**
	 * Returns the preset name entered or selected in the preset dropdown.
	 *
	 * @return the preset name
	 */
	public String getPresetName() {
		return presetCombo.getText();
	}

	/**
	 * Returns the service URL (base URL of the request).
	 *
	 * @return the service URL
	 */
	public String getServiceUrl() {
		return serviceUrlText.getText();
	}

	/**
	 * Returns the service method, which is appended to the service URL separated by "/".
	 * Leading slashes are removed from the field, since the separator is added anyway.
	 *
	 * @return the service method without leading slashes
	 */
	public String getServiceMethod() {
		while (serviceMethodText.getText().startsWith("/")) {
			serviceMethodText.setText(serviceMethodText.getText().substring(1));
		}
		return serviceMethodText.getText();
	}

	/**
	 * Returns the proxy setting.
	 *
	 * @return "DIRECT", "WPAD", a PAC file, a proxy URL like "proxy.example.com:8080", or empty for the default
	 */
	public String getProxyUrl() {
		return proxyUrlCombo.getText();
	}

	/**
	 * Returns whether redirects should be followed.
	 *
	 * @return true if redirects should be followed
	 */
	public boolean isFollowRedirects() {
		return followRedirectsButton.isSelected();
	}

	/**
	 * Returns the maximum number of redirects to follow, regardless of the "follow redirects" checkbox.
	 *
	 * @return the hop limit
	 */
	public int getMaxRedirectHops() {
		return (Integer) maxRedirectHopsSpinner.getValue();
	}

	/**
	 * Combines {@link #isFollowRedirects()} and {@link #getMaxRedirectHops()} into the single int value
	 * expected by {@link HttpRequest#setMaxRedirects(int)}.
	 *
	 * @return 0 to not follow redirects, otherwise the hop limit
	 */
	public int getMaxRedirects() {
		return isFollowRedirects() ? getMaxRedirectHops() : 0;
	}

	/**
	 * Returns the request body text.
	 *
	 * @return the request body
	 */
	public String getRequestBody() {
		return requestBodyText.getText();
	}

	/**
	 * Returns the IdP URL used for fetching an access token.
	 *
	 * @return the IdP URL, or null if none is set
	 */
	public String getIdpUrl() {
		return idpUrl;
	}

	/**
	 * Returns the IdP realm used for fetching an access token.
	 *
	 * @return the realm, or null if none is set
	 */
	public String getIdpRealm() {
		return idpRealm;
	}

	/**
	 * Returns the IdP client ID used for fetching an access token.
	 *
	 * @return the client ID, or null if none is set
	 */
	public String getIdpUsername() {
		return idpUsername;
	}

	/**
	 * Returns the IdP client secret used for fetching an access token.
	 *
	 * @return the client secret (not a copy), or null if none is set
	 */
	public char[] getIdpPassword() {
		return idpPassword;
	}

	/**
	 * Returns whether the IdP client ID and secret should be stored in the request preset.
	 *
	 * @return true if the credentials should be stored
	 */
	public boolean isStoreIdpCredentials() {
		return storeIdpCredentials;
	}

	/**
	 * Returns the HTTP headers, skipping rows without a name.
	 *
	 * @return new map of header name to value, in display order
	 */
	public Map<String, String> getHttpHeaders() {
		return headerSection.getEntries();
	}

	/**
	 * Returns the URL parameters, skipping rows without a name.
	 *
	 * @return new map of parameter name to value, in display order
	 */
	public Map<String, String> getUrlParameters() {
		return urlParamSection.getEntries();
	}

	/**
	 * Returns the HTML form parameters, skipping rows without a name.
	 *
	 * @return new map of parameter name to value, in display order
	 */
	public Map<String, String> getHtmlFormParameters() {
		return htmlFormParamSection.getEntries();
	}

	/**
	 * Sets the preset names offered in the preset dropdown.
	 *
	 * @param presets the preset names in display order, or null for none
	 */
	public void setPresetNames(final List<String> presets) {
		presetNames.clear();
		if (presets != null) {
			presetNames.addAll(presets);
		}
		presetCombo.setItems(presetNames);
	}

	/**
	 * Current preset order, e.g. to persist it after the user reordered
	 * entries via drag&amp;drop in the selection popup.
	 *
	 * @return copy of the preset names in display order
	 */
	public List<String> getPresetNames() {
		return new ArrayList<>(presetNames);
	}

	/**
	 * Sets the listener notified when a preset is selected or entered in the preset dropdown.
	 * Replaces any previously set listener.
	 *
	 * @param listener the listener, or null for none
	 */
	public void addPresetSelectionListener(final Runnable listener) {
		presetSelectionListener = listener;
	}

	/**
	 * Sets the list of preset proxy URLs offered in the proxy URL dropdown,
	 * in addition to the built-in "DIRECT" and "WPAD" special values.
	 *
	 * @param presets the proxy URLs, or null for none
	 */
	public void setProxyUrlPresets(final List<String> presets) {
		proxyUrlPresets.clear();
		if (presets != null) {
			proxyUrlPresets.addAll(presets);
		}

		final List<String> comboItems = new ArrayList<>();
		comboItems.add("DIRECT");
		comboItems.add("WPAD");
		for (final String presetProxyUrl : proxyUrlPresets) {
			if (StringUtilities.isNotBlank(presetProxyUrl) && !comboItems.contains(presetProxyUrl)) {
				comboItems.add(presetProxyUrl);
			}
		}
		proxyUrlCombo.setItems(comboItems);
	}

	/**
	 * Notified with the new preset order whenever the user reorders the
	 * entries via drag&amp;drop in the selection popup. Replaces any previously set listener.
	 *
	 * @param listener the listener, or null for none
	 */
	public void addPresetsReorderedListener(final Consumer<List<String>> listener) {
		presetsReorderedListener = listener;
	}

	/**
	 * Adds a listener to the preset "Save" button.
	 *
	 * @param listener the listener, null is ignored
	 */
	public void addSaveButtonListener(final Runnable listener) {
		if (listener != null) {
			saveButton.addActionListener(event -> listener.run());
		}
	}

	/**
	 * Adds a listener to the preset "Delete" button.
	 *
	 * @param listener the listener, null is ignored
	 */
	public void addDeleteButtonListener(final Runnable listener) {
		if (listener != null) {
			deleteButton.addActionListener(event -> listener.run());
		}
	}

	/**
	 * Sets the text of the preset dropdown.
	 *
	 * @param value preset name to show, or null to clear the preset name field
	 */
	public void setPresetName(final String value) {
		presetCombo.setText(value != null ? value : "");
	}

	/**
	 * Sets the service URL (base URL of the request).
	 *
	 * @param value the service URL, or null to clear the field
	 */
	public void setServiceUrl(final String value) {
		serviceUrlText.setText(value != null ? value : "");
	}

	/**
	 * Sets the service method, which is appended to the service URL separated by "/".
	 *
	 * @param value the service method, or null to clear the field
	 */
	public void setServiceMethod(final String value) {
		serviceMethodText.setText(value != null ? value : "");
	}

	/**
	 * Sets the proxy setting and enables the "show proxy" button for WPAD and PAC file settings.
	 *
	 * @param value "DIRECT", "WPAD", a PAC file, a proxy URL, or null/empty for the default
	 */
	public void setProxyUrl(final String value) {
		proxyUrlCombo.setText(value != null ? value : "");
		updateShowProxyButtonState();
	}

	/**
	 * Sets whether redirects should be followed and enables the hop limit field accordingly.
	 *
	 * @param followRedirects true to follow redirects
	 */
	public void setFollowRedirects(final boolean followRedirects) {
		followRedirectsButton.setSelected(followRedirects);
		maxRedirectHopsSpinner.setEnabled(followRedirects);
	}

	/**
	 * Sets the maximum number of redirects to follow, limited to the range 1 to 999.
	 *
	 * @param maxRedirectHops the hop limit
	 */
	public void setMaxRedirectHops(final int maxRedirectHops) {
		maxRedirectHopsSpinner.setValue(Math.max(1, Math.min(999, maxRedirectHops)));
	}

	/**
	 * Counterpart to {@link #getMaxRedirects()}: 0 disables following, any other value enables it and
	 * sets that hop count (negative values are treated as {@link HttpRequest#DEFAULT_MAX_REDIRECTS}, since this
	 * UI does not offer an "unlimited" option).
	 *
	 * @param maxRedirects 0 to not follow redirects, otherwise the hop limit
	 */
	public void setMaxRedirects(final int maxRedirects) {
		setFollowRedirects(maxRedirects != 0);
		setMaxRedirectHops(maxRedirects > 0 ? maxRedirects : HttpRequest.DEFAULT_MAX_REDIRECTS);
	}

	/**
	 * Sets the request body text.
	 *
	 * @param value the request body, or null to clear the field
	 */
	public void setRequestBody(final String value) {
		requestBodyText.setText(value != null ? value : "");
		requestBodyText.setCaretPosition(0);
	}

	/**
	 * Sets the IdP URL used for fetching an access token.
	 *
	 * @param idpUrl the IdP URL, may be null
	 */
	public void setIdpUrl(final String idpUrl) {
		this.idpUrl = idpUrl;
	}

	/**
	 * Sets the IdP realm used for fetching an access token.
	 *
	 * @param idpRealm the realm, may be null
	 */
	public void setIdpRealm(final String idpRealm) {
		this.idpRealm = idpRealm;
	}

	/**
	 * Sets the IdP client ID used for fetching an access token.
	 *
	 * @param idpUsername the client ID, may be null
	 */
	public void setIdpUsername(final String idpUsername) {
		this.idpUsername = idpUsername;
	}

	/**
	 * Sets the IdP client secret used for fetching an access token.
	 *
	 * @param idpPassword the client secret (not copied), may be null
	 */
	public void setIdpPassword(final char[] idpPassword) {
		this.idpPassword = idpPassword;
	}

	/**
	 * Sets whether the IdP client ID and secret should be stored in the request preset.
	 *
	 * @param storeIdpCredentials true to store the credentials
	 */
	public void setStoreIdpCredentials(final boolean storeIdpCredentials) {
		this.storeIdpCredentials = storeIdpCredentials;
	}

	/**
	 * Replaces the HTTP header rows.
	 *
	 * @param headers header name to value, or null for none
	 */
	public void setHttpHeaders(final Map<String, String> headers) {
		headerSection.setEntries(headers);
		checkRequestContentStatus();
	}

	/**
	 * Replaces the URL parameter rows.
	 *
	 * @param urlParams parameter name to value, or null for none
	 */
	public void setUrlParameters(final Map<String, String> urlParams) {
		urlParamSection.setEntries(urlParams);
		checkRequestContentStatus();
	}

	/**
	 * Replaces the HTML form parameter rows. If there are any, a Content-Type header for HTML forms is
	 * added (unless one exists already) and the request body is disabled.
	 *
	 * @param htmlFormParams parameter name to value, or null for none
	 */
	public void setHtmlFormParameters(final Map<String, String> htmlFormParams) {
		htmlFormParamSection.setEntries(htmlFormParams);
		checkRequestContentStatus();
	}

	private void createOuterScrollArea() {
		content = new ViewportWidthPanel(new GridBagLayout());
		content.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 8));

		createUI();

		outerScrolled = new JScrollPane(content, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		outerScrolled.setBorder(BorderFactory.createEmptyBorder());
		ModernUi.styleScrollBars(outerScrolled, ModernUi.CARD);
		add(outerScrolled, BorderLayout.CENTER);
	}

	/**
	 * Returns the width needed to show the widest row with fixed-size controls (redirect settings, "show proxy",
	 * HTTP version and IP version buttons) completely. The width of the vertical scroll bar is always included,
	 * so the row still fits, when the scroll bar appears later on.
	 *
	 * @return the minimum width of this component in pixels
	 */
	public int getRequiredMinimumWidth() {
		final Insets ownInsets = getInsets();
		final Insets scrollPaneInsets = outerScrolled.getInsets();
		final Insets contentInsets = content.getInsets();
		return redirectsRow.getPreferredSize().width
				+ contentInsets.left + contentInsets.right
				+ scrollPaneInsets.left + scrollPaneInsets.right
				+ ownInsets.left + ownInsets.right
				+ outerScrolled.getVerticalScrollBar().getPreferredSize().width;
	}

	/**
	 * Adds a component as the next full-width row of the content.
	 */
	private void addContentRow(final Component component, final double weighty) {
		final GridBagConstraints constraints = new GridBagConstraints();
		constraints.gridx = 0;
		constraints.gridy = contentRow++;
		constraints.weightx = 1;
		constraints.weighty = weighty;
		constraints.fill = weighty > 0 ? GridBagConstraints.BOTH : GridBagConstraints.HORIZONTAL;
		constraints.anchor = GridBagConstraints.FIRST_LINE_START;
		constraints.insets = new Insets(3, 0, 3, 0);
		content.add(component, constraints);
	}

	private void createUI() {
		createPresetNameSection();

		// Proxy and OpenAPI: label row above the field row, the right column shares its width with the TLS check column below
		proxyUrlCombo = new DropDown()
				.withCaseSensitive(false)
				.withMatchMode(MatchMode.STARTS_WITH)
				.withAllowCustomValues(true)
				.withMessage(LangResources.get("proxyUrlHint"));
		// Enable the "show proxy" button only for WPAD / PAC file proxy settings
		proxyUrlCombo.addActionListener(event -> updateShowProxyButtonState());
		proxyUrlCombo.addValidationListener(valid -> updateShowProxyButtonState());

		openApiButton = new Button("OpenAPI", IconKind.FILE, ButtonStyle.SECONDARY);
		openApiButton.setEnabled(false);
		openApiButton.addActionListener(event -> openApi());

		addContentRow(createLabeledFieldRow(ModernUi.createMutedLabel(LangResources.get("proxyURL")), proxyUrlCombo, new JLabel(" "), openApiButton), 0);

		redirectsRow = new JPanel(new GridBagLayout());
		final GridBagConstraints redirectsConstraints = new GridBagConstraints();
		redirectsConstraints.insets = new Insets(0, 0, 0, 7);
		followRedirectsButton = new JCheckBox(LangResources.get("followRedirects"));
		followRedirectsButton.addActionListener(event -> maxRedirectHopsSpinner.setEnabled(followRedirectsButton.isSelected()));
		redirectsRow.add(followRedirectsButton, redirectsConstraints);
		redirectsRow.add(ModernUi.createMutedLabel(LangResources.get("maxRedirectHops")), redirectsConstraints);
		maxRedirectHopsSpinner = new JSpinner(new SpinnerNumberModel(HttpRequest.DEFAULT_MAX_REDIRECTS, 1, 999, 1));
		// Disabled until "Follow redirects" is checked, since the hop count is meaningless otherwise
		maxRedirectHopsSpinner.setEnabled(false);
		redirectsRow.add(maxRedirectHopsSpinner, redirectsConstraints);

		// Shows the proxy determined via WPAD or PAC file for the current request URL
		showProxyButton = new Button(LangResources.get("showProxy"), IconKind.SEARCH, ButtonStyle.SECONDARY);
		showProxyButton.setToolTipText(LangResources.get("showProxyTooltip"));
		showProxyButton.setEnabled(false);
		showProxyButton.addActionListener(event -> showDeterminedProxy());
		redirectsRow.add(showProxyButton, redirectsConstraints);

		// Each click switches the requested HTTP version between HTTP/1.1 and HTTP/2
		httpVersionButton = new Button(HttpVersion.HTTP_1_1.getProtocolName(), (IconKind) null, ButtonStyle.SECONDARY);
		httpVersionButton.setToolTipText(LangResources.get("httpVersion") + ": " + LangResources.get("httpVersionTooltip"));
		httpVersionButton.getAccessibleContext().setAccessibleName(LangResources.get("httpVersion"));
		// Fixed width for the wider of both texts, so the button does not change its size when toggled
		int httpVersionButtonWidth = 0;
		for (final HttpVersion selectableHttpVersion : new HttpVersion[] { HttpVersion.HTTP_2, HttpVersion.HTTP_1_1 }) {
			httpVersionButton.setText(selectableHttpVersion.getProtocolName());
			httpVersionButtonWidth = Math.max(httpVersionButtonWidth, httpVersionButton.getPreferredSize().width);
		}
		httpVersionButton.setPreferredSize(new Dimension(httpVersionButtonWidth, httpVersionButton.getPreferredSize().height));
		setHttpVersion(HttpVersion.HTTP_1_1);
		httpVersionButton.addActionListener(event -> setHttpVersion(httpVersion == HttpVersion.HTTP_2 ? HttpVersion.HTTP_1_1 : HttpVersion.HTTP_2));
		redirectsRow.add(httpVersionButton, redirectsConstraints);

		// Each click switches the enforced IP version: Auto, IPv4, IPv6
		ipVersionButton = new Button(getIpVersionButtonText(IpVersionMode.AUTO), (IconKind) null, ButtonStyle.SECONDARY);
		ipVersionButton.setToolTipText(LangResources.get("ipVersion") + ": " + LangResources.get("ipVersionTooltip"));
		ipVersionButton.getAccessibleContext().setAccessibleName(LangResources.get("ipVersion"));
		// Fixed width for the widest text, so the button does not change its size when toggled
		int ipVersionButtonWidth = 0;
		for (final IpVersionMode selectableIpVersionMode : IpVersionMode.values()) {
			ipVersionButton.setText(getIpVersionButtonText(selectableIpVersionMode));
			ipVersionButtonWidth = Math.max(ipVersionButtonWidth, ipVersionButton.getPreferredSize().width);
		}
		ipVersionButton.setPreferredSize(new Dimension(ipVersionButtonWidth, ipVersionButton.getPreferredSize().height));
		setIpVersionMode(IpVersionMode.AUTO);
		ipVersionButton.addActionListener(event -> setIpVersionMode(ipVersionMode.next()));
		redirectsRow.add(ipVersionButton, redirectsConstraints);

		redirectsConstraints.weightx = 1;
		redirectsRow.add(Box.createGlue(), redirectsConstraints);
		addContentRow(redirectsRow, 0);

		// Fixed list of HTTP methods: no custom values, no reordering
		httpMethodCombo = new DropDown()
				.withCaseSensitive(false)
				.withMatchMode(MatchMode.STARTS_WITH)
				.withAllowCustomValues(false)
				.withItems(HTTP_METHODS)
				.withText(HTTP_METHODS.get(0));
		httpMethodCombo.addActionListener(event -> checkRequestContentStatus());
		// Invalid (red) text makes getHttpMethod() return null, so re-evaluate on validity changes too
		httpMethodCombo.addValidationListener(valid -> checkRequestContentStatus());

		serviceUrlText = new HintTextField(LangResources.get("serviceUrlHint"));
		ModernUi.styleTextField(serviceUrlText, false);
		serviceUrlText.getDocument().addDocumentListener(new SimpleDocumentListener(() -> openApiButton.setEnabled(StringUtilities.isNotBlank(serviceUrlText.getText()))));

		tlsCheckButton = new Button("", IconKind.LOCK, ButtonStyle.SECONDARY);
		tlsCheckButton.addActionListener(event -> {
			final TlsCheckConfigurationDialog dialog = new TlsCheckConfigurationDialog(getWindow(), RestClient.APPLICATION_NAME, tlsCheckConfiguration.getType(), tlsCheckConfiguration.getTrustoreOrPemFile(), tlsCheckConfiguration.getTrustorePassword(), tlsCheckConfiguration.getCheckCn());
			final TlsCheckConfiguration result = dialog.open();
			if (result != null) {
				setTlsCheckConfiguration(result);
				checkRequestContentStatus();
			}
		});

		final JPanel methodUrlRow = new JPanel(new GridBagLayout());
		final GridBagConstraints methodUrlConstraints = new GridBagConstraints();
		methodUrlConstraints.anchor = GridBagConstraints.LINE_START;
		methodUrlConstraints.fill = GridBagConstraints.HORIZONTAL;
		methodUrlConstraints.insets = new Insets(0, 0, 2, 7);
		methodUrlConstraints.gridy = 0;
		methodUrlConstraints.gridx = 0;
		methodUrlRow.add(ModernUi.createMutedLabel(LangResources.get("httpMethod")), methodUrlConstraints);
		methodUrlConstraints.gridx = 1;
		methodUrlRow.add(ModernUi.createMutedLabel(LangResources.get("serviceURL")), methodUrlConstraints);
		methodUrlConstraints.gridx = 2;
		methodUrlConstraints.insets = new Insets(0, 0, 2, 0);
		methodUrlRow.add(ModernUi.createMutedLabel(LangResources.get("tlsCheck")), methodUrlConstraints);
		methodUrlConstraints.gridy = 1;
		methodUrlConstraints.gridx = 0;
		methodUrlConstraints.insets = new Insets(0, 0, 0, 7);
		methodUrlRow.add(httpMethodCombo, methodUrlConstraints);
		methodUrlConstraints.gridx = 1;
		methodUrlConstraints.weightx = 1;
		methodUrlRow.add(serviceUrlText, methodUrlConstraints);
		methodUrlConstraints.gridx = 2;
		methodUrlConstraints.weightx = 0;
		methodUrlConstraints.insets = new Insets(0, 0, 0, 0);
		methodUrlRow.add(tlsCheckButton, methodUrlConstraints);
		addContentRow(methodUrlRow, 0);

		alignRightColumnButtons();

		addContentRow(ModernUi.createMutedLabel(LangResources.get("serviceMethod")), 0);
		serviceMethodText = new HintTextField(LangResources.get("serviceMethodHint"));
		ModernUi.styleTextField(serviceMethodText, false);
		addContentRow(serviceMethodText, 0);

		final Button headerAddButton = createAddButton();
		headerSection = new KeyValueSection();
		addContentRow(createSectionHeader(LangResources.get("httpRequestHeader"), headerAddButton), 0);
		addContentRow(headerSection.getScrollPane(), 0);
		headerSection.addRow();
		headerAddButton.addActionListener(event -> {
			headerSection.addRow();
			checkRequestContentStatus();
		});

		addContentRow(createHeaderButtonRegion(), 0);

		final Button urlParamAddButton = createAddButton();
		urlParamSection = new KeyValueSection();
		addContentRow(createSectionHeader(LangResources.get("urlParameter"), urlParamAddButton), 0);
		addContentRow(urlParamSection.getScrollPane(), 0);
		urlParamSection.addRow();
		urlParamAddButton.addActionListener(event -> {
			urlParamSection.addRow();
			checkRequestContentStatus();
		});

		htmlFormAddButton = createAddButton();
		htmlFormParamSection = new KeyValueSection();
		addContentRow(createSectionHeader(LangResources.get("htmlFormParameter"), htmlFormAddButton), 0);
		addContentRow(htmlFormParamSection.getScrollPane(), 0);
		htmlFormAddButton.addActionListener(event -> {
			htmlFormParamSection.addRow();
			checkRequestContentStatus();
		});

		addContentRow(createSectionHeader(LangResources.get("requestBody"), null), 0);
		requestBodyText = new JTextArea();
		final JScrollPane requestBodyScrolled = new JScrollPane(requestBodyText);
		ModernUi.styleTextArea(requestBodyText, requestBodyScrolled, false);
		requestBodyScrolled.setPreferredSize(new Dimension(100, LIST_HEIGHT));
		requestBodyScrolled.setMinimumSize(new Dimension(100, LIST_HEIGHT));
		addContentRow(requestBodyScrolled, 1);
	}

	/**
	 * Gives the buttons of the right column (OpenAPI and TLS check) the same
	 * fixed width, wide enough for every possible TLS check text, so both rows
	 * line up and the width does not change when the TLS check type changes.
	 */
	private void alignRightColumnButtons() {
		int width = Math.max(MIN_RIGHT_BUTTON_WIDTH, openApiButton.getPreferredSize().width);
		for (final TlsCheckConfigurationType type : TlsCheckConfigurationType.values()) {
			tlsCheckButton.setText(getTlsCheckButtonText(type));
			width = Math.max(width, tlsCheckButton.getPreferredSize().width);
		}
		updateTlsCheckButtonText();

		openApiButton.setPreferredSize(new Dimension(width, openApiButton.getPreferredSize().height));
		tlsCheckButton.setPreferredSize(new Dimension(width, tlsCheckButton.getPreferredSize().height));
	}

	private static JPanel createLabeledFieldRow(final JLabel leftLabel, final Component leftField, final JLabel rightLabel, final Component rightField) {
		final JPanel row = new JPanel(new GridBagLayout());
		final GridBagConstraints constraints = new GridBagConstraints();
		constraints.anchor = GridBagConstraints.LINE_START;
		constraints.fill = GridBagConstraints.HORIZONTAL;

		constraints.gridy = 0;
		constraints.gridx = 0;
		constraints.insets = new Insets(0, 0, 2, 7);
		row.add(leftLabel, constraints);
		constraints.gridx = 1;
		constraints.insets = new Insets(0, 0, 2, 0);
		row.add(rightLabel, constraints);

		constraints.gridy = 1;
		constraints.gridx = 0;
		constraints.weightx = 1;
		constraints.insets = new Insets(0, 0, 0, 7);
		row.add(leftField, constraints);
		constraints.gridx = 1;
		constraints.weightx = 0;
		constraints.insets = new Insets(0, 0, 0, 0);
		row.add(rightField, constraints);
		return row;
	}

	/**
	 * Bold section title with a thin separator line above it and an optional add button at the right edge.
	 */
	private static JPanel createSectionHeader(final String title, final Button addButton) {
		final JPanel sectionHeader = new JPanel(new BorderLayout());
		sectionHeader.setBorder(BorderFactory.createCompoundBorder(
			BorderFactory.createMatteBorder(1, 0, 0, 0, ModernUi.INNER_BORDER),
			BorderFactory.createEmptyBorder(8, 0, 0, 0)));
		sectionHeader.add(ModernUi.createSectionTitle(title), BorderLayout.CENTER);
		if (addButton != null) {
			sectionHeader.add(addButton, BorderLayout.EAST);
		}
		return sectionHeader;
	}

	/** Small square "+" button for adding a row to a key/value section */
	private static Button createAddButton() {
		final Button addButton = new Button(null, IconKind.PLUS, ButtonStyle.SECONDARY);
		addButton.setPreferredSize(new Dimension(28, 28));
		addButton.getAccessibleContext().setAccessibleName("+");
		return addButton;
	}

	private JPanel createHeaderButtonRegion() {
		final Button addBasicAuthButton = new Button(LangResources.get("addBasicAuth"), IconKind.LOCK, ButtonStyle.SECONDARY);
		addBasicAuthButton.addActionListener(event -> {
			final CredentialsDialog credentialsDialog = new CredentialsDialog(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("enterBasicAuthCredentials"), true, true);
			final Credentials credentials = credentialsDialog.open();
			if (credentials != null) {
				final Map<String, String> httpHeadersMap = getHttpHeaders();
				httpHeadersMap.put(HttpConstants.HTTPHEADERNAME_AUTHORIZATION, HttpUtilities.createBasicAuthenticationHeaderValue(credentials.getUsername(), new String(credentials.getPassword())));
				setHttpHeaders(httpHeadersMap);
			}
		});

		final Button addTokenAuthButton = new Button(LangResources.get("addTokenAuth"), IconKind.LOCK, ButtonStyle.SECONDARY);
		addTokenAuthButton.addActionListener(event -> {
			final String token = new SimpleInputDialog(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("enterAuthToken")).open();
			if (token != null) {
				final Map<String, String> httpHeadersMap = getHttpHeaders();
				httpHeadersMap.put(HttpConstants.HTTPHEADERNAME_AUTHORIZATION, HttpConstants.AUTHORIZATIONHEADER_START_BEARER + " " + token);
				setHttpHeaders(httpHeadersMap);
			}
		});

		final Button createTokenAuthButton = new Button(LangResources.get("fetchIdpToken"), IconKind.LOCK, ButtonStyle.SECONDARY);
		createTokenAuthButton.addActionListener(event -> fetchIdpToken());

		final Button contentTypeButton = new Button(LangResources.get("addContentType"), IconKind.PLUS, ButtonStyle.SECONDARY);
		contentTypeButton.addActionListener(event -> {
			final List<String> contentTypes = new ArrayList<>();
			for (final HttpContentType contentTypeItem : HttpContentType.values()) {
				contentTypes.add(contentTypeItem.getStringRepresentation());
			}
			final String contentType = new ComboSelectionDialog(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("addContentType"), contentTypes).open();
			if (contentType != null) {
				final Map<String, String> httpHeadersMap = getHttpHeaders();
				httpHeadersMap.put(HttpConstants.HTTPHEADERNAME_CONTENTTYPE, contentType);
				setHttpHeaders(httpHeadersMap);
			}
		});

		final Button standardHeaderButton = new Button(LangResources.get("addStandardHeader"), IconKind.PLUS, ButtonStyle.SECONDARY);
		standardHeaderButton.addActionListener(event -> {
			final List<String> standardHeaders = List.of(
					"Accept",
					"Authorization",
					"Cache-Control",
					"Content-Encoding",
					"Content-Length",
					"Content-Type",
					"Cookie",
					"Date",
					"Pragma",
					"Proxy-Authorization",
					"Referer",
					"User-Agent",
					"Proxy-Connection");
			final String standardHeader = new ComboSelectionDialog(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("addStandardHeader"), standardHeaders).open();
			if (standardHeader != null) {
				final Map<String, String> httpHeadersMap = getHttpHeaders();
				httpHeadersMap.put(standardHeader, "");
				setHttpHeaders(httpHeadersMap);
			}
		});

		// Three equally weighted columns: three buttons in the first row, two (the second spanning two columns) in the second
		final JPanel headerButtonRegion = new JPanel(new GridBagLayout());
		final GridBagConstraints constraints = new GridBagConstraints();
		constraints.fill = GridBagConstraints.HORIZONTAL;
		constraints.weightx = 1;
		constraints.insets = new Insets(2, 0, 2, 6);
		constraints.gridy = 0;
		constraints.gridx = 0;
		headerButtonRegion.add(addBasicAuthButton, constraints);
		constraints.gridx = 1;
		headerButtonRegion.add(addTokenAuthButton, constraints);
		constraints.gridx = 2;
		headerButtonRegion.add(createTokenAuthButton, constraints);
		constraints.gridy = 1;
		constraints.gridx = 0;
		headerButtonRegion.add(contentTypeButton, constraints);
		constraints.gridx = 1;
		constraints.gridwidth = 2;
		headerButtonRegion.add(standardHeaderButton, constraints);
		return headerButtonRegion;
	}

	private void fetchIdpToken() {
		try {
			final IdpCredentialsDialog inputDialog = new IdpCredentialsDialog(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("enterIdpCredentials"), idpUrl, idpRealm, idpUsername, idpPassword);
			inputDialog.setRememberCredentials(storeIdpCredentials);
			final Credentials credentials = inputDialog.open();
			if (credentials != null) {
				final String tempIdpUrl = inputDialog.getIdpUrl();
				final String tempIdpRealm = inputDialog.getIdpRealm();
				final String tempIdpUsername = credentials.getUsername();
				final char[] tempIdpPasswordChars = credentials.getPassword();
				final String tempIdpPassword = new String(tempIdpPasswordChars);

				storeIdpCredentials = inputDialog.isRememberCredentials();

				ProxyConfiguration idpProxyConfiguration = null;
				if (StringUtilities.isNotBlank(getProxyUrl())) {
					if ("DIRECT".equalsIgnoreCase(getProxyUrl())) {
						idpProxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.None);
					} else if ("WPAD".equalsIgnoreCase(getProxyUrl())) {
						idpProxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.WPAD);
					} else {
						idpProxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.ProxyURL, getProxyUrl());
					}
				}

				final String idpToken;
				if (tempIdpUrl.endsWith("/token")) {
					idpToken = IdpHelper.acquireAccessToken(tempIdpUrl, tempIdpUsername, tempIdpPassword, null, idpProxyConfiguration);
				} else {
					final String idpTokenEndpointURL = IdpHelper.getIdpTokenEdpointUrl(tempIdpUrl, tempIdpRealm, idpProxyConfiguration);
					idpToken = IdpHelper.acquireAccessToken(idpTokenEndpointURL, tempIdpUsername, tempIdpPassword, null, idpProxyConfiguration);
				}

				if (idpToken != null) {
					final Map<String, String> httpHeadersMap = getHttpHeaders();
					httpHeadersMap.put(HttpConstants.HTTPHEADERNAME_AUTHORIZATION, HttpConstants.AUTHORIZATIONHEADER_START_BEARER + " " + idpToken);
					setHttpHeaders(httpHeadersMap);
				}

				idpUrl = tempIdpUrl;
				idpRealm = tempIdpRealm;
				idpUsername = tempIdpUsername;
				idpPassword = tempIdpPasswordChars;
			}
		} catch (final Exception e) {
			showError(LangResources.get("fetchIdpToken"), e.getMessage());
		}
	}

	/**
	 * Checks whether a proxy setting refers to a PAC file (URL or local file path).
	 *
	 * @param proxySetting the proxy setting from the proxy dropdown, may be null
	 * @return true if the setting is a PAC file
	 */
	private static boolean isPacFileProxySetting(final String proxySetting) {
		if (!StringUtilities.isNotBlank(proxySetting)) {
			return false;
		}
		final String trimmed = proxySetting.trim();
		return trimmed.toLowerCase(Locale.ROOT).endsWith(".pac") || new File(trimmed).isFile();
	}

	/**
	 * Checks whether a proxy setting is the "WPAD" special value.
	 *
	 * @param proxySetting the proxy setting from the proxy dropdown, may be null
	 * @return true if the setting is "WPAD"
	 */
	private static boolean isWpadProxySetting(final String proxySetting) {
		return proxySetting != null && "WPAD".equalsIgnoreCase(proxySetting.trim());
	}

	private void updateShowProxyButtonState() {
		if (showProxyButton != null && proxyUrlCombo != null) {
			final String proxySetting = getProxyUrl();
			showProxyButton.setEnabled(isWpadProxySetting(proxySetting) || isPacFileProxySetting(proxySetting));
		}
	}

	/**
	 * Builds the full request URL from service URL and service method (without URL parameters).
	 */
	private String getRequestTargetUrl() {
		final String serviceUrl = getServiceUrl() == null ? "" : getServiceUrl().trim();
		final String serviceMethod = getServiceMethod();
		if (serviceMethod.isEmpty()) {
			return serviceUrl;
		} else if (serviceUrl.endsWith("/")) {
			return serviceUrl + serviceMethod;
		} else {
			return serviceUrl + "/" + serviceMethod;
		}
	}

	/**
	 * Determines the proxy used for the current request URL via WPAD or PAC file and shows it in a dialog.
	 */
	private void showDeterminedProxy() {
		final String proxySetting = getProxyUrl() == null ? "" : getProxyUrl().trim();

		final ProxyConfiguration proxyConfiguration;
		if (isWpadProxySetting(proxySetting)) {
			proxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.WPAD);
		} else if (isPacFileProxySetting(proxySetting)) {
			proxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.PACURL, proxySetting);
		} else {
			// Text may have been typed without confirming, so the button state can be outdated
			showError(LangResources.get("showProxy"), LangResources.get("noPacOrWpadProxy"));
			return;
		}

		final String targetUrl = getRequestTargetUrl();
		if (!StringUtilities.isNotBlank(targetUrl)) {
			showError(LangResources.get("showProxy"), LangResources.get("serviceUrlMissing"));
			return;
		}

		final Window window = getWindow();
		if (window != null) {
			window.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
		}
		try {
			// May block for a moment (WPAD discovery, PAC download/evaluation)
			final Proxy proxy = proxyConfiguration.getProxy(targetUrl);
			final String proxyText;
			if (proxy == null || proxy.type() == Proxy.Type.DIRECT || proxy.address() == null) {
				proxyText = "DIRECT";
			} else if (proxy.address() instanceof InetSocketAddress) {
				final InetSocketAddress address = (InetSocketAddress) proxy.address();
				// getHostString() avoids a reverse DNS lookup and the "host/ip" format of toString()
				proxyText = proxy.type() + " " + address.getHostString() + ":" + address.getPort();
			} else {
				proxyText = proxy.type() + " " + proxy.address();
			}

			// PAC file / URL the proxy was determined with
			String pacSource;
			if (isWpadProxySetting(proxySetting)) {
				// Found by WPAD discovery, so only known after getProxy() has run
				pacSource = proxyConfiguration.getProxyOrPacUrl();
			} else {
				pacSource = proxySetting;
			}
			if (!StringUtilities.isNotBlank(pacSource)) {
				pacSource = LangResources.get("pacFileUnknown");
			}

			new QuestionDialog(window, RestClient.APPLICATION_NAME, LangResources.get("determinedProxyWithPacFile", targetUrl, proxyText, pacSource), LangResources.get("ok")).open();
		} catch (final Exception e) {
			showError(LangResources.get("showProxy"), e.getMessage());
		} finally {
			if (window != null) {
				window.setCursor(Cursor.getDefaultCursor());
			}
		}
	}

	private void openApi() {
		final SimpleInputDialog dialog = new SimpleInputDialog(getWindow(), RestClient.APPLICATION_NAME, "OpenAPI URL " + LangResources.get("orLocalFilePath"));
		if (getServiceUrl() != null) {
			if (getServiceUrl().endsWith("/")) {
				dialog.setDefaultText(getServiceUrl() + "openapi");
			} else {
				dialog.setDefaultText(getServiceUrl() + "/openapi");
			}
		}
		final String result = dialog.open();
		if (result != null) {
			try {
				final File localFile = new File(result);
				final byte[] openApiContent;
				if (localFile.isFile()) {
					openApiContent = Files.readAllBytes(localFile.toPath());
				} else {
					openApiContent = fetchOpenApiContentFromUrl(result);
				}
				processOpenApiDocument(openApiContent);
			} catch (final Exception e) {
				showError("OpenAPI", e.getMessage());
			}
		}
	}

	private void showError(final String title, final String message) {
		new QuestionDialog(getWindow(), title, message, LangResources.get("ok")).withBackgroundColor(SwingColor.LightRed).open();
	}

	private void createPresetNameSection() {
		addContentRow(ModernUi.createMutedLabel(LangResources.get("preset")), 0);

		presetCombo = new DropDown()
				.withCaseSensitive(false)
				.withMatchMode(MatchMode.CONTAINS)
				.withAllowCustomValues(true)
				.withReorderable(true);
		presetCombo.addItemsReorderedListener(newOrder -> {
			presetNames.clear();
			presetNames.addAll(newOrder);
			if (presetsReorderedListener != null) {
				presetsReorderedListener.accept(getPresetNames());
			}
		});
		presetCombo.addActionListener(event -> {
			if (presetSelectionListener != null) {
				presetSelectionListener.run();
			}
		});

		saveButton = new Button(LangResources.get("save"), IconKind.IMPORT, ButtonStyle.SECONDARY);
		deleteButton = new Button(LangResources.get("delete"), IconKind.TRASH, ButtonStyle.DANGEROUS);

		final JPanel comboButtonRow = new JPanel(new GridBagLayout());
		final GridBagConstraints constraints = new GridBagConstraints();
		constraints.fill = GridBagConstraints.HORIZONTAL;
		constraints.insets = new Insets(0, 0, 0, 5);
		constraints.weightx = 1;
		comboButtonRow.add(presetCombo, constraints);
		constraints.weightx = 0;
		comboButtonRow.add(saveButton, constraints);
		constraints.insets = new Insets(0, 0, 0, 0);
		comboButtonRow.add(deleteButton, constraints);
		addContentRow(comboButtonRow, 0);
	}

	private byte[] fetchOpenApiContentFromUrl(final String url) throws Exception {
		final HttpRequest openApiRequest = new HttpRequest(HttpMethod.GET, url);

		Proxy proxy = null;
		if (StringUtilities.isNotBlank(getProxyUrl())) {
			if ("DIRECT".equalsIgnoreCase(getProxyUrl())) {
				proxy = Proxy.NO_PROXY;
			} else if ("WPAD".equalsIgnoreCase(getProxyUrl())) {
				final ProxyConfiguration requestProxyConfiguration = new ProxyConfiguration(ProxyConfigurationType.WPAD);
				proxy = requestProxyConfiguration.getProxy(openApiRequest.getUrl());
			} else {
				proxy = HttpUtilities.getProxyFromString(getProxyUrl());
			}
		}

		final WorkerSimple<HttpResponse> worker = new ExecuteHttpRequestWorker(null, openApiRequest, proxy, getTlsCheckConfiguration().getTrustManager(), !getTlsCheckConfiguration().getCheckCn(), getIpVersionMode());
		final ProgressDialog<WorkerSimple<HttpResponse>> progressDialog = new ProgressDialog<>(getWindow(), RestClient.APPLICATION_NAME, LangResources.get("sendRequest"), worker);
		final Result dialogResult = progressDialog.open();
		if (dialogResult == Result.CANCELED) {
			return null;
		}
		final HttpResponse httpResponse = worker.get();

		if (httpResponse != null && httpResponse.getHttpCode() == 200) {
			return httpResponse.getContent().trim().getBytes(StandardCharsets.UTF_8);
		} else {
			throw new Exception("Cannot read OpenAPI data. HTTP code: " + (httpResponse == null ? "None" : httpResponse.getHttpCode()));
		}
	}

	private void processOpenApiDocument(final byte[] openApiContent) throws Exception {
		if (openApiContent == null) {
			// e.g. HTTP request was canceled by the user in the progress dialog
			return;
		}

		try (YamlReader reader = new YamlReader(new ByteArrayInputStream(openApiContent))) {
			final JsonNode rootJsonNode = YamlToJsonConverter.convert(reader.readDocument());
			if (!(rootJsonNode instanceof JsonObject)) {
				throw new Exception("OpenAPI document does not contain an object at its root");
			}
			final JsonObject rootJsonObject = (JsonObject) rootJsonNode;

			final JsonNode pathsNode = rootJsonObject.get("paths");
			if (!(pathsNode instanceof JsonObject)) {
				throw new Exception("OpenAPI document does not contain a 'paths' object");
			}
			final JsonObject pathsObject = (JsonObject) pathsNode;

			final List<String> httpMethodNames = List.of("get", "post", "put", "delete", "patch", "head", "options");
			final List<String> paths = new ArrayList<>(pathsObject.keySet());

			// Stage 1: select a path (no HTTP method involved yet)
			final String selectedPathRaw = new ComboSelectionDialog(getWindow(), "OpenAPI paths", LangResources.get("selectServiceMethod"), paths).open();
			if (selectedPathRaw != null) {
				String selectedPath = selectedPathRaw;
				while (selectedPath.startsWith("/")) {
					selectedPath = selectedPath.substring(1);
				}
				setServiceMethod(selectedPath);

				// Stage 2: select one of the HTTP methods available for that path, if any were recognized
				final List<String> availableMethods = new ArrayList<>();
				final Map<String, JsonObject> operationsByMethod = new LinkedHashMap<>();
				if (pathsObject.get(selectedPathRaw) instanceof JsonObject) {
					for (final Entry<String, JsonNode> methodEntry : ((JsonObject) pathsObject.get(selectedPathRaw)).entrySet()) {
						final String methodName = methodEntry.getKey().toLowerCase(Locale.ROOT);
						if (httpMethodNames.contains(methodName) && methodEntry.getValue() instanceof JsonObject) {
							final String methodLabel = methodName.toUpperCase(Locale.ROOT);
							availableMethods.add(methodLabel);
							operationsByMethod.put(methodLabel, (JsonObject) methodEntry.getValue());
						}
					}
				}

				if (availableMethods.size() == 1) {
					applyOpenApiMethodSelection(availableMethods.get(0), operationsByMethod, rootJsonObject);
				} else if (availableMethods.size() > 1) {
					final String selectedHttpMethod = new ComboSelectionDialog(getWindow(), "OpenAPI methods", LangResources.get("selectHttpMethod"), availableMethods).open();
					if (selectedHttpMethod != null) {
						applyOpenApiMethodSelection(selectedHttpMethod, operationsByMethod, rootJsonObject);
					}
				}
			}
		}

		checkRequestContentStatus();
	}

	private void applyOpenApiMethodSelection(final String selectedHttpMethod, final Map<String, JsonObject> operationsByMethod, final JsonObject rootJsonObject) throws Exception {
		setHttpMethod(selectedHttpMethod);

		final String exampleJson = extractJsonExampleFromOperation(operationsByMethod.get(selectedHttpMethod), rootJsonObject);
		if (exampleJson != null) {
			setRequestBody(exampleJson);
		}
	}

	private static String extractJsonExampleFromOperation(final JsonObject operation, final JsonObject rootDocument) throws Exception {
		if (operation == null) {
			return null;
		}

		final JsonNode requestBody = operation.get("requestBody");
		if (!(requestBody instanceof JsonObject)) {
			return null;
		}

		final JsonNode requestContent = ((JsonObject) requestBody).get("content");
		if (!(requestContent instanceof JsonObject)) {
			return null;
		}

		final JsonNode jsonContentNode = ((JsonObject) requestContent).get("application/json");
		if (!(jsonContentNode instanceof JsonObject)) {
			return null;
		}
		final JsonObject jsonContent = (JsonObject) jsonContentNode;

		// 1. Example directly on the media type object (content.application/json.example)
		JsonNode example = jsonContent.get("example");

		// 2. Named examples map (content.application/json.examples.<name>.value)
		if (example == null) {
			final JsonNode examples = jsonContent.get("examples");
			if (examples instanceof JsonObject) {
				for (final JsonNode namedExample : ((JsonObject) examples).values()) {
					if (namedExample instanceof JsonObject) {
						final JsonNode value = ((JsonObject) namedExample).get("value");
						if (value != null) {
							example = value;
							break;
						}
					}
				}
			}
		}

		final JsonNode schemaNode = jsonContent.get("schema");
		if (schemaNode instanceof JsonObject) {
			// 3. Example nested inside the schema object (content.application/json.schema.example)
			//    This is the convention actually used by e.g. simple string request bodies (schema: {type: string, example: "..."})
			if (example == null) {
				example = ((JsonObject) schemaNode).get("example");
			}

			// 4. No explicit example anywhere: generate a placeholder example from the schema itself
			//    (resolves "$ref" against the whole OpenAPI document, e.g. "#/components/schemas/User")
			if (example == null) {
				final JsonSchemaDependencyResolver dependencyResolver = new JsonSchemaDependencyResolver(rootDocument);
				final JsonSchemaExampleGenerator exampleGenerator = new JsonSchemaExampleGenerator(dependencyResolver);
				example = exampleGenerator.generateExample((JsonObject) schemaNode);
			}
		}

		return example == null ? null : toJsonText(example);
	}

	private static String toJsonText(final JsonNode value) throws Exception {
		try (ByteArrayOutputStream output = new ByteArrayOutputStream();
				JsonWriter writer = new JsonWriter(output, StandardCharsets.UTF_8)) {
			writer.add(value);
			writer.flush();
			return new String(output.toByteArray(), StandardCharsets.UTF_8);
		}
	}

	private void checkRequestContentStatus() {
		if (requestBodyText == null || htmlFormParamSection == null || checkingRequestContentStatus) {
			return;
		}

		checkingRequestContentStatus = true;
		try {
			final boolean isGet = "GET".equalsIgnoreCase(getHttpMethod());

			htmlFormParamSection.setEnabled(!isGet);
			htmlFormAddButton.setEnabled(!isGet);
			final String htmlFormToolTip = isGet ? LangResources.get("deactivationHtmlFormParams") : null;
			htmlFormParamSection.getScrollPane().setToolTipText(htmlFormToolTip);
			htmlFormAddButton.setToolTipText(htmlFormToolTip);

			if (isGet) {
				requestBodyText.setEnabled(false);
			} else if (htmlFormParamSection.getRowCount() > 0) {
				requestBodyText.setEnabled(false);

				boolean contentTypeHeaderFound = false;
				final Map<String, String> httpHeaders = getHttpHeaders();
				for (final String headerName : httpHeaders.keySet()) {
					if (HttpConstants.HTTPHEADERNAME_CONTENTTYPE.equalsIgnoreCase(headerName)) {
						contentTypeHeaderFound = true;
						break;
					}
				}

				if (!contentTypeHeaderFound) {
					httpHeaders.put(HttpConstants.HTTPHEADERNAME_CONTENTTYPE, HttpContentType.HtmlForm.getStringRepresentation());
					headerSection.setEntries(httpHeaders);
				}
			} else {
				requestBodyText.setEnabled(true);
			}

			updateTlsCheckButtonText();
		} finally {
			checkingRequestContentStatus = false;
		}
	}

	private void updateTlsCheckButtonText() {
		if (tlsCheckButton != null) {
			tlsCheckButton.setText(getTlsCheckButtonText(tlsCheckConfiguration.getType()));
		}
	}

	private static String getTlsCheckButtonText(final TlsCheckConfigurationType type) {
		switch (type) {
			case AdditionalTrustStoreFile:
				return LangResources.get("AdditionalTrustStoreFile");
			case NoCheck:
				return LangResources.get("NoCheck");
			case RecordingSingleCertificate:
				return LangResources.get("RecordingSingleCertificate");
			case RecordingToTrustStoreFile:
				return LangResources.get("RecordingToTrustStoreFile");
			case SingleCertificate:
				return LangResources.get("SingleCertificate");
			case TrustStoreFile:
				return LangResources.get("TrustStoreFile");
			case SystemTrustStore:
			default:
				return LangResources.get("SystemTrustStore");
		}
	}

	/**
	 * Editable list of "name | value | -" rows in a scroll pane of fixed height,
	 * used for HTTP headers, URL parameters and HTML form parameters.
	 */
	private final class KeyValueSection {
		private final ViewportWidthPanel container = new ViewportWidthPanel(new GridBagLayout());
		private final JScrollPane scrollPane;
		private final List<KeyValueRow> rows = new ArrayList<>();
		private boolean enabled = true;

		private KeyValueSection() {
			scrollPane = new JScrollPane(container, ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
			scrollPane.setPreferredSize(new Dimension(100, LIST_HEIGHT));
			scrollPane.setMinimumSize(new Dimension(100, LIST_HEIGHT));
			container.setBackground(ModernUi.CARD);
			ModernUi.styleScrollPane(scrollPane, ModernUi.CARD);
			relayout();
		}

		private JScrollPane getScrollPane() {
			return scrollPane;
		}

		private int getRowCount() {
			return rows.size();
		}

		private KeyValueRow addRow() {
			final KeyValueRow row = new KeyValueRow();
			row.setEnabled(enabled);
			rows.add(row);
			relayout();
			return row;
		}

		private void removeRow(final KeyValueRow row) {
			rows.remove(row);
			relayout();
			checkRequestContentStatus();
		}

		private void setEntries(final Map<String, String> entries) {
			rows.clear();
			if (entries != null) {
				for (final Map.Entry<String, String> entry : entries.entrySet()) {
					final KeyValueRow row = new KeyValueRow();
					row.nameText.setText(entry.getKey());
					row.valueText.setText(entry.getValue());
					row.setEnabled(enabled);
					rows.add(row);
				}
			}
			relayout();
		}

		/**
		 * Rows with a non-blank name, in display order
		 */
		private Map<String, String> getEntries() {
			final Map<String, String> map = new LinkedHashMap<>();
			for (final KeyValueRow row : rows) {
				if (!row.nameText.getText().isBlank()) {
					map.put(row.nameText.getText(), row.valueText.getText());
				}
			}
			return map;
		}

		private void setEnabled(final boolean enabled) {
			this.enabled = enabled;
			for (final KeyValueRow row : rows) {
				row.setEnabled(enabled);
			}
		}

		private void relayout() {
			container.removeAll();

			int rowIndex = 0;
			for (final KeyValueRow row : rows) {
				final GridBagConstraints constraints = new GridBagConstraints();
				constraints.gridy = rowIndex++;
				constraints.insets = new Insets(1, 2, 1, 2);

				constraints.gridx = 0;
				container.add(row.nameText, constraints);

				constraints.gridx = 1;
				constraints.weightx = 1;
				constraints.fill = GridBagConstraints.HORIZONTAL;
				container.add(row.valueText, constraints);

				constraints.gridx = 2;
				constraints.weightx = 0;
				constraints.fill = GridBagConstraints.NONE;
				container.add(row.removeButton, constraints);
			}

			// Keeps the rows at the top
			final GridBagConstraints fillerConstraints = new GridBagConstraints();
			fillerConstraints.gridy = rowIndex;
			fillerConstraints.weighty = 1;
			container.add(Box.createGlue(), fillerConstraints);

			container.revalidate();
			container.repaint();
		}

		private final class KeyValueRow {
			private final HintTextField nameText = new HintTextField(LangResources.get("nameHint"));
			private final HintTextField valueText = new HintTextField(LangResources.get("valueHint"));
			private final Button removeButton = new Button(null, IconKind.CLOSE, ButtonStyle.SECONDARY);

			private KeyValueRow() {
				ModernUi.styleTextField(nameText, false);
				ModernUi.styleTextField(valueText, false);
				final int rowHeight = nameText.getPreferredSize().height;
				nameText.setPreferredSize(new Dimension(KEY_FIELD_WIDTH, rowHeight));
				// GridBagLayout falls back to minimum sizes when the preferred sizes do not fit,
				// which would otherwise squeeze the name field until no text is visible anymore
				nameText.setMinimumSize(new Dimension(KEY_FIELD_MIN_WIDTH, rowHeight));
				valueText.setPreferredSize(new Dimension(VALUE_FIELD_PREFERRED_WIDTH, rowHeight));
				// Full name as tooltip, since long names are cut off in the field
				nameText.getDocument().addDocumentListener(new SimpleDocumentListener(() -> nameText.setToolTipText(StringUtilities.isNotBlank(nameText.getText()) ? nameText.getText() : null)));
				// Square remove button as high as the text fields
				removeButton.setPreferredSize(new Dimension(rowHeight, rowHeight));
				removeButton.setMinimumSize(new Dimension(rowHeight, rowHeight));
				removeButton.setToolTipText("-");
				removeButton.getAccessibleContext().setAccessibleName("-");
				removeButton.addActionListener(event -> removeRow(this));
			}

			private void setEnabled(final boolean rowEnabled) {
				nameText.setEnabled(rowEnabled);
				valueText.setEnabled(rowEnabled);
				removeButton.setEnabled(rowEnabled);
			}
		}
	}

	/**
	 * DocumentListener that runs the same action for every text change.
	 */
	private static final class SimpleDocumentListener implements DocumentListener {
		private final Runnable action;

		private SimpleDocumentListener(final Runnable action) {
			this.action = action;
		}

		@Override
		public void insertUpdate(final DocumentEvent event) {
			action.run();
		}

		@Override
		public void removeUpdate(final DocumentEvent event) {
			action.run();
		}

		@Override
		public void changedUpdate(final DocumentEvent event) {
			// Attribute changes only
		}
	}
}