package de.soderer.restclient.dlg;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import javax.swing.DefaultListModel;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.filechooser.FileNameExtensionFilter;

import de.soderer.network.tls.TlsCertificate;
import de.soderer.restclient.helper.TlsQuery;
import de.soderer.restclient.helper.TlsQuery.CertificateDescription;
import de.soderer.restclient.helper.TlsQuery.TlsQueryResult;
import de.soderer.swing.modern.Button;
import de.soderer.swing.modern.ButtonStyle;
import de.soderer.swing.modern.HeaderStyle;
import de.soderer.swing.modern.IconKind;
import de.soderer.swing.modern.ModalDialog;
import de.soderer.swing.modern.ModernUi;
import de.soderer.swing.modern.QuestionDialog;
import de.soderer.utilities.LangResources;

/**
 * Shows the TLS information of a server: a list with the overview and the certificates, and the details of the
 * selected entry. The certificates can be saved as PEM files.
 *
 * @serial exclude
 */
public class TlsInformationDialog extends ModalDialog<Boolean> {
	private static final long serialVersionUID = 5130274986127430918L;

	private final transient TlsQueryResult tlsQueryResult;
	private final JList<String> entryList;
	private final JTextArea detailsText;
	private final Button saveCertificateButton;
	private final JLabel statusLabel;

	/**
	 * Creates the dialog.
	 *
	 * @param parent parent window
	 * @param tlsQueryResult the TLS information to show
	 */
	public TlsInformationDialog(final Window parent, final TlsQueryResult tlsQueryResult) {
		super(parent, LangResources.get("tlsInformationFor", tlsQueryResult.host()), IconKind.LOCK);
		this.tlsQueryResult = tlsQueryResult;
		if (!tlsQueryResult.successful()) {
			setHeaderStyle(HeaderStyle.DANGER);
		}

		final DefaultListModel<String> entries = new DefaultListModel<>();
		entries.addElement(createEntry(LangResources.get("tlsOverview"), tlsQueryResult.host()));
		for (final CertificateDescription certificateDescription : tlsQueryResult.certificates()) {
			entries.addElement(createEntry(certificateDescription.title(), getDisplayName(certificateDescription.certificate())));
		}
		entryList = new JList<>(entries);
		entryList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		entryList.setFont(ModernUi.baseFont().deriveFont(Font.PLAIN));
		entryList.setForeground(ModernUi.TEXT);
		entryList.setSelectionBackground(ModernUi.ACCENT_LIGHT);
		entryList.setSelectionForeground(ModernUi.TEXT);
		entryList.addListSelectionListener(event -> showSelectedEntry());
		final JScrollPane entryScrollPane = new JScrollPane(entryList, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
		ModernUi.styleScrollPane(entryScrollPane, ModernUi.CARD);
		entryScrollPane.setPreferredSize(new Dimension(250, 440));

		detailsText = new JTextArea();
		detailsText.setEditable(false);
		detailsText.setLineWrap(true);
		detailsText.setWrapStyleWord(true);
		final JScrollPane detailsScrollPane = new JScrollPane(detailsText);
		ModernUi.styleTextArea(detailsText, detailsScrollPane, true);
		detailsScrollPane.setPreferredSize(new Dimension(640, 440));

		statusLabel = new JLabel(" ");
		statusLabel.setFont(ModernUi.baseFont());

		((BorderLayout) getContentArea().getLayout()).setHgap(10);
		getContentArea().add(entryScrollPane, BorderLayout.WEST);
		getContentArea().add(detailsScrollPane, BorderLayout.CENTER);
		getContentArea().add(statusLabel, BorderLayout.SOUTH);

		saveCertificateButton = addLeftButton(LangResources.get("tlsSaveCertificate"), IconKind.EXPORT, ButtonStyle.SECONDARY, event -> saveSelectedCertificate());
		final Button saveChainButton = addLeftButton(LangResources.get("tlsSaveChain"), IconKind.EXPORT, ButtonStyle.SECONDARY,
				event -> save(tlsQueryResult.certificates().stream().map(CertificateDescription::certificate).toList(), tlsQueryResult.host() + "-chain"));
		saveChainButton.setEnabled(tlsQueryResult.certificates().size() > 1);
		addLeftButton(LangResources.get("tlsCopy"), IconKind.COPY, ButtonStyle.SECONDARY, event -> {
			getToolkit().getSystemClipboard().setContents(new StringSelection(tlsQueryResult.getText()), null);
			showStatus(LangResources.get("tlsCopied"), false);
		});
		final Button closeButton = addButton(LangResources.get("close"), null, ButtonStyle.PRIMARY, event -> {
			returnValue = true;
			dispose();
		});
		getRootPane().setDefaultButton(closeButton);

		entryList.setSelectedIndex(0);
		pack();
		setMinimumSize(new Dimension(getPreferredSize().width, 360));
		setLocationRelativeTo(getOwner());
	}

	private static String createEntry(final String title, final String subtitle) {
		return "<html><div style='padding:5px 6px'><b>" + ModernUi.escapeHtml(title) + "</b><br>" + ModernUi.escapeHtml(subtitle) + "</div></html>";
	}

	/** The common name, or the complete name if there is none. Control characters of foreign data are replaced */
	private static String getDisplayName(final TlsCertificate certificate) {
		final String commonName = TlsQuery.getCommonName(certificate);
		return (commonName == null ? certificate.getSubject() : commonName).replaceAll("\\p{C}", "?");
	}

	/**
	 * Returns the selected certificate, null if the overview is selected.
	 */
	private CertificateDescription getSelectedCertificate() {
		return entryList.getSelectedIndex() <= 0 ? null : tlsQueryResult.certificates().get(entryList.getSelectedIndex() - 1);
	}

	private void showSelectedEntry() {
		final CertificateDescription certificateDescription = getSelectedCertificate();
		detailsText.setText(certificateDescription == null ? tlsQueryResult.overview() : certificateDescription.text());
		detailsText.setCaretPosition(0);
		saveCertificateButton.setEnabled(certificateDescription != null);
		statusLabel.setText(" ");
	}

	private void saveSelectedCertificate() {
		final CertificateDescription certificateDescription = getSelectedCertificate();
		if (certificateDescription != null) {
			save(List.of(certificateDescription.certificate()), entryList.getSelectedIndex() == 1 ? tlsQueryResult.host() : getDisplayName(certificateDescription.certificate()));
		}
	}

	private void save(final List<TlsCertificate> certificates, final String defaultName) {
		final JFileChooser fileChooser = new JFileChooser();
		final FileNameExtensionFilter fileFilter = new FileNameExtensionFilter(LangResources.get("tlsPemFile") + " (*.pem)", "pem");
		fileChooser.addChoosableFileFilter(fileFilter);
		fileChooser.setFileFilter(fileFilter);
		fileChooser.setSelectedFile(new File(fileChooser.getCurrentDirectory(), createFileName(defaultName)));
		if (fileChooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
			return;
		}

		File file = fileChooser.getSelectedFile();
		if (!file.getName().contains(".")) {
			file = new File(file.getParentFile(), file.getName() + ".pem");
		}
		if (file.exists()) {
			final Integer answer = new QuestionDialog(this, getTitle(), LangResources.get("overwriteExistingFile", file.getAbsolutePath()), LangResources.get("yes"), LangResources.get("cancel")).open();
			if (answer == null || answer != 0) {
				return;
			}
		}

		try {
			Files.writeString(file.toPath(), TlsQuery.createPem(certificates), StandardCharsets.US_ASCII);
			showStatus(LangResources.get("tlsSaved", file.getAbsolutePath()), false);
		} catch (final Exception e) {
			showStatus(LangResources.get("tlsSaveFailed", e.getClass().getSimpleName() + ": " + e.getMessage()), true);
		}
	}

	/** Host names and names of authorities may contain characters which are not allowed in file names */
	static String createFileName(final String name) {
		return name.replaceAll("[^\\p{L}\\p{N}._-]+", "_") + ".pem";
	}

	private void showStatus(final String text, final boolean isError) {
		statusLabel.setForeground(isError ? ModernUi.DANGER : ModernUi.SUCCESS);
		statusLabel.setText(text);
		statusLabel.setToolTipText(text);
	}
}
