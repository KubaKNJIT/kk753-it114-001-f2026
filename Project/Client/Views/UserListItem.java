package Project.Client.Views;

import Project.Common.User;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;

// kk753 12/12/2026 - one roster row: name#ID, points, active/eliminated, and ready/picked/eliminated indicators
/** Draw one roster row from the User supplied by JList. */
public final class UserListItem extends JPanel implements ListCellRenderer<User> {
    private static final int INDICATOR_SIZE = 9;
    private static final Color READY_COLOR = new Color(27, 128, 77);
    private static final Color PICKED_COLOR = new Color(38, 110, 205);
    private static final Color ELIMINATED_COLOR = new Color(190, 40, 40);

    private final JLabel name = new JLabel();
    private final JLabel totals = new JLabel();
    private final JPanel ready = createIndicator(READY_COLOR);
    private final JPanel picked = createIndicator(PICKED_COLOR);
    private final JPanel eliminated = createIndicator(ELIMINATED_COLOR);

    /** Lay out the name and indicators above the points and status. */
    public UserListItem() {
        super(new BorderLayout());
        setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));

        JPanel indicators = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        indicators.setOpaque(false);
        indicators.add(ready);
        indicators.add(picked);
        indicators.add(eliminated);

        JPanel heading = new JPanel(new BorderLayout());
        heading.setOpaque(false);
        heading.add(name, BorderLayout.CENTER);
        heading.add(indicators, BorderLayout.EAST);
        add(heading, BorderLayout.NORTH);
        add(totals, BorderLayout.SOUTH);
    }

    /** Configure the reusable row each time Swing draws a User. */
    @Override
    public Component getListCellRendererComponent(JList<? extends User> list, User user,
            int index, boolean selected, boolean hasFocus) {
        setBackground(selected ? list.getSelectionBackground() : list.getBackground());
        Color foreground = selected ? list.getSelectionForeground() : list.getForeground();
        name.setForeground(foreground);
        totals.setForeground(foreground);
        name.setText(user.getDisplayName());
        totals.setText(user.getPoints() + " pts · " + (user.isEliminated() ? "eliminated" : "active"));

        ready.setOpaque(user.isReady());
        picked.setOpaque(user.isSubmitted());
        eliminated.setOpaque(user.isEliminated());
        getAccessibleContext().setAccessibleName(name.getText() + ", " + totals.getText());
        getAccessibleContext().setAccessibleDescription("Ready: " + user.isReady()
                + ", picked: " + user.isSubmitted() + ", eliminated: " + user.isEliminated());
        return this;
    }

    /**
     * Make a colored outline that the renderer can fill when its status is active.
     */
    private static JPanel createIndicator(Color color) {
        JPanel indicator = new JPanel();
        indicator.setPreferredSize(new Dimension(INDICATOR_SIZE, INDICATOR_SIZE));
        indicator.setBackground(color);
        indicator.setBorder(BorderFactory.createLineBorder(color));
        return indicator;
    }
}
