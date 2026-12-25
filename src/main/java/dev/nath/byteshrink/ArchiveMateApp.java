package dev.nath.byteshrink;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.datatransfer.DataFlavor;
import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Desktop entry point for ByteShrink. */
public final class ArchiveMateApp {
    private static final String CLI_USAGE = "Usage: java -jar byteshrink.jar --cli --output archive.zip [--level 0-9] [--target-mb size] [--compare] [--reproducible] [--dry-run] [--quiet] [--json] [--] <file-or-folder>...";
    private static final String INSPECT_USAGE = "Usage: java -jar byteshrink.jar --inspect <archive.zip> [--json]";
    private static final String VERIFY_USAGE = "Usage: java -jar byteshrink.jar --verify [--json] [--] <archive.zip> <original-file-or-folder>...";

    private final JFrame frame = new JFrame("ByteShrink — File Compressor");
    private final DefaultListModel<Path> inputModel = new DefaultListModel<>();
    private final JList<Path> inputList = new JList<>(inputModel);
    private final JTextField outputField = new JTextField();
    private final JTextField targetField = new JTextField(9);
    private final JCheckBox compareLevelsBox = new JCheckBox("Compare all levels and keep the smallest ZIP");
    private final JCheckBox reproducibleBox = new JCheckBox("Reproducible ZIP (sorted entries, fixed timestamps)");
    private final JSlider levelSlider = new JSlider(0, 9, 9);
    private final JLabel levelLabel = new JLabel("9 — Maximum compression");
    private final JLabel statusLabel = new JLabel("Add files or folders to get started.");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JButton addFilesButton = new JButton("Add files");
    private final JButton addFolderButton = new JButton("Add folder");
    private final JButton browseOutputButton = new JButton("Browse…");
    private final JButton inspectButton = new JButton("Inspect ZIP…");
    private final JButton verifyButton = new JButton("Verify with inputs…");
    private final JButton previewButton = new JButton("Preview ZIP…");
    private final JButton removeButton = new JButton("Remove selected");
    private final JButton clearButton = new JButton("Clear");
    private final JButton compressButton = new JButton("Create ZIP archive");
    private final JButton cancelButton = new JButton("Cancel");
    private SwingWorker<?, ProgressUpdate> worker;

    private record ProgressUpdate(int step, int steps, long done, long total, String detail) {}
    private record CompressionRequest(List<Path> inputs, Path destination, int level, Long targetBytes,
                                      boolean compareLevels, boolean reproducible) {}

    private ArchiveMateApp() {
        buildWindow();
        bindActions();
    }

    public static void main(String[] args) {
        if (args.length > 0 && isHelp(args[0])) {
            printCliHelp();
            return;
        }
        if (args.length > 0 && "--inspect".equals(args[0])) {
            runInspectCli(args);
            return;
        }
        if (args.length > 0 && "--verify".equals(args[0])) {
            runVerifyCli(args);
            return;
        }
        if (args.length > 0 && "--cli".equals(args[0])) {
            runCli(args);
            return;
        }
        if (args.length > 0) {
            System.err.println("ByteShrink: Unrecognized launch argument '" + ArchiveText.escape(args[0])
                    + "'. Use --cli, --inspect, --verify, or --help.");
            System.err.println(CLI_USAGE);
            System.err.println(INSPECT_USAGE);
            System.err.println(VERIFY_USAGE);
            System.exit(2);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            setLookAndFeel();
            new ArchiveMateApp().frame.setVisible(true);
        });
    }

    private static void setLookAndFeel() {
        try {
            for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
                if ("Nimbus".equals(info.getName())) {
                    UIManager.setLookAndFeel(info.getClassName());
                    return;
                }
            }
        } catch (Exception ignored) {
            // Use the platform's default Swing theme.
        }
    }

    private void buildWindow() {
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setMinimumSize(new Dimension(700, 720));
        frame.setSize(780, 800);
        frame.setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setBorder(new EmptyBorder(24, 28, 22, 28));
        root.setBackground(new Color(247, 249, 252));
        frame.setContentPane(root);

        JPanel heading = new JPanel();
        heading.setOpaque(false);
        heading.setLayout(new BoxLayout(heading, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("ByteShrink");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 28f));
        title.setForeground(new Color(25, 43, 67));
        JLabel subtitle = new JLabel("Create ZIP archives, inspect contents, or verify them against originals.");
        subtitle.setForeground(new Color(91, 105, 123));
        subtitle.setBorder(new EmptyBorder(4, 0, 0, 0));
        heading.add(title);
        heading.add(subtitle);
        root.add(heading, BorderLayout.NORTH);

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.add(buildInputsCard());
        content.add(Box.createVerticalStrut(14));
        content.add(buildOptionsCard());
        root.add(content, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(0, 8));
        footer.setOpaque(false);
        statusLabel.setForeground(new Color(71, 85, 105));
        progressBar.setStringPainted(true);
        progressBar.setString("Ready");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        cancelButton.setEnabled(false);
        compressButton.setForeground(Color.WHITE);
        compressButton.setBackground(new Color(31, 94, 176));
        compressButton.setFocusPainted(false);
        JPanel reviewButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        reviewButtons.setOpaque(false);
        reviewButtons.add(inspectButton);
        verifyButton.setToolTipText("Compare a ZIP with the original files and folders in the input list, without changing files.");
        reviewButtons.add(verifyButton);
        previewButton.setToolTipText("Review planned ZIP entries and sizes without creating or changing files.");
        reviewButtons.add(previewButton);
        buttons.add(cancelButton);
        buttons.add(compressButton);
        JPanel actions = new JPanel(new java.awt.GridLayout(2, 1, 0, 8));
        actions.setOpaque(false);
        actions.add(reviewButtons);
        actions.add(buttons);
        footer.add(statusLabel, BorderLayout.NORTH);
        footer.add(progressBar, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.SOUTH);
        root.add(footer, BorderLayout.SOUTH);
    }

    private JPanel buildInputsCard() {
        JPanel card = card();
        card.setLayout(new BorderLayout(0, 10));
        card.add(sectionLabel("1. Choose what to compress (or drop items into the list)"), BorderLayout.NORTH);
        inputList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        inputList.setVisibleRowCount(7);
        inputList.setToolTipText("Drop files or folders here to add them to the archive.");
        inputList.setTransferHandler(new TransferHandler() {
            @Override
            public boolean canImport(TransferSupport support) {
                return inputList.isEnabled() && support.isDrop() && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override
            public boolean importData(TransferSupport support) {
                if (!canImport(support)) return false;
                try {
                    Object data = support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (!(data instanceof List<?> files)) return false;
                    int added = 0;
                    int skipped = 0;
                    for (Object item : files) {
                        if (item instanceof File file && Files.exists(file.toPath())) {
                            if (addInput(file.toPath())) added++;
                            else skipped++;
                        } else {
                            skipped++;
                        }
                    }
                    if (added == 0) {
                        statusLabel.setText("No new files or folders were added.");
                        return false;
                    }
                    String count = added == 1 ? "1 item" : added + " items";
                    String skippedLabel = skipped == 1 ? "item" : "items";
                    String skippedNote = skipped == 0 ? "" : " (" + skipped + " unsupported or duplicate " + skippedLabel + " skipped)";
                    statusLabel.setText("Added " + count + skippedNote + ".");
                    return true;
                } catch (Exception ex) {
                    statusLabel.setText("Could not read the dropped items.");
                    return false;
                }
            }
        });
        inputList.setCellRenderer((list, value, index, selected, focus) -> {
            JLabel row = new JLabel(value.toString());
            row.setBorder(new EmptyBorder(7, 9, 7, 9));
            row.setOpaque(true);
            row.setBackground(selected ? new Color(224, 237, 252) : Color.WHITE);
            row.setForeground(new Color(44, 58, 78));
            return row;
        });
        JScrollPane listScroll = new JScrollPane(inputList);
        listScroll.setPreferredSize(new Dimension(600, 175));
        listScroll.setBorder(BorderFactory.createLineBorder(new Color(221, 228, 237)));
        card.add(listScroll, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        actions.add(addFilesButton);
        actions.add(addFolderButton);
        actions.add(removeButton);
        actions.add(clearButton);
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildOptionsCard() {
        JPanel card = card();
        card.setLayout(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 0, 7, 10);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        c.gridx = 0; c.gridy = 0; c.gridwidth = 3; c.weightx = 1;
        card.add(sectionLabel("2. Set the output and compression"), c);

        c.gridwidth = 1; c.gridy = 1; c.gridx = 0; c.weightx = 0;
        card.add(new JLabel("Save ZIP as"), c);
        c.gridx = 1; c.weightx = 1;
        outputField.setEditable(false);
        outputField.setBackground(Color.WHITE);
        outputField.setToolTipText("Choose where the new ZIP archive will be saved.");
        card.add(outputField, c);
        c.gridx = 2; c.weightx = 0; c.insets = new Insets(5, 0, 7, 0);
        browseOutputButton.addActionListener(e -> chooseOutput());
        card.add(browseOutputButton, c);

        c.insets = new Insets(5, 0, 7, 10);
        c.gridy = 2; c.gridx = 0;
        card.add(new JLabel("Compression level"), c);
        c.gridx = 1; c.gridwidth = 2; c.weightx = 1;
        levelSlider.setMajorTickSpacing(3);
        levelSlider.setPaintTicks(true);
        levelSlider.setPaintLabels(true);
        levelSlider.setToolTipText("Used for a single-level run. Comparison and target-size mode test all ten levels.");
        levelSlider.addChangeListener(e -> updateLevelLabel());
        JPanel levelPanel = new JPanel(new BorderLayout(8, 0));
        levelPanel.setOpaque(false);
        levelPanel.add(levelSlider, BorderLayout.CENTER);
        levelLabel.setPreferredSize(new Dimension(190, 24));
        levelPanel.add(levelLabel, BorderLayout.EAST);
        card.add(levelPanel, c);

        c.gridy = 3; c.gridx = 0; c.gridwidth = 1; c.weightx = 0;
        card.add(new JLabel("Try to fit under"), c);
        c.gridx = 1; c.weightx = 0;
        targetField.setToolTipText("Optional target size in MB. ByteShrink tests all ZIP levels and uses the smallest result.");
        card.add(targetField, c);
        c.gridx = 2;
        card.add(new JLabel("MB (optional)"), c);

        c.gridy = 4; c.gridx = 0; c.gridwidth = 3; c.weightx = 1;
        compareLevelsBox.setOpaque(false);
        compareLevelsBox.setToolTipText("Write and verify levels 0–9 even without a target size, then save the smallest ZIP.");
        card.add(compareLevelsBox, c);

        c.gridy = 5;
        reproducibleBox.setOpaque(false);
        reproducibleBox.setToolTipText("Sort ZIP names and store timestamps as 2000-01-01 00:00 for repeatable builds. Original file times are unchanged.");
        card.add(reproducibleBox, c);

        c.gridy = 6;
        JLabel hint = new JLabel("Comparison and target mode test all ten levels. Lossless targets remain best effort.");
        hint.setForeground(new Color(91, 105, 123));
        hint.setFont(hint.getFont().deriveFont(11f));
        card.add(hint, c);
        return card;
    }

    private JPanel card() {
        JPanel panel = new JPanel();
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(224, 230, 238)),
                new EmptyBorder(15, 16, 14, 16)));
        panel.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
        return panel;
    }

    private JLabel sectionLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 14f));
        label.setForeground(new Color(32, 48, 70));
        return label;
    }

    private void bindActions() {
        addFilesButton.addActionListener(e -> chooseInputs(false));
        addFolderButton.addActionListener(e -> chooseInputs(true));
        removeButton.addActionListener(e -> removeSelectedInputs(inputModel, inputList.getSelectedIndices()));
        clearButton.addActionListener(e -> inputModel.clear());
        compressButton.addActionListener(e -> startCompression());
        inspectButton.addActionListener(e -> chooseInspection());
        verifyButton.addActionListener(e -> chooseSourceVerification());
        previewButton.addActionListener(e -> startPreview());
        cancelButton.addActionListener(e -> { if (worker != null) worker.cancel(true); });
    }

    static void removeSelectedInputs(DefaultListModel<Path> inputs, int[] selectedIndices) {
        // JList returns ascending indices; removing from the end keeps earlier indices valid.
        for (int i = selectedIndices.length - 1; i >= 0; i--) {
            inputs.remove(selectedIndices[i]);
        }
    }

    private void chooseInputs(boolean directoriesOnly) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(directoriesOnly ? "Add a folder" : "Add files");
        chooser.setFileSelectionMode(directoriesOnly ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
        chooser.setMultiSelectionEnabled(!directoriesOnly);
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            if (directoriesOnly) addInput(chooser.getSelectedFile().toPath());
            else for (var file : chooser.getSelectedFiles()) addInput(file.toPath());
        }
    }

    private boolean addInput(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        for (int i = 0; i < inputModel.size(); i++) if (inputModel.get(i).equals(normalized)) return false;
        inputModel.addElement(normalized);
        if (outputField.getText().isBlank()) {
            Path parent = normalized.getParent();
            outputField.setText((parent == null ? Path.of("compressed-archive.zip") : parent.resolve("compressed-archive.zip")).toString());
        }
        return true;
    }

    private void chooseOutput() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save compressed archive");
        chooser.setSelectedFile(Path.of(outputField.getText().isBlank() ? "compressed-archive.zip" : outputField.getText()).toFile());
        chooser.setFileFilter(new FileNameExtensionFilter("ZIP archive (*.zip)", "zip"));
        if (chooser.showSaveDialog(frame) == JFileChooser.APPROVE_OPTION) {
            Path selected = chooser.getSelectedFile().toPath();
            if (!selected.getFileName().toString().toLowerCase().endsWith(".zip")) selected = Path.of(selected + ".zip");
            outputField.setText(selected.toAbsolutePath().normalize().toString());
        }
    }

    private void chooseInspection() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Inspect and verify a ZIP archive");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setFileFilter(new FileNameExtensionFilter("ZIP archive (*.zip)", "zip"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        Path archive = chooser.getSelectedFile().toPath();
        setBusy(true);
        statusLabel.setText("Reading and verifying ZIP contents…");
        progressBar.setValue(0);
        progressBar.setString("Starting inspection");
        worker = new SwingWorker<ArchiveInspector.Result, ProgressUpdate>() {
            @Override
            protected ArchiveInspector.Result doInBackground() throws Exception {
                return new ArchiveInspector().inspect(archive,
                        (done, total, detail) -> publish(new ProgressUpdate(0, 1, done, total, detail)), this::isCancelled);
            }
            @Override
            protected void process(List<ProgressUpdate> updates) {
                if (!isCancelled()) displayProgress(updates);
            }
            @Override
            protected void done() {
                setBusy(false);
                try {
                    ArchiveInspector.Result result = get();
                    progressBar.setValue(100);
                    progressBar.setString("Verified");
                    statusLabel.setText("ZIP contents verified. No files were extracted or changed.");
                    JOptionPane pane = new JOptionPane(new ArchiveInspectionPanel(result), JOptionPane.PLAIN_MESSAGE);
                    JDialog dialog = pane.createDialog(frame, "ZIP inspection");
                    dialog.setResizable(true);
                    dialog.setVisible(true);
                    dialog.dispose();
                } catch (CancellationException error) {
                    progressBar.setString("Cancelled");
                    statusLabel.setText("Inspection cancelled. The ZIP was not changed.");
                } catch (Exception error) {
                    progressBar.setString("Error");
                    statusLabel.setText("ZIP inspection failed. The ZIP was not changed.");
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    showError(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void chooseSourceVerification() {
        if (inputModel.isEmpty()) { showError("Add the original files or folders to the input list first."); return; }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Verify a ZIP against the input files and folders");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        chooser.setFileFilter(new FileNameExtensionFilter("ZIP archive (*.zip)", "zip"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        Path archive = chooser.getSelectedFile().toPath();
        List<Path> originals = List.copyOf(java.util.Collections.list(inputModel.elements()));
        setBusy(true);
        progressBar.setIndeterminate(true);
        progressBar.setString("Verifying…");
        statusLabel.setText("Verifying ZIP integrity and comparing original files…");
        worker = new SwingWorker<ArchiveSourceVerifier.Result, ProgressUpdate>() {
            @Override protected ArchiveSourceVerifier.Result doInBackground() throws Exception {
                return new ArchiveSourceVerifier().verify(originals, archive,
                        detail -> publish(new ProgressUpdate(0, 1, 0, 1, detail)), this::isCancelled);
            }
            @Override protected void process(List<ProgressUpdate> updates) {
                if (!isCancelled()) statusLabel.setText(updates.get(updates.size() - 1).detail());
            }
            @Override protected void done() {
                setBusy(false);
                progressBar.setIndeterminate(false);
                try {
                    ArchiveSourceVerifier.Result result = get();
                    progressBar.setValue(100);
                    progressBar.setString(result.matches() ? "Match" : "Differences");
                    statusLabel.setText(result.matches() ? "ZIP matches the selected originals. No files were changed."
                            : "Differences found. No files were changed.");
                    JOptionPane pane = new JOptionPane(new ArchiveVerificationPanel(result), JOptionPane.PLAIN_MESSAGE);
                    JDialog dialog = pane.createDialog(frame, "ZIP source verification");
                    dialog.setResizable(true);
                    dialog.setVisible(true);
                    dialog.dispose();
                } catch (CancellationException error) {
                    progressBar.setString("Cancelled");
                    statusLabel.setText("Source verification cancelled. No files were changed.");
                } catch (Exception error) {
                    progressBar.setString("Error");
                    statusLabel.setText("Source verification failed. No files were changed.");
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    showError(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void displayProgress(List<ProgressUpdate> updates) {
        ProgressUpdate update = updates.get(updates.size() - 1);
        double fraction = update.total() == 0 ? 1 : Math.min(1, (double) update.done() / update.total());
        int percent = (int) Math.round(((double) update.step() + fraction) * 100 / update.steps());
        percent = Math.max(0, Math.min(100, percent));
        progressBar.setValue(percent);
        progressBar.setString(percent + "%");
        statusLabel.setText(update.detail());
    }

    private CompressionRequest readCompressionRequest() {
        if (inputModel.isEmpty()) { showError("Add at least one file or folder first."); return null; }
        if (outputField.getText().isBlank()) { showError("Choose where to save the ZIP archive."); return null; }
        Path destination = Path.of(outputField.getText()).toAbsolutePath().normalize();

        Long targetBytes;
        try {
            String rawTarget = targetField.getText().trim();
            targetBytes = rawTarget.isEmpty() ? null : parseTargetBytes(rawTarget);
        } catch (IllegalArgumentException ex) {
            showError(ex.getMessage());
            return null;
        }

        List<Path> inputs = new ArrayList<>();
        for (int i = 0; i < inputModel.size(); i++) inputs.add(inputModel.get(i));
        return new CompressionRequest(List.copyOf(inputs), destination, levelSlider.getValue(), targetBytes,
                compareLevelsBox.isSelected(), reproducibleBox.isSelected());
    }

    private void startPreview() {
        CompressionRequest request = readCompressionRequest();
        if (request == null) return;
        setBusy(true);
        statusLabel.setText("Scanning inputs for ZIP preview…");
        progressBar.setValue(0);
        progressBar.setIndeterminate(true);
        progressBar.setString("Scanning inputs…");
        worker = new SwingWorker<ArchiveService.Preview, ProgressUpdate>() {
            @Override
            protected ArchiveService.Preview doInBackground() throws Exception {
                return new ArchiveService().preview(request.inputs(), request.destination(), request.level(),
                        request.targetBytes(), request.compareLevels(), request.reproducible(), this::isCancelled);
            }
            @Override
            protected void done() {
                setBusy(false);
                progressBar.setIndeterminate(false);
                try {
                    ArchiveService.Preview preview = get();
                    progressBar.setValue(100);
                    progressBar.setString("Preview ready");
                    statusLabel.setText("Preview ready. No files were created or changed.");
                    JOptionPane pane = new JOptionPane(new ArchivePreviewPanel(preview), JOptionPane.PLAIN_MESSAGE);
                    JDialog dialog = pane.createDialog(frame, "ZIP preview");
                    dialog.setResizable(true);
                    dialog.setVisible(true);
                    dialog.dispose();
                } catch (CancellationException error) {
                    progressBar.setString("Cancelled");
                    statusLabel.setText("Preview cancelled. No files were created or changed.");
                } catch (Exception error) {
                    progressBar.setString("Error");
                    statusLabel.setText("ZIP preview failed. No files were created or changed.");
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    showError(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void startCompression() {
        CompressionRequest request = readCompressionRequest();
        if (request == null) return;
        Path destination = request.destination();
        if (Files.exists(destination) && JOptionPane.showConfirmDialog(frame,
                "This file already exists. Replace it?", "Confirm replacement", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        List<Path> inputs = request.inputs();
        int level = request.level();
        Long targetBytes = request.targetBytes();
        boolean compareLevels = request.compareLevels();
        boolean reproducible = request.reproducible();
        setBusy(true);
        statusLabel.setText(compareLevels || targetBytes != null ? "Testing ZIP levels 0–9 to find the smallest archive…"
                : "Creating and verifying the ZIP archive…");
        progressBar.setValue(0);
        progressBar.setString("Starting");

        worker = new SwingWorker<ArchiveService.Result, ProgressUpdate>() {
            @Override
            protected ArchiveService.Result doInBackground() throws Exception {
                return new ArchiveService().compress(inputs, destination, level, targetBytes, compareLevels, reproducible,
                        (step, steps, done, total, detail) -> publish(new ProgressUpdate(step, steps, done, total, detail)),
                        this::isCancelled);
            }
            @Override
            protected void process(List<ProgressUpdate> updates) {
                if (!isCancelled()) displayProgress(updates);
            }
            @Override
            protected void done() {
                setBusy(false);
                try {
                    ArchiveService.Result result = get();
                    progressBar.setValue(100);
                    progressBar.setString("Complete");
                    statusLabel.setText("Archive created and verified.");
                    showResult(result);
                } catch (CancellationException ex) {
                    progressBar.setString("Cancelled");
                    statusLabel.setText("Compression cancelled. The source files are unchanged.");
                } catch (Exception ex) {
                    progressBar.setString("Error");
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    statusLabel.setText("Could not create the archive.");
                    showError(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        };
        worker.execute();
    }

    private void showResult(ArchiveService.Result result) {
        JOptionPane pane = new JOptionPane(new ArchiveResultPanel(result), JOptionPane.PLAIN_MESSAGE);
        JDialog dialog = pane.createDialog(frame, "Compression complete");
        dialog.setResizable(true);
        dialog.setVisible(true);
        dialog.dispose();
    }

    private void updateLevelLabel() {
        int value = levelSlider.getValue();
        String name = value == 0 ? "Store only" : value <= 2 ? "Fast" : value <= 6 ? "Balanced" : "Maximum compression";
        levelLabel.setText(value + " — " + name);
    }

    private void setBusy(boolean busy) {
        inspectButton.setEnabled(!busy);
        verifyButton.setEnabled(!busy);
        previewButton.setEnabled(!busy);
        browseOutputButton.setEnabled(!busy);
        inputList.setEnabled(!busy);
        addFilesButton.setEnabled(!busy);
        addFolderButton.setEnabled(!busy);
        removeButton.setEnabled(!busy);
        clearButton.setEnabled(!busy);
        compressButton.setEnabled(!busy);
        cancelButton.setEnabled(busy);
        levelSlider.setEnabled(!busy);
        targetField.setEnabled(!busy);
        compareLevelsBox.setEnabled(!busy);
        reproducibleBox.setEnabled(!busy);
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(frame, message, "ByteShrink", JOptionPane.ERROR_MESSAGE);
    }

    private static String humanBytes(long bytes) {
        if (bytes < 1_000) return bytes + " B";
        String[] units = { "kB", "MB", "GB", "TB" };
        double value = bytes;
        int unit = -1;
        do { value /= 1_000.0; unit++; } while (value >= 1_000 && unit < units.length - 1);
        return new DecimalFormat("0.00").format(value) + " " + units[unit];
    }

    private static boolean isHelp(String argument) {
        return "--help".equals(argument) || "-h".equals(argument);
    }

    /** Parses decimal MB without expanding out-of-range exponents into huge integers. */
    static long parseTargetBytes(String rawTarget) {
        try {
            BigDecimal bytes = new BigDecimal(rawTarget).multiply(BigDecimal.valueOf(1_000_000L));
            // Check before rounding: setScale(0) can otherwise allocate enormous powers of ten.
            BigDecimal exclusiveLimit = BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.ONE);
            if (bytes.compareTo(BigDecimal.ONE) < 0 || bytes.compareTo(exclusiveLimit) >= 0) {
                throw new IllegalArgumentException("The target size in MB must be at least 0.000001 and less than 9223372036854.775808.");
            }
            return bytes.setScale(0, RoundingMode.DOWN).longValueExact();
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new IllegalArgumentException("Enter a valid target size in MB, such as 25 or 0.5.", ex);
        }
    }

    private static void printCliHelp() {
        System.out.println(CLI_USAGE);
        System.out.println(INSPECT_USAGE);
        System.out.println(VERIFY_USAGE);
        System.out.println("""

                Options:
                  --output <path>     Destination ZIP archive (required).
                  --level <0-9>       Single-run level; defaults to 9. Ignored when comparing levels.
                  --target-mb <size>  Try every level and keep the smallest verified ZIP.
                  --compare          Compare all ten levels without requiring a target size.
                  --reproducible     Sort entries and store fixed 2000-01-01 timestamps.
                  --dry-run          Preview entries and uncompressed sizes without creating files.
                  --quiet            Suppress compression progress; keep summaries and errors.
                  --json             Print one UTF-8 JSON report instead of text (all CLI modes).
                  --help, -h          Show this help without opening the desktop app.
                  --                  Treat all remaining arguments as input paths.

                Inspection mode:
                  --inspect <path> [--json]
                                       List and verify an existing ZIP without extracting or changing files.
                                       This is a standalone mode; do not combine it with --cli options.
                                       Use --inspect -- <path> for literal option-like filenames.

                Source verification mode:
                  --verify [--json] <zip> <originals>...
                                       Verify ZIP integrity and compare with original files/folders.
                                       Use the same top-level inputs as compression.
                                       Use -- before literal option-like paths.
                                       Exit 0 for a match, 1 for differences or verification errors.

                Target sizes are best effort: lossless compression cannot guarantee a chosen size.
                Original input files are left untouched.
                Unknown options are errors. Use -- before input paths that begin with -.
                Preview reads metadata only; compression scans inputs again before writing.
                JSON reports use schemaVersion 1. Progress and errors stay on standard error.

                Example:
                  java -jar byteshrink.jar --cli --output backup.zip --level 9 ./Documents
                """);
    }

    private static void runInspectCli(String[] args) {
        List<String> paths = new ArrayList<>();
        boolean json = false;
        boolean literal = false;
        for (int index = 1; index < args.length; index++) {
            String value = args[index];
            if (!literal && "--".equals(value)) { literal = true; continue; }
            if (!literal && "--json".equals(value)) { json = true; continue; }
            if (!literal && isHelp(value)) { printCliHelp(); return; }
            paths.add(value);
        }
        if (paths.size() != 1 || paths.get(0).isBlank()) {
            System.err.println(INSPECT_USAGE);
            System.exit(2);
            return;
        }
        try {
            ArchiveInspector.Result result = new ArchiveInspector().inspect(Path.of(paths.get(0)),
                    (done, total, detail) -> {
                        int percent = total == 0 ? 100 : (int) Math.min(100, Math.round(done * 100.0 / total));
                        System.err.print("\r" + percent + "%  " + detail + "       ");
                    }, () -> false);
            System.err.println();
            if (json) { printJson(ArchiveJson.inspection(result)); return; }
            System.out.println("Verified ZIP: " + ArchiveText.escape(result.archive().toString()));
            System.out.println("Files: " + result.fileCount() + " | Folders: " + result.directoryCount()
                    + " | Contents: " + humanBytes(result.contentBytes()) + " | ZIP: " + humanBytes(result.archiveBytes()));
            System.out.println("TYPE\tSIZE_BYTES\tCOMPRESSED_BYTES\tCRC32\tENTRY");
            for (ArchiveInspector.Entry entry : result.entries()) {
                System.out.println((entry.directory() ? "DIR" : "FILE") + "\t" + entry.size() + "\t"
                        + entry.compressedSize() + "\t" + String.format("%08X", entry.crc32()) + "\t" + entry.displayName());
            }
        } catch (Exception error) {
            System.err.println("\nByteShrink: " + ArchiveText.errorMessage(error));
            System.exit(1);
        }
    }

    private static void runVerifyCli(String[] args) {
        if (args.length > 1 && isHelp(args[1])) { printCliHelp(); return; }
        List<Path> paths = new ArrayList<>();
        boolean json = false;
        try {
            boolean literal = false;
            for (int index = 1; index < args.length; index++) {
                String value = args[index];
                if (!literal && "--".equals(value)) { literal = true; continue; }
                if (!literal && "--json".equals(value)) { json = true; continue; }
                if (!literal && isHelp(value)) { printCliHelp(); return; }
                if (value.isBlank()) throw new IllegalArgumentException("Archive and original paths must not be blank.");
                if (!literal && value.startsWith("-")) {
                    throw new IllegalArgumentException("Unknown verification option: " + ArchiveText.escape(value)
                            + ". Use -- before literal paths.");
                }
                paths.add(Path.of(value));
            }
            if (paths.size() < 2) throw new IllegalArgumentException("Specify a ZIP archive and at least one original file or folder.");
        } catch (IllegalArgumentException error) {
            System.err.println("ByteShrink: " + ArchiveText.errorMessage(error));
            System.err.println(VERIFY_USAGE);
            System.exit(2);
            return;
        }
        try {
            Path archive = paths.remove(0);
            ArchiveSourceVerifier.Result result = new ArchiveSourceVerifier().verify(paths, archive,
                    detail -> System.err.print("\r" + detail + "       "), () -> false);
            System.err.println();
            if (json) printJson(ArchiveJson.verification(result));
            else {
                System.out.println("Verified ZIP: " + ArchiveText.escape(result.archive().toString()));
                System.out.println("Source comparison: " + (result.matches() ? "MATCH" : "DIFFERENT"));
                System.out.println("Matched entries: " + result.matchedEntries() + " | Differences: " + result.differences());
                System.out.println("STATUS\tSOURCE_TYPE\tZIP_TYPE\tSOURCE_BYTES\tZIP_BYTES\tENTRY");
                for (ArchiveSourceVerifier.Entry entry : result.entries()) {
                    System.out.println(entry.status() + "\t" + entry.sourceType() + "\t" + entry.zipType()
                            + "\t" + (entry.sourceBytes() == null ? "-" : entry.sourceBytes().toString())
                            + "\t" + (entry.zipBytes() == null ? "-" : entry.zipBytes().toString()) + "\t" + entry.displayName());
                }
            }
            if (!result.matches()) System.exit(1);
        } catch (Exception error) {
            System.err.println("\nByteShrink: " + ArchiveText.errorMessage(error));
            System.exit(1);
        }
    }

    private static String requireCliValue(String[] args, int index) {
        if (index >= args.length || args[index].isBlank() || args[index].startsWith("--") || isHelp(args[index])) {
            throw new IllegalArgumentException("Missing value for " + args[index - 1] + ".");
        }
        return args[index];
    }

    private static void printJson(String document) {
        System.out.writeBytes((document + "\n").getBytes(StandardCharsets.UTF_8));
        System.out.flush();
    }

    private static void printPreview(ArchiveService.Preview preview) {
        System.out.println("Dry run: no files were created or changed.");
        System.out.println("Planned ZIP: " + ArchiveText.escape(preview.archive().toString()));
        System.out.println("Files: " + preview.fileCount() + " | Folders: " + preview.directoryCount()
                + " | Uncompressed bytes: " + preview.inputBytes());
        System.out.println(preview.targetBytes() != null
                ? "ZIP levels: 0–9 | Target bytes: " + preview.targetBytes() + " (best effort)"
                : preview.compareLevels() ? "ZIP levels: 0–9 | Keep smallest verified ZIP" : "ZIP level: " + preview.level());
        if (preview.reproducible()) System.out.println(ArchiveText.REPRODUCIBLE_LAYOUT);
        System.out.println("Metadata only: compressed size and content integrity are not checked. Compression scans inputs again.");
        System.out.println("TYPE\tSIZE_BYTES\tENTRY\tSOURCE");
        for (ArchiveService.PlannedEntry entry : preview.entries()) {
            System.out.println((entry.directory() ? "DIR" : "FILE") + "\t" + entry.size() + "\t"
                    + entry.displayName() + "\t" + ArchiveText.escape(entry.source().toString()));
        }
    }

    private static void printComparison(ArchiveService.Result result) {
        System.out.println("LEVEL\tZIP_BYTES\tSAVED_BYTES\tTARGET\tSELECTED");
        for (ArchiveService.Trial trial : result.trials()) {
            String target = result.targetBytes() == null ? "n/a" : trial.archiveBytes() <= result.targetBytes() ? "met" : "over";
            System.out.println(trial.level() + "\t" + trial.archiveBytes() + "\t" + (result.inputBytes() - trial.archiveBytes())
                    + "\t" + target + "\t" + (trial.level() == result.level() ? "yes" : "no"));
        }
    }

    private static void runCli(String[] args) {
        if (args.length > 1 && isHelp(args[1])) {
            printCliHelp();
            return;
        }
        if (args.length == 1) {
            System.err.println(CLI_USAGE);
            System.exit(2);
        }
        Path output = null;
        int level = 9;
        Long targetBytes = null;
        boolean dryRun = false;
        boolean compareLevels = false;
        boolean reproducible = false;
        boolean quiet = false;
        boolean json = false;
        List<Path> inputs = new ArrayList<>();
        try {
            boolean inputPathsOnly = false;
            for (int i = 1; i < args.length; i++) {
                if (inputPathsOnly) {
                    inputs.add(Path.of(args[i]));
                    continue;
                }
                switch (args[i]) {
                    case "--output" -> output = Path.of(requireCliValue(args, ++i));
                    case "--level" -> level = Integer.parseInt(requireCliValue(args, ++i));
                    case "--target-mb" -> targetBytes = parseTargetBytes(requireCliValue(args, ++i));
                    case "--help", "-h" -> { printCliHelp(); return; }
                    case "--dry-run" -> dryRun = true;
                    case "--compare" -> compareLevels = true;
                    case "--reproducible" -> reproducible = true;
                    case "--quiet" -> quiet = true;
                    case "--json" -> json = true;
                    case "--" -> inputPathsOnly = true;
                    default -> {
                        if (args[i].startsWith("-")) {
                            throw new IllegalArgumentException("Unknown option: " + args[i]
                                    + ". Use -- before input paths that begin with '-'.");
                        }
                        inputs.add(Path.of(args[i]));
                    }
                }
            }
            if (output == null) throw new IllegalArgumentException("Specify --output archive.zip.");
            if (dryRun) {
                ArchiveService.Preview preview = new ArchiveService().preview(inputs, output, level, targetBytes, compareLevels, reproducible, () -> false);
                if (json) printJson(ArchiveJson.preview(preview));
                else printPreview(preview);
                return;
            }
            ArchiveService.ProgressListener progress = quiet ? null : (step, steps, done, total, detail) -> {
                int percent = (int) Math.round(((double) step + (double) done / Math.max(1, total)) * 100 / steps);
                System.err.print("\r" + Math.min(100, percent) + "%  " + ArchiveText.escape(detail) + "       ");
            };
            ArchiveService.Result result = new ArchiveService().compress(inputs, output, level, targetBytes, compareLevels, reproducible,
                    progress, () -> false);
            if (!quiet) System.err.println();
            if (json) { printJson(ArchiveJson.compression(result)); return; }
            System.out.println("Created and verified " + ArchiveText.escape(result.archive().toString()));
            System.out.println("Input: " + humanBytes(result.inputBytes()) + " | ZIP: " + humanBytes(result.archiveBytes()));
            System.out.println(result.bytesSaved() >= 0 ? "Saved " + humanBytes(result.bytesSaved())
                    : "Archive added " + humanBytes(-result.bytesSaved()));
            if (targetBytes != null && !result.targetMet()) System.out.println("Requested maximum was not achievable losslessly.");
            System.out.println("Compression level: " + result.level());
            if (result.reproducible()) System.out.println(ArchiveText.REPRODUCIBLE_LAYOUT);
            if (result.trials().size() > 1) printComparison(result);
        } catch (Exception ex) {
            System.err.println("ByteShrink: " + ArchiveText.errorMessage(ex));
            System.exit(1);
        }
    }
}
