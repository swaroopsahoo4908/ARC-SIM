package com.arc.sim;

import javax.swing.JComboBox;

/** Drop-down of every launch site ({@link LaunchSite#all}). Typing a state code jumps to its NAR clubs. */
public final class LaunchSiteBox extends JComboBox<LaunchSite> {

    public LaunchSiteBox() {
        super(LaunchSite.all().toArray(new LaunchSite[0]));
        setPrototypeDisplayValue(LaunchSite.SPAAR_LANCASTER);   // the longest club name would set the panel's width
        setMaximumRowCount(20);
        setToolTipText(LaunchSite.NAR_NOTE);
    }

    /** Remembers the pick under this config key. */
    public LaunchSiteBox bind(String key) {
        setSelectedItem(LaunchSite.parseOrDefault(AppConfig.get().getField(key, null)));
        addActionListener(e -> AppConfig.get().setField(key, site().id));
        return this;
    }

    public LaunchSite site() {
        LaunchSite s = (LaunchSite) getSelectedItem();
        return s == null ? LaunchSite.DEFAULT : s;
    }
}
