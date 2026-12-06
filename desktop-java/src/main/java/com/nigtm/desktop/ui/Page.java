package com.nigtm.desktop.ui;

import javax.swing.*;

public interface Page {
    JComponent root();
    default void onShow() {}
}
