package dev.nath.byteshrink;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableRowSorter;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.Locale;

/** Read-only source-comparison report, including a filter that leaves the full result unchanged. */
final class ArchiveVerificationPanel extends JPanel {
    ArchiveVerificationPanel(ArchiveSourceVerifier.Result result) {
        super(new BorderLayout(0, 12));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JPanel summary = new JPanel();
        summary.setLayout(new BoxLayout(summary, BoxLayout.Y_AXIS));
        JLabel heading = new JLabel(result.matches() ? "ZIP matches original files" : "ZIP differs from original files");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD, 17f));
        summary.add(heading);
        summary.add(new JLabel("Archive: " + ArchiveText.escape(result.archive().toString())));
        summary.add(new JLabel("ZIP integrity verified • " + result.matchedEntries() + " matching entries • "
                + result.differences() + " differences • " + result.archiveBytes() + " ZIP bytes"));

        DefaultTableModel model = new DefaultTableModel(
                new String[] { "Entry", "Status", "Source type", "ZIP type", "Source bytes", "ZIP bytes" }, 0) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
            @Override public Class<?> getColumnClass(int column) { return column >= 4 ? Long.class : String.class; }
        };
        for (ArchiveSourceVerifier.Entry entry : result.entries()) {
            model.addRow(new Object[] { entry.displayName(), entry.status().name(), entry.sourceType(), entry.zipType(),
                    entry.sourceBytes(), entry.zipBytes() });
        }
        JTable table = new JTable(model);
        TableRowSorter<DefaultTableModel> sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        table.setFillsViewportHeight(true);
        table.setRowHeight(24);
        DefaultTableCellRenderer literal = new DefaultTableCellRenderer();
        literal.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(String.class, literal);
        int[] widths = { 290, 175, 80, 80, 105, 105 };
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        JCheckBox differencesOnly = new JCheckBox("Show differences only");
        JTextField search = new JTextField(22);
        search.setToolTipText("Find displayed entry names using literal text, ignoring case.");
        JLabel searchLabel = new JLabel("Find entry");
        searchLabel.setLabelFor(search);
        JButton clear = new JButton("Clear");
        JLabel count = new JLabel();
        Runnable applyFilter = () -> {
            String query = search.getText().toLowerCase(Locale.ROOT);
            sorter.setRowFilter(query.isEmpty() && !differencesOnly.isSelected() ? null : new RowFilter<DefaultTableModel, Integer>() {
                @Override public boolean include(RowFilter.Entry<? extends DefaultTableModel, ? extends Integer> entry) {
                    return entry.getStringValue(0).toLowerCase(Locale.ROOT).contains(query)
                            && (!differencesOnly.isSelected() || !ArchiveSourceVerifier.Status.MATCH.name().equals(entry.getStringValue(1)));
                }
            });
            count.setText(table.getRowCount() + " of " + model.getRowCount() + " entries");
            clear.setEnabled(!query.isEmpty() || differencesOnly.isSelected());
        };
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { applyFilter.run(); }
            @Override public void removeUpdate(DocumentEvent event) { applyFilter.run(); }
            @Override public void changedUpdate(DocumentEvent event) { applyFilter.run(); }
        });
        differencesOnly.addActionListener(event -> applyFilter.run());
        clear.addActionListener(event -> {
            search.setText("");
            differencesOnly.setSelected(false);
            applyFilter.run();
        });
        applyFilter.run();
        JPanel filterActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        filterActions.add(differencesOnly);
        filterActions.add(count);
        filterActions.add(clear);
        JPanel filters = new JPanel(new BorderLayout(8, 0));
        filters.add(searchLabel, BorderLayout.WEST);
        filters.add(search, BorderLayout.CENTER);
        filters.add(filterActions, BorderLayout.EAST);
        JPanel header = new JPanel(new BorderLayout(0, 10));
        header.add(summary, BorderLayout.NORTH);
        header.add(filters, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(900, 340));
        add(scroll, BorderLayout.CENTER);
        add(new JLabel("Verification reads files only. No files were extracted or changed."), BorderLayout.SOUTH);
    }
}
