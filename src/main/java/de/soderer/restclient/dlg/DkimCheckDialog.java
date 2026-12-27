package de.soderer.restclient.dlg;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.Arrays;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;

import de.soderer.network.dkim.DkimPrivateKeyReader;
import de.soderer.network.dkim.DkimPrivateKeyReader.PasswordRequiredException;
import de.soderer.network.dns.DnsInformationCollector;
import de.soderer.restclient.helper.DkimCheck;
import de.soderer.swing.modern.Button;
import de.soderer.swing.modern.ButtonStyle;
import de.soderer.swing.modern.IconKind;
import de.soderer.swing.modern.ModalDialog;
import de.soderer.swing.modern.ModernUi;
import de.soderer.utilities.LangResources;
import de.soderer.utilities.StringUtilities;

/**
 * Dialog for the DKIM key check: domain, optional selectors and optional private key file with password.
 * {@link #open()} returns the valid input including the private key already read, or null if canceled.
 *
 * @serial exclude
 */
public class DkimCheckDialog extends ModalDialog<DkimCheckDialog.DkimCheckInput> {
	private static final long serialVersionUID = 1932756610284475934L;

	/**
	 * Input of the dialog.
	 *
	 * @param domain the signing domain
	 * @param selectors the selectors, empty to try the usual ones
	 * @param privateKey the private key, null if no file was selected
	 * @param privateKeyPath path of the private key file, null if no file was selected
	 */
	public record DkimCheckInput(String domain, List<String> selectors, PrivateKey privateKey, String privateKeyPath) {
	}

	private final HintTextField domainText;
	private final HintTextField selectorText;
	private final HintTextField keyFileText;
	private final JPasswordField passwordText;
	private final JLabel errorLabel;

	/**
	 * Creates the dialog.
	 *
	 * @param parent parent window
	 * @param title window title
	 * @param defaultDomain initial domain, may be null
	 */
	public DkimCheckDialog(final Window parent, final String title, final String defaultDomain) {
		super(parent, title, IconKind.LOCK);

		domainText = createTextField(LangResources.get("dkimDomainHint"));
		domainText.setText(defaultDomain == null ? "" : defaultDomain);
		selectorText = createTextField(LangResources.get("dkimSelectorHint"));
		keyFileText = createTextField(LangResources.get("dkimKeyFileHint"));
		passwordText = new JPasswordField();
		ModernUi.styleTextField(passwordText, false);

		final Button browseButton = new Button(LangResources.get("browse"), IconKind.FOLDER, ButtonStyle.SECONDARY);
		browseButton.addActionListener(event -> {
			final JFileChooser fileChooser = new JFileChooser();
			if (fileChooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
				keyFileText.setText(fileChooser.getSelectedFile().getAbsolutePath());
			}
		});

		errorLabel = new JLabel(" ");
		errorLabel.setForeground(ModernUi.DANGER);

		final JPanel panel = new JPanel(new GridBagLayout());
		panel.setOpaque(false);
		addRow(panel, 0, LangResources.get("dkimDomain"), domainText, null);
		addRow(panel, 1, LangResources.get("dkimSelectorLabel"), selectorText, null);
		addRow(panel, 2, LangResources.get("dkimKeyFile"), keyFileText, browseButton);
		addRow(panel, 3, LangResources.get("password"), passwordText, null);
		addRow(panel, 4, null, errorLabel, null);
		getContentArea().add(panel);

		final Button okButton = addButton(LangResources.get("dkimCheckStart"), null, ButtonStyle.PRIMARY, null);
		okButton.addActionListener(event -> confirm());
		final Button cancelButton = addButton(LangResources.get("cancel"), null, ButtonStyle.SECONDARY, null);
		cancelButton.addActionListener(event -> {
			returnValue = null;
			dispose();
		});
		getRootPane().setDefaultButton(okButton);

		pack();
		setLocationRelativeTo(getOwner());
	}

	private static HintTextField createTextField(final String hint) {
		final HintTextField textField = new HintTextField(hint);
		textField.setColumns(34);
		ModernUi.styleTextField(textField, false);
		return textField;
	}

	private static void addRow(final JPanel panel, final int row, final String label, final JComponent field, final Button trailingButton) {
		final GridBagConstraints constraints = new GridBagConstraints();
		constraints.gridy = row;
		constraints.gridx = 0;
		constraints.anchor = GridBagConstraints.LINE_START;
		constraints.insets = new Insets(3, 0, 3, 8);
		if (label != null) {
			panel.add(ModernUi.createMutedLabel(label + ":"), constraints);
		}

		constraints.gridx = 1;
		constraints.weightx = 1;
		constraints.fill = GridBagConstraints.HORIZONTAL;
		constraints.gridwidth = trailingButton == null ? 2 : 1;
		constraints.insets = new Insets(3, 0, 3, trailingButton == null ? 0 : 8);
		panel.add(field, constraints);

		if (trailingButton != null) {
			constraints.gridx = 2;
			constraints.weightx = 0;
			constraints.gridwidth = 1;
			constraints.insets = new Insets(3, 0, 3, 0);
			panel.add(trailingButton, constraints);
		}
	}

	/**
	 * Validates the input, reads the private key and closes the dialog, or shows the error in the dialog.
	 */
	private void confirm() {
		final String domain;
		try {
			// Also accepts a URL or an email address
			domain = DnsInformationCollector.getHost(domainText.getText());
		} catch (@SuppressWarnings("unused") final IllegalArgumentException e) {
			showError(LangResources.get("dkimInvalidDomain"));
			return;
		}

		PrivateKey privateKey = null;
		String privateKeyPath = null;
		if (StringUtilities.isNotBlank(keyFileText.getText())) {
			privateKeyPath = keyFileText.getText().trim();
			final char[] password = passwordText.getPassword();
			try {
				privateKey = DkimPrivateKeyReader.readPrivateKey(Path.of(privateKeyPath), password);
			} catch (@SuppressWarnings("unused") final PasswordRequiredException e) {
				showError(LangResources.get("dkimPasswordRequired"));
				passwordText.requestFocusInWindow();
				return;
			} catch (final Exception e) {
				showError(LangResources.get("dkimKeyFileInvalid", e.getMessage()));
				return;
			} finally {
				Arrays.fill(password, '\0');
			}
		}

		returnValue = new DkimCheckInput(domain, DkimCheck.splitSelectors(selectorText.getText()), privateKey, privateKeyPath);
		dispose();
	}

	private void showError(final String text) {
		errorLabel.setText(text);
		pack();
	}
}
