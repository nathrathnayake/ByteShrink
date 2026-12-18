package dev.nath.byteshrink;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.text.NumberFormat;

/** Read-only report of verified candidates and the ZIP actually saved. */
final class ArchiveResultPanel extends JPanel {
    ArchiveResultPanel(ArchiveService.Result result) {
        super(new BorderLayout(0, 12));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        NumberFormat numbers = NumberFormat.getIntegerInstance();
        NumberFormat percent = NumberFormat.getNumberInstance();
        percent.setMinimumFractionDigits(1);
        percent.setMaximumFractionDigits(1);
        JPanel summary = new JPanel();
        summary.setLayout(new BoxLayout(summary, BoxLayout.Y_AXIS));
        JLabel heading = new JLabel("ZIP created and verified");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 17f));
        summary.add(heading);
        summary.add(new JLabel("Archive: " + ArchiveText.escape(result.archive().toString())));
        summary.add(new JLabel(result.fileCount() + " files • " + result.directoryCount() + " folders • "
                + numbers.format(result.inputBytes()) + " input bytes • " + numbers.format(result.archiveBytes()) + " ZIP bytes"));
        summary.add(new JLabel(result.bytesSaved() > 0 ? "Saved " + numbers.format(result.bytesSaved())
                + " bytes (" + percent.format(result.percentSaved()) + "%)."
                : result.bytesSaved() == 0 ? "The ZIP is the same size as the input."
                : "The ZIP is " + numbers.format(-result.bytesSaved()) + " bytes larger than the input."));
        summary.add(new JLabel("Saved compression level: " + result.level()));
        if (result.reproducible()) summary.add(new JLabel(ArchiveText.REPRODUCIBLE_LAYOUT));
        if (result.targetBytes() != null) {
            summary.add(new JLabel("Target: " + numbers.format(result.targetBytes()) + " bytes • "
                    + (result.targetMet() ? "met" : "could not be reached losslessly")));
        }
        add(summary, BorderLayout.NORTH);

        DefaultTableModel model = new DefaultTableModel(
                new String[] { "Level", "ZIP (bytes)", "Saved (bytes)", "Target", "Saved ZIP" }, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
            @Override public Class<?> getColumnClass(int column) {
                return switch (column) {
                    case 0 -> Integer.class;
                    case 1, 2 -> Long.class;
                    case 4 -> Boolean.class;
                    default -> String.class;
                };
            }
        };
        for (ArchiveService.Trial trial : result.trials()) {
            model.addRow(new Object[] { trial.level(), trial.archiveBytes(), result.inputBytes() - trial.archiveBytes(),
                    result.targetBytes() == null ? "Not set" : trial.archiveBytes() <= result.targetBytes() ? "Met" : "Over",
                    trial.level() == result.level() });
        }
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);
        table.setRowHeight(24);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(700, Math.min(320, Math.max(80, result.trials().size() * 24 + 30))));
        add(scroll, BorderLayout.CENTER);
        JPanel notes = new JPanel();
        notes.setLayout(new BoxLayout(notes, BoxLayout.Y_AXIS));
        notes.add(new JLabel("Every listed candidate passed entry, size, and CRC verification."));
        notes.add(new JLabel("The smallest tested ZIP was saved. Equal sizes keep the first tested level."));
        notes.add(new JLabel("Negative saved bytes mean ZIP overhead made that candidate larger than the input."));
        add(notes, BorderLayout.SOUTH);
    }
}
