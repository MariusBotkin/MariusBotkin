package com.atakmap.android.pluginmeshtastic;

import android.content.Context;
import android.content.Intent;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge;

/** Opens the panel on the side of ATAK's map and tells it when it can be seen. */
public class MeshtasticDropDownReceiver extends DropDownReceiver implements DropDown.OnStateListener {

    public static final String SHOW_MESHTASTIC = "com.atakmap.android.pluginmeshtastic.SHOW_MESHTASTIC";
    /** With SHOW_MESHTASTIC: the conversation to open in the Chat tab. */
    public static final String EXTRA_CONVERSATION = "conversation";

    /** Relay CoT received from the mesh to every connected TAK Server. */
    public static final String PREF_RELAY_TO_SERVER = "plugin.meshtastic.relay_to_server";
    /** Relay CoT received from a connected TAK Server onto the mesh. */
    public static final String PREF_RELAY_FROM_SERVER = "plugin.meshtastic.relay_from_server";

    private final MainPane pane;

    public MeshtasticDropDownReceiver(MapView mapView, Context context, AtakMeshtasticBridge bridge) {
        super(mapView);
        pane = new MainPane(context, mapView, bridge);
    }

    /** The bridge runs and its chat exists; called each time the plugin starts. */
    public void onChatStarted() {
        pane.start();
    }

    @Override
    protected void disposeImpl() {
        pane.stop();
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!SHOW_MESHTASTIC.equals(intent.getAction())) return;
        String conversation = intent.getStringExtra(EXTRA_CONVERSATION);
        if (conversation != null) pane.openConversation(conversation);
        showDropDown(pane.getView(), HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH, HALF_HEIGHT, false, this);
    }

    @Override
    public void onDropDownVisible(boolean visible) {
        pane.setVisible(visible);
    }

    @Override
    public void onDropDownClose() {
        pane.setVisible(false);
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    public DocumentedIntentFilter getFilter() {
        DocumentedIntentFilter filter = new DocumentedIntentFilter();
        filter.addAction(SHOW_MESHTASTIC);
        return filter;
    }
}
