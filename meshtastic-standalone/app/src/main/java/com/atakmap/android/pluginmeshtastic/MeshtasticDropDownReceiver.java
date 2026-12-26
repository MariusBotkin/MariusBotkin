package com.atakmap.android.pluginmeshtastic;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import com.atakmap.android.preference.AtakPreferences;
import com.atakmap.android.ipc.AtakBroadcast.DocumentedIntentFilter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TabHost;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.pluginmeshtastic.meshtastic.AtakMeshtasticBridge;
import com.atakmap.android.pluginmeshtastic.meshtastic.LockdownAction;
import com.atakmap.android.pluginmeshtastic.meshtastic.LockdownState;
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshtasticBleScanner;
import com.atakmap.android.pluginmeshtastic.meshtastic.MeshtasticManager;
import android.text.InputType;
import android.widget.LinearLayout;
import com.atakmap.android.pluginmeshtastic.plugin.R;
import com.atakmap.coremap.log.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;


public class MeshtasticDropDownReceiver extends DropDownReceiver implements DropDown.OnStateListener {

    public static final String TAG = "MeshtasticDropDown";
    public static final String SHOW_MESHTASTIC = "com.atakmap.android.pluginmeshtastic.SHOW_MESHTASTIC";
    /** With SHOW_MESHTASTIC: the conversation to open in the Chat tab. */
    public static final String EXTRA_CONVERSATION = "conversation";
    
    private final View templateView;
    private final Context pluginContext;
    private final AtakMeshtasticBridge meshtasticBridge;
    private MeshtasticBleScanner bleScanner;
    
    private Button scanButton;
    private Button connectUsbButton;
    private Button disconnectButton;
    private ListView deviceList;
    private TextView statusText;
    private TextView connectionStatus;
    private ProgressBar scanProgress;
    private DeviceListAdapter deviceAdapter;
    
    // Status tab elements
    private TextView connectionType;
    private TextView deviceAddress;
    private TextView deviceName;
    private TextView signalStrength;
    private TextView messagesSent;
    private TextView messagesReceived;
    private TextView connectionTime;
    private View signalInfoCard;
    private View statsCard;
    
    // Tab host
    private TabHost tabHost;
    
    private ChatPane chatPane;
    private RadioSettingsPane radioSettingsPane;
    private boolean visible = false;

    // Device metadata elements
    private View deviceMetadataCard;
    private TextView deviceFirmwareVersion;
    private TextView deviceHardwareModel;
    private TextView deviceNodeId;
    private TextView deviceRegion;
    private TextView deviceHasGps;
    private TextView deviceRoles;
    private TextView deviceLastHeard;

    // Device metrics elements
    private View deviceMetricsCard;
    private TextView deviceBatteryLevel;
    private TextView deviceVoltage;
    private TextView deviceUptime;
    private TextView deviceChannelUtilization;
    private TextView deviceAirUtilTx;

    private Handler uiHandler;
    private boolean isScanning = false;
    
    // ATAK Preferences for storing settings (persistent across restarts)
    private AtakPreferences preferences;
    
    // Store current device info
    private String currentDeviceAddress;
    private String currentDeviceName;
    
    // Track if we've already sent the connection test message
    private boolean testMessageSent = false;
    
    // Track last connection state and metadata update status to avoid spam
    private MeshtasticManager.ConnectionState lastConnectionState = null;
    private boolean metadataUpdateNeeded = true;
    private boolean lastHadNodeInfo = false;
    private long lastDeviceInfoUpdate = 0;
    
    // Cache node ID to avoid repeated formatting calls
    private String cachedNodeIdHex = null;
    private long cachedNodeIdTimestamp = 0;
    
    // RSSI update throttling
    private long lastRssiRequest = 0;
    private static final long RSSI_REQUEST_INTERVAL_MS = 5000; // Request RSSI every 5 seconds

    // Lockdown UI state
    private AlertDialog passphraseDialog;
    private AlertDialog backoffDialog;
    private Runnable backoffTickRunnable;
    private TextView lockdownStatusText;
    private Button lockNowButton;
    private Button lockdownToggleButton;
    private LockdownState currentLockdownState = LockdownState.None.INSTANCE;

    public MeshtasticDropDownReceiver(MapView mapView, Context context, AtakMeshtasticBridge bridge) {
        super(mapView);
        this.pluginContext = context;
        this.meshtasticBridge = bridge;
        this.uiHandler = new Handler(Looper.getMainLooper());
        
        // Initialize AtakPreferences (use getInstance for proper persistence)
        this.preferences = AtakPreferences.getInstance(pluginContext);
        
        // Inflate the dropdown view
        LayoutInflater inflater = LayoutInflater.from(pluginContext);
        templateView = inflater.inflate(R.layout.meshtastic_layout, null);

        // Initialize BLE scanner
        bleScanner = new MeshtasticBleScanner(mapView.getContext());

        // Initialize UI components
        initializeUI();

        // Start observing scan results immediately to support autoconnect
        observeScanResults();

        // Wire the lockdown UI (passphrase dialog, Lock Now button, status text).
        initializeLockdownUi();
    }

    private void initializeLockdownUi() {
        lockdownStatusText = templateView.findViewById(R.id.lockdown_status_text);
        lockNowButton = templateView.findViewById(R.id.btn_lock_now);
        if (lockNowButton != null) {
            lockNowButton.setOnClickListener(v -> confirmAndLockNow());
        }
        lockdownToggleButton = templateView.findViewById(R.id.btn_lockdown_toggle);
        if (lockdownToggleButton != null) {
            lockdownToggleButton.setOnClickListener(v -> onLockdownToggleClicked());
        }
        updateLockdownButtons(currentLockdownState);
        meshtasticBridge.setLockdownListener(state -> uiHandler.post(() -> onLockdownState(state)));
    }

    private void onLockdownState(LockdownState state) {
        currentLockdownState = state;
        if (lockdownStatusText != null) {
            lockdownStatusText.setText(formatLockdownStatus(state));
        }
        updateLockdownButtons(state);

        if (state instanceof LockdownState.NeedsProvision) {
            dismissBackoffDialog();
            showPassphraseDialog(LockdownAction.PROVISION);
        } else if (state instanceof LockdownState.Locked) {
            // Auto-replay of a cached passphrase happens in the coordinator before we get
            // here, so reaching this state means the operator has to enter it.
            dismissBackoffDialog();
            showPassphraseDialog(LockdownAction.UNLOCK);
        } else if (state instanceof LockdownState.Authenticating) {
            dismissPassphraseDialog();
            dismissBackoffDialog();
        } else if (state instanceof LockdownState.UnlockFailed) {
            LockdownAction action = ((LockdownState.UnlockFailed) state).getAction();
            dismissBackoffDialog();
            String msg = action == LockdownAction.PROVISION
                    ? "La radio a refusé le verrouillage"
                    : "Mauvaise phrase secrète";
            Toast.makeText(getMapView().getContext(), msg, Toast.LENGTH_SHORT).show();
            showPassphraseDialog(action);
        } else if (state instanceof LockdownState.UnlockBackoff) {
            LockdownState.UnlockBackoff b = (LockdownState.UnlockBackoff) state;
            dismissPassphraseDialog();
            showBackoffDialog(b.getBackoffSeconds(), b.getAction());
        } else if (state instanceof LockdownState.Unlocked) {
            dismissPassphraseDialog();
            dismissBackoffDialog();
            Toast.makeText(getMapView().getContext(), "Radio déverrouillée", Toast.LENGTH_SHORT).show();
        } else if (state instanceof LockdownState.Disabled) {
            dismissPassphraseDialog();
            dismissBackoffDialog();
        } else if (state instanceof LockdownState.LockNowAcknowledged) {
            dismissPassphraseDialog();
            dismissBackoffDialog();
            Toast.makeText(getMapView().getContext(), "Radio verrouillée, déconnexion", Toast.LENGTH_SHORT).show();
            meshtasticBridge.disconnect();
        }
    }

    /**
     * The toggle button turns lockdown on when the device reports it off, off when this
     * connection is unlocked, and reopens the passphrase prompt while locked. Lock Now is
     * only honoured by the device on an unlocked connection.
     */
    private void updateLockdownButtons(LockdownState state) {
        if (lockdownToggleButton != null) {
            if (state instanceof LockdownState.Disabled) {
                lockdownToggleButton.setText("Activer le verrouillage");
                lockdownToggleButton.setVisibility(View.VISIBLE);
            } else if (state instanceof LockdownState.Unlocked) {
                lockdownToggleButton.setText("Désactiver le verrouillage");
                lockdownToggleButton.setVisibility(View.VISIBLE);
            } else if (state instanceof LockdownState.Locked
                    || state instanceof LockdownState.NeedsProvision
                    || state instanceof LockdownState.UnlockFailed) {
                lockdownToggleButton.setText("Déverrouiller la radio");
                lockdownToggleButton.setVisibility(View.VISIBLE);
            } else {
                lockdownToggleButton.setVisibility(View.GONE);
            }
        }
        if (lockNowButton != null) {
            lockNowButton.setVisibility(state instanceof LockdownState.Unlocked ? View.VISIBLE : View.GONE);
        }
    }

    private void onLockdownToggleClicked() {
        LockdownState state = currentLockdownState;
        if (state instanceof LockdownState.Disabled) {
            showPassphraseDialog(LockdownAction.PROVISION);
        } else if (state instanceof LockdownState.Unlocked) {
            showPassphraseDialog(LockdownAction.DISABLE);
        } else if (state instanceof LockdownState.NeedsProvision) {
            showPassphraseDialog(LockdownAction.PROVISION);
        } else if (state instanceof LockdownState.UnlockFailed) {
            showPassphraseDialog(((LockdownState.UnlockFailed) state).getAction());
        } else if (state instanceof LockdownState.Locked) {
            showPassphraseDialog(LockdownAction.UNLOCK);
        }
    }

    private String formatLockdownStatus(LockdownState state) {
        if (state instanceof LockdownState.None) return "État : cette radio n'a pas cette fonction";
        if (state instanceof LockdownState.Disabled) return "État : verrouillage désactivé";
        if (state instanceof LockdownState.NeedsProvision) return "État : phrase secrète à choisir";
        if (state instanceof LockdownState.Locked) {
            String reason = ((LockdownState.Locked) state).getReason();
            return reason.isEmpty() ? "État : verrouillée" : ("État : verrouillée (" + reason + ")");
        }
        if (state instanceof LockdownState.Authenticating) {
            LockdownAction action = ((LockdownState.Authenticating) state).getAction();
            if (action == LockdownAction.PROVISION) return "État : activation du verrouillage…";
            if (action == LockdownAction.DISABLE) return "État : désactivation du verrouillage, la radio redémarre…";
            return "État : déverrouillage…";
        }
        if (state instanceof LockdownState.UnlockFailed) return "État : phrase secrète refusée";
        if (state instanceof LockdownState.UnlockBackoff) {
            return "État : trop d'essais, attendre (" + ((LockdownState.UnlockBackoff) state).getBackoffSeconds() + " s)";
        }
        if (state instanceof LockdownState.Unlocked) {
            LockdownState.Unlocked u = (LockdownState.Unlocked) state;
            String exp = u.getValidUntilEpoch() > 0 ? (", jusqu'au " + java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(u.getValidUntilEpoch() * 1000L))) : "";
            return "État : déverrouillée (redémarrages restants : " + u.getBootsRemaining() + exp + ")";
        }
        if (state instanceof LockdownState.LockNowAcknowledged) return "État : verrouillage…";
        return "État : inconnu";
    }

    private static TextView dialogLabel(Context ctx, String text) {
        TextView label = new TextView(ctx);
        label.setText(text);
        return label;
    }

    private static EditText numberField(Context ctx, String initial) {
        EditText field = new EditText(ctx);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setText(initial);
        return field;
    }

    private static EditText passphraseField(Context ctx, String hint) {
        EditText field = new EditText(ctx);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setHint(hint);
        return field;
    }

    /**
     * One dialog for the three passphrase actions: unlock a locked device, turn lockdown
     * on (PROVISION), or turn it off (DISABLE).
     */
    private void showPassphraseDialog(final LockdownAction action) {
        if (passphraseDialog != null && passphraseDialog.isShowing()) return;
        final Context dlgCtx = getMapView().getContext();
        LinearLayout container = new LinearLayout(dlgCtx);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dlgCtx.getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad, pad, pad);

        final boolean provision = action == LockdownAction.PROVISION;
        final boolean disable = action == LockdownAction.DISABLE;

        if (provision) {
            container.addView(dialogLabel(dlgCtx,
                    "Le verrouillage chiffre les réglages gardés dans la radio et demande cette phrase "
                    + "secrète à chaque connexion. Choisis-en une que tu sauras retaper.\n\n"
                    + "Définitif : sur les radios compatibles, le port de débogage est aussi fermé pour toujours, "
                    + "même si tu désactives le verrouillage plus tard.\n"));
        } else if (disable) {
            container.addView(dialogLabel(dlgCtx,
                    "Tape la phrase secrète pour désactiver le verrouillage. La radio déchiffre ses réglages "
                    + "et redémarre. Un port de débogage déjà fermé le reste.\n"));
        }

        final EditText passField = passphraseField(dlgCtx, "Phrase secrète (32 caractères au plus)");
        container.addView(passField);

        final EditText confirmField = provision ? passphraseField(dlgCtx, "Répète la phrase secrète") : null;
        if (confirmField != null) container.addView(confirmField);

        final EditText bootsField;
        final EditText hoursField;
        final EditText sessionField;
        if (!disable) {
            container.addView(dialogLabel(dlgCtx, "Redémarrages avant de redemander la phrase (1 à 255, 0 = valeur de la radio)"));
            bootsField = numberField(dlgCtx, "0");
            container.addView(bootsField);

            container.addView(dialogLabel(dlgCtx, "Durée de validité en heures (0 = sans limite)"));
            hoursField = numberField(dlgCtx, "0");
            container.addView(hoursField);

            container.addView(dialogLabel(dlgCtx, "Durée d'une session en minutes (0 = sans limite)"));
            sessionField = numberField(dlgCtx, "0");
            container.addView(sessionField);
        } else {
            bootsField = null;
            hoursField = null;
            sessionField = null;
        }

        android.widget.ScrollView scroll = new android.widget.ScrollView(dlgCtx);
        scroll.addView(container);

        String title = provision ? "Activer le verrouillage" : (disable ? "Désactiver le verrouillage" : "Déverrouiller la radio");
        String positive = provision ? "Activer" : (disable ? "Désactiver" : "Déverrouiller");

        AlertDialog.Builder b = new AlertDialog.Builder(dlgCtx);
        b.setTitle(title);
        b.setView(scroll);
        b.setPositiveButton(positive, null); // wired below so a bad entry keeps the dialog open
        b.setNegativeButton("Annuler", (d, w) -> meshtasticBridge.dismissLockdownFailure());
        b.setCancelable(false);
        final AlertDialog dialog = b.create();
        passphraseDialog = dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pass = passField.getText().toString();
            if (confirmField != null && !pass.equals(confirmField.getText().toString())) {
                Toast.makeText(dlgCtx, "Les deux phrases sont différentes", Toast.LENGTH_SHORT).show();
                return;
            }
            String error;
            if (disable) {
                error = meshtasticBridge.disableLockdown(pass);
            } else {
                int boots = parseIntOrZero(bootsField.getText().toString());
                int hours = parseIntOrZero(hoursField.getText().toString());
                long sessionSeconds = (long) parseIntOrZero(sessionField.getText().toString()) * 60L;
                if (sessionSeconds > Integer.MAX_VALUE) sessionSeconds = Integer.MAX_VALUE;
                error = meshtasticBridge.submitLockdownPassphrase(pass, boots, hours, (int) sessionSeconds);
            }
            if (error != null) {
                Toast.makeText(dlgCtx, error, Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            if (passphraseDialog == dialog) passphraseDialog = null;
        });
    }

    private void showBackoffDialog(int initialSeconds, final LockdownAction action) {
        dismissBackoffDialog();
        Context dlgCtx = getMapView().getContext();
        AlertDialog.Builder b = new AlertDialog.Builder(dlgCtx);
        b.setTitle("Trop d'essais");
        b.setCancelable(false);
        b.setNegativeButton("Annuler", (d, w) -> {
            dismissBackoffDialog();
            meshtasticBridge.dismissLockdownFailure();
        });
        backoffDialog = b.create();
        backoffDialog.setMessage("Trop d'essais. Nouvel essai dans " + initialSeconds + " s");
        backoffDialog.show();

        final int[] remaining = { initialSeconds };
        backoffTickRunnable = new Runnable() {
            @Override public void run() {
                remaining[0] -= 1;
                if (remaining[0] <= 0) {
                    dismissBackoffDialog();
                    // Re-prompt once the backoff has elapsed.
                    if (currentLockdownState instanceof LockdownState.UnlockBackoff) {
                        showPassphraseDialog(action);
                    }
                    return;
                }
                if (backoffDialog != null && backoffDialog.isShowing()) {
                    backoffDialog.setMessage("Trop d'essais. Nouvel essai dans " + remaining[0] + " s");
                }
                uiHandler.postDelayed(this, 1000);
            }
        };
        uiHandler.postDelayed(backoffTickRunnable, 1000);
    }

    private void dismissPassphraseDialog() {
        if (passphraseDialog != null && passphraseDialog.isShowing()) passphraseDialog.dismiss();
        passphraseDialog = null;
    }

    private void dismissBackoffDialog() {
        if (backoffTickRunnable != null) uiHandler.removeCallbacks(backoffTickRunnable);
        backoffTickRunnable = null;
        if (backoffDialog != null && backoffDialog.isShowing()) backoffDialog.dismiss();
        backoffDialog = null;
    }

    private void confirmAndLockNow() {
        Context dlgCtx = getMapView().getContext();
        new AlertDialog.Builder(dlgCtx)
                .setTitle("Verrouiller la radio maintenant ?")
                .setMessage("La radio redémarre verrouillée. Il faudra la phrase secrète pour s'y reconnecter.")
                .setPositiveButton("Verrouiller", (d, w) -> meshtasticBridge.lockNow())
                .setNegativeButton("Annuler", null)
                .show();
    }

    private static int parseIntOrZero(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private void initializeUI() {
        // Set up TabHost
        tabHost = templateView.findViewById(android.R.id.tabhost);
        tabHost.setup();
        
        // Create tabs
        TabHost.TabSpec connectionTab = tabHost.newTabSpec("connection")
                .setIndicator("Connexion")
                .setContent(R.id.tab_connection);
        tabHost.addTab(connectionTab);
        
        TabHost.TabSpec statusTab = tabHost.newTabSpec("status")
                .setIndicator("État")
                .setContent(R.id.tab_status);
        tabHost.addTab(statusTab);
        
        TabHost.TabSpec chatTab = tabHost.newTabSpec("chat")
                .setIndicator("Chat")
                .setContent(R.id.tab_chat);
        tabHost.addTab(chatTab);

        TabHost.TabSpec settingsTab = tabHost.newTabSpec("settings")
                .setIndicator("Réglages")
                .setContent(R.id.tab_settings);
        tabHost.addTab(settingsTab);

        // Four tabs share a narrow screen: keep each title on one line.
        int side = Math.round(4 * pluginContext.getResources().getDisplayMetrics().density);
        for (int i = 0; i < tabHost.getTabWidget().getChildCount(); i++) {
            View tab = tabHost.getTabWidget().getChildAt(i);
            tab.setPadding(side, tab.getPaddingTop(), side, tab.getPaddingBottom());
            TextView title = tab.findViewById(android.R.id.title);
            if (title != null) title.setSingleLine();
        }
        
        // Set up tab change listener to refresh settings tab when viewed
        tabHost.setOnTabChangedListener(tabId -> {
            if ("settings".equals(tabId)) {
                refreshSettingsTab();
            } else if ("status".equals(tabId)) {
                // Force refresh status tab when switching to it
                updateConnectionStatus();
                updateDeviceInfoForced();
            }
            chatPane.setShown(visible && "chat".equals(tabId));
        });
        
        // Initialize connection tab elements
        scanButton = templateView.findViewById(R.id.btn_scan);
        connectUsbButton = templateView.findViewById(R.id.btn_connect_usb);
        disconnectButton = templateView.findViewById(R.id.btn_disconnect);
        deviceList = templateView.findViewById(R.id.device_list);
        statusText = templateView.findViewById(R.id.status_text);
        connectionStatus = templateView.findViewById(R.id.connection_status);
        scanProgress = templateView.findViewById(R.id.scan_progress);
        
        // Initialize status tab elements
        connectionType = templateView.findViewById(R.id.connection_type);
        deviceAddress = templateView.findViewById(R.id.device_address);
        deviceName = templateView.findViewById(R.id.device_name);
        signalStrength = templateView.findViewById(R.id.signal_strength);
        messagesSent = templateView.findViewById(R.id.messages_sent);
        messagesReceived = templateView.findViewById(R.id.messages_received);
        connectionTime = templateView.findViewById(R.id.connection_time);
        signalInfoCard = templateView.findViewById(R.id.signal_info_card);
        statsCard = templateView.findViewById(R.id.stats_card);
        
        // Initialize settings tab elements
        Context dialogContext = getMapView().getContext();
        chatPane = new ChatPane(templateView, dialogContext, meshtasticBridge, this::showUnread);
        radioSettingsPane = new RadioSettingsPane(templateView.findViewById(R.id.radio_settings), dialogContext,
                meshtasticBridge, () -> getMapView().getDeviceCallsign());
        radioSettingsPane.rebuild();
        bindRelaySwitch(R.id.switch_relay_to_server, PREF_RELAY_TO_SERVER);
        bindRelaySwitch(R.id.switch_relay_from_server, PREF_RELAY_FROM_SERVER);
        
        // Initialize device metadata elements
        deviceMetadataCard = templateView.findViewById(R.id.device_metadata_card);
        deviceFirmwareVersion = templateView.findViewById(R.id.device_firmware_version);
        deviceHardwareModel = templateView.findViewById(R.id.device_hardware_model);
        deviceNodeId = templateView.findViewById(R.id.device_node_id);
        deviceRegion = templateView.findViewById(R.id.device_region);
        deviceHasGps = templateView.findViewById(R.id.device_has_gps);
        deviceRoles = templateView.findViewById(R.id.device_roles);
        deviceLastHeard = templateView.findViewById(R.id.device_last_heard);

        // Initialize device metrics elements
        deviceMetricsCard = templateView.findViewById(R.id.device_metrics_card);
        deviceBatteryLevel = templateView.findViewById(R.id.device_battery_level);
        deviceVoltage = templateView.findViewById(R.id.device_voltage);
        deviceUptime = templateView.findViewById(R.id.device_uptime);
        deviceChannelUtilization = templateView.findViewById(R.id.device_channel_utilization);
        deviceAirUtilTx = templateView.findViewById(R.id.device_air_util_tx);

        // Set up device list adapter
        deviceAdapter = new DeviceListAdapter();
        deviceList.setAdapter(deviceAdapter);
        
        // Set up scan button
        scanButton.setOnClickListener(v -> {
            if (isScanning) {
                stopScan();
            } else {
                startScan();
            }
        });

        // Set up USB connect button
        connectUsbButton.setOnClickListener(v -> {
            connectUsb();
        });

        // Set up disconnect button
        disconnectButton.setOnClickListener(v -> {
            meshtasticBridge.disconnect();
            updateConnectionStatus();
        });
        
        // Set up device list item click
        deviceList.setOnItemClickListener((parent, view, position, id) -> {
            MeshtasticBleScanner.MeshtasticDevice device = deviceAdapter.getItem(position);
            if (device != null) {
                connectToDevice(device);
            }
        });
        
        updateConnectionStatus();
    }
    
    private void refreshSettingsTab() {
        radioSettingsPane.rebuild();
        updateDeviceInfoForced();
    }

    /** The chat was started; it is created after this screen, each time the plugin starts. */
    public void onChatStarted() {
        chatPane.attach();
    }

    private void showUnread(int count) {
        View tab = tabHost.getTabWidget().getChildAt(2);
        TextView title = tab == null ? null : tab.findViewById(android.R.id.title);
        if (title != null) title.setText(count == 0 ? "Chat" : "Chat (" + count + ")");
    }
    
    private void updateDeviceInfoForced() {
        // Reset throttle timer to force update
        lastDeviceInfoUpdate = 0;
        updateDeviceInfo();
    }
    
    private void updateDeviceInfo() {
        // Throttle updates to prevent spam (max once per 1 second, less aggressive than before)
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastDeviceInfoUpdate < 1000) {
            Log.d(TAG, "Throttling device info update - too soon since last update");
            return;
        }
        lastDeviceInfoUpdate = currentTime;
        
        Log.d(TAG, "Updating device info fields (callback-driven)");
        
        // Update Node ID - only when connected & configured to avoid excessive calls
        if (deviceNodeId != null) {
            MeshtasticManager.ConnectionState state = meshtasticBridge.getConnectionState();
            String nodeIdHex = getCachedNodeIdHex(state);
            
            if (nodeIdHex != null) {
                deviceNodeId.setText("Identifiant : " + nodeIdHex);
                Log.d(TAG, "Displayed Node ID: " + nodeIdHex);
            } else if (currentDeviceAddress != null) {
                deviceNodeId.setText("Identifiant : " + currentDeviceAddress + " (BT)");
                Log.d(TAG, "Displayed BT address as fallback: " + currentDeviceAddress);
            } else {
                deviceNodeId.setText("Identifiant : –");
                Log.d(TAG, "No Node ID available to display");
            }
        }
        
        // Show metadata card if we have any device info to display
        // Note: Card visibility will be managed by the callback system when data is actually received
    }
    
    private void updateDeviceMetadata() {
        MeshtasticManager.ConnectionState currentState = meshtasticBridge != null ? meshtasticBridge.getConnectionState() : null;
        Log.d(TAG, "updateDeviceMetadata called - Connection state: " + currentState);
        
        if (meshtasticBridge == null || 
            (currentState != MeshtasticManager.ConnectionState.CONNECTED &&
             currentState != MeshtasticManager.ConnectionState.CONFIGURED)) {
            // Hide metadata card when not connected
            Log.d(TAG, "Hiding metadata card - not connected (state: " + currentState + ")");
            if (deviceMetadataCard != null) {
                deviceMetadataCard.setVisibility(View.GONE);
            }
            return;
        }
        
        // Show metadata card when connected
        Log.d(TAG, "Showing metadata card - connected (state: " + currentState + ")");
        if (deviceMetadataCard != null) {
            deviceMetadataCard.setVisibility(View.VISIBLE);
        }
        
        // Get device metadata from the bridge
        try {
            com.geeksville.mesh.MeshProtos.DeviceMetadata metadata = meshtasticBridge.getDeviceMetadata();
            
            if (metadata != null) {
                Log.d(TAG, "Device metadata retrieved and displaying");
                
                // Node ID (only get from MyNodeInfo when configured to avoid excessive calls)
                if (deviceNodeId != null) {
                    String nodeIdHex = getCachedNodeIdHex(currentState);
                    if (nodeIdHex != null) {
                        deviceNodeId.setText("Identifiant : " + nodeIdHex);
                    } else if (currentDeviceAddress != null) {
                        deviceNodeId.setText("Identifiant : " + currentDeviceAddress + " (BT)");
                    } else {
                        deviceNodeId.setText("Identifiant : inconnu");
                    }
                }
                
                // Firmware version
                if (deviceFirmwareVersion != null) {
                    String firmware = metadata.getFirmwareVersion();
                    deviceFirmwareVersion.setText("Logiciel : " + (firmware.isEmpty() ? "inconnu" : firmware));
                }
                
                // Hardware model
                if (deviceHardwareModel != null) {
                    String hwModel = metadata.getHwModel().toString();
                    deviceHardwareModel.setText("Modèle : " + hwModel);
                }
                
                // Role
                if (deviceRoles != null) {
                    String role = com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions.INSTANCE.roleLabel(metadata.getRole());
                    deviceRoles.setText("Rôle : " + role);
                }
                
                // GPS capability (check position flags for GPS capability)
                if (deviceHasGps != null) {
                    boolean hasGps = metadata.getPositionFlags() > 0;
                    deviceHasGps.setText("GPS : " + (hasGps ? "oui" : "non"));
                }
                
                // Region - get from LoRa config
                if (deviceRegion != null) {
                    try {
                        com.geeksville.mesh.ConfigProtos.Config.LoRaConfig loraConfig = meshtasticBridge.getLoraConfig();
                        if (loraConfig != null && loraConfig.getRegion() != null) {
                            String regionName = com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions.INSTANCE.regionLabel(loraConfig.getRegion());
                            deviceRegion.setText("Région : " + regionName);
                        } else {
                            deviceRegion.setText("Région : non réglée");
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Error getting LoRa region: " + e.getMessage());
                        deviceRegion.setText("Région : –");
                    }
                }
                
                if (deviceLastHeard != null) {
                    deviceLastHeard.setText("Dernières nouvelles : à l'instant");
                }
                
            } else {
                Log.d(TAG, "Device metadata not available yet, showing retrieving status");
                // Show retrieving status when metadata is not yet available
                if (deviceNodeId != null) {
                    String nodeIdHex = getCachedNodeIdHex(currentState);
                    if (nodeIdHex != null) {
                        deviceNodeId.setText("Identifiant : " + nodeIdHex);
                    } else if (currentDeviceAddress != null) {
                        deviceNodeId.setText("Identifiant : " + currentDeviceAddress + " (BT)");
                    } else {
                        deviceNodeId.setText("Identifiant : lecture…");
                    }
                }
                
                if (deviceFirmwareVersion != null) {
                    deviceFirmwareVersion.setText("Logiciel : lecture…");
                }
                
                if (deviceHardwareModel != null) {
                    deviceHardwareModel.setText("Modèle : " + (currentDeviceName != null ? currentDeviceName : "inconnu"));
                }
                
                if (deviceRegion != null) {
                    // Try to get region from LoRa config even when metadata is not available
                    try {
                        com.geeksville.mesh.ConfigProtos.Config.LoRaConfig loraConfig = meshtasticBridge.getLoraConfig();
                        if (loraConfig != null && loraConfig.getRegion() != null) {
                            String regionName = com.atakmap.android.pluginmeshtastic.meshtastic.RadioOptions.INSTANCE.regionLabel(loraConfig.getRegion());
                            deviceRegion.setText("Région : " + regionName);
                        } else {
                            deviceRegion.setText("Région : lecture…");
                        }
                    } catch (Exception e) {
                        deviceRegion.setText("Région : lecture…");
                    }
                }
                
                if (deviceHasGps != null) {
                    deviceHasGps.setText("GPS : lecture…");
                }
                
                if (deviceRoles != null) {
                    deviceRoles.setText("Rôle : lecture…");
                }
                
                if (deviceLastHeard != null) {
                    deviceLastHeard.setText("Dernières nouvelles : à l'instant");
                }
            }
            
        } catch (Exception e) {
            Log.w(TAG, "Error updating device metadata: " + e.getMessage());
            // Set all fields to N/A on error
            if (deviceNodeId != null) deviceNodeId.setText("Identifiant : –");
            if (deviceFirmwareVersion != null) deviceFirmwareVersion.setText("Logiciel : –");
            if (deviceHardwareModel != null) deviceHardwareModel.setText("Modèle : –");
            if (deviceRegion != null) deviceRegion.setText("Région : –");
            if (deviceHasGps != null) deviceHasGps.setText("GPS : –");
            if (deviceRoles != null) deviceRoles.setText("Rôle : –");
            if (deviceLastHeard != null) deviceLastHeard.setText("Dernières nouvelles : –");
        }
    }

    private void updateDeviceMetrics() {
        MeshtasticManager.ConnectionState currentState = meshtasticBridge != null ? meshtasticBridge.getConnectionState() : null;

        if (meshtasticBridge == null ||
            (currentState != MeshtasticManager.ConnectionState.CONNECTED &&
             currentState != MeshtasticManager.ConnectionState.CONFIGURED)) {
            // Hide metrics card when not connected
            Log.d(TAG, "Hiding device metrics card - not connected (state: " + currentState + ")");
            if (deviceMetricsCard != null) {
                deviceMetricsCard.setVisibility(View.GONE);
            }
            return;
        }

        // Get device metrics from the bridge
        try {
            com.geeksville.mesh.TelemetryProtos.DeviceMetrics metrics = meshtasticBridge.getCurrentDeviceMetrics();

            if (metrics != null) {

                // Show metrics card when data is available
                if (deviceMetricsCard != null) {
                    deviceMetricsCard.setVisibility(View.VISIBLE);
                }

                // Update battery level
                if (deviceBatteryLevel != null) {
                    if (metrics.hasBatteryLevel()) {
                        int batteryLevel = metrics.getBatteryLevel();
                        // The radio reports more than 100 when it runs on external power.
                        deviceBatteryLevel.setText(batteryLevel > 100 ? "Batterie : sur secteur"
                                : "Batterie : " + batteryLevel + " %");
                    } else {
                        deviceBatteryLevel.setText("Batterie : –");
                    }
                }

                // Update voltage
                if (deviceVoltage != null) {
                    if (metrics.hasVoltage()) {
                        float voltage = metrics.getVoltage();
                        deviceVoltage.setText(String.format("Tension : %.2f V", voltage));
                    } else {
                        deviceVoltage.setText("Tension : –");
                    }
                }

                // Update uptime
                if (deviceUptime != null) {
                    if (metrics.hasUptimeSeconds()) {
                        int uptimeSeconds = metrics.getUptimeSeconds();
                        String uptimeText = formatUptime(uptimeSeconds);
                        deviceUptime.setText("Allumée depuis : " + uptimeText);
                    } else {
                        deviceUptime.setText("Allumée depuis : –");
                    }
                }

                // Update channel utilization
                if (deviceChannelUtilization != null) {
                    if (metrics.hasChannelUtilization()) {
                        float channelUtil = metrics.getChannelUtilization();
                        deviceChannelUtilization.setText(String.format("Occupation du canal : %.1f %%", channelUtil));
                    } else {
                        deviceChannelUtilization.setText("Occupation du canal : –");
                    }
                }

                // Update air utilization TX
                if (deviceAirUtilTx != null) {
                    if (metrics.hasAirUtilTx()) {
                        float airUtilTx = metrics.getAirUtilTx();
                        deviceAirUtilTx.setText(String.format("Temps d'émission : %.1f %%", airUtilTx));
                    } else {
                        deviceAirUtilTx.setText("Temps d'émission : –");
                    }
                }
            } else {
                // Hide card if metrics are not available
                if (deviceMetricsCard != null) {
                    deviceMetricsCard.setVisibility(View.GONE);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Error updating device metrics: " + e.getMessage());
            // Hide card on error
            if (deviceMetricsCard != null) {
                deviceMetricsCard.setVisibility(View.GONE);
            }
        }
    }

    private String formatUptime(int uptimeSeconds) {
        int days = uptimeSeconds / 86400;
        int hours = (uptimeSeconds % 86400) / 3600;
        int minutes = (uptimeSeconds % 3600) / 60;

        if (days > 0) {
            return String.format("%d j %d h %d min", days, hours, minutes);
        } else if (hours > 0) {
            return String.format("%d h %d min", hours, minutes);
        } else {
            return String.format("%d min", minutes);
        }
    }

    /** Relay CoT received from the mesh to every connected TAK Server. */
    public static final String PREF_RELAY_TO_SERVER = "plugin.meshtastic.relay_to_server";
    /** Relay CoT received from a connected TAK Server onto the mesh. */
    public static final String PREF_RELAY_FROM_SERVER = "plugin.meshtastic.relay_from_server";

    /** Tie a Settings-tab switch to a boolean in ATAK's default shared preferences. */
    private void bindRelaySwitch(int viewId, final String key) {
        android.widget.Switch relaySwitch = templateView.findViewById(viewId);
        if (relaySwitch == null) return;
        final android.content.SharedPreferences prefs = android.preference.PreferenceManager
                .getDefaultSharedPreferences(getMapView().getContext());
        relaySwitch.setChecked(prefs.getBoolean(key, false));
        relaySwitch.setOnCheckedChangeListener((button, isChecked) -> {
            prefs.edit().putBoolean(key, isChecked).apply();
            Log.i(TAG, key + " set to " + isChecked);
        });
    }

    private void observeScanResults() {
        // This would normally use Kotlin coroutines, but since we're in Java,
        // we'll poll the state periodically
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (bleScanner != null) {
                    // Update device list
                    Map<String, MeshtasticBleScanner.MeshtasticDevice> devices = 
                        bleScanner.getDiscoveredDevices().getValue();
                    deviceAdapter.updateDevices(devices);
                    
                    // Update scanning state
                    boolean scanning = bleScanner.getScanningState().getValue();
                    if (scanning != isScanning) {
                        isScanning = scanning;
                        updateScanButton();
                    }
                    
                    // Check for errors
                    String error = bleScanner.getScanError().getValue();
                    if (error != null) {
                        showError(error);
                    }
                }
                
                // Update connection status - this should always happen to support autoconnect
                updateConnectionStatus();
                
                // Continue polling - poll more frequently when visible and connected
                if (isVisible()) {
                    // Poll faster when connected to keep status fresh
                    MeshtasticManager.ConnectionState state = meshtasticBridge != null ? 
                        meshtasticBridge.getConnectionState() : MeshtasticManager.ConnectionState.DISCONNECTED;
                    
                    if (state == MeshtasticManager.ConnectionState.CONNECTED || 
                        state == MeshtasticManager.ConnectionState.CONFIGURED) {
                        uiHandler.postDelayed(this, 500); // Update every 500ms when connected and visible
                    } else {
                        uiHandler.postDelayed(this, 1000); // Update every second when visible but not connected
                    }
                } else {
                    // Keep polling at a slower rate when not visible to support autoconnect status updates
                    uiHandler.postDelayed(this, 5000); // Update every 5 seconds when not visible
                }
            }
        }, 1000);
    }
    
    /**
     * Get cached node ID hex to avoid repeated formatting calls.
     * Once retrieved for a configured session, the node ID should not change.
     */
    private String getCachedNodeIdHex(MeshtasticManager.ConnectionState currentState) {
        // Only get node ID when configured
        if (currentState != MeshtasticManager.ConnectionState.CONFIGURED) {
            cachedNodeIdHex = null;
            cachedNodeIdTimestamp = 0;
            return null;
        }
        
        // Return cached value if available - node ID doesn't change during a session
        if (cachedNodeIdHex != null) {
            return cachedNodeIdHex;
        }
        
        // Cache is empty, get fresh value (should only happen once per configured session)
        String nodeIdHex = meshtasticBridge.getMyNodeIdHex();
        if (nodeIdHex != null) {
            cachedNodeIdHex = nodeIdHex;
            cachedNodeIdTimestamp = System.currentTimeMillis();
            Log.d(TAG, "Cached Node ID for session: " + nodeIdHex);
        }
        
        return nodeIdHex;
    }
    
    private void startScan() {
        Log.d(TAG, "Starting BLE scan");
        
        // Check permissions
        if (!bleScanner.hasRequiredPermissions()) {
            showPermissionDialog();
            return;
        }
        
        // Check if Bluetooth is enabled
        if (!bleScanner.isBluetoothEnabled()) {
            showError("Active le Bluetooth");
            return;
        }
        
        // Clear previous results
        deviceAdapter.clearDevices();
        statusText.setText("Recherche des radios Meshtastic…");
        scanProgress.setVisibility(View.VISIBLE);
        
        // Start scan
        bleScanner.startScan();
        isScanning = true;
        updateScanButton();
    }
    
    private void stopScan() {
        Log.d(TAG, "Stopping BLE scan");
        bleScanner.stopScan();
        isScanning = false;
        updateScanButton();
        scanProgress.setVisibility(View.GONE);
        statusText.setText("Recherche arrêtée");
    }
    
    private void updateScanButton() {
        if (isScanning) {
            scanButton.setText("Arrêter");
        } else {
            scanButton.setText("Par Bluetooth");
        }
    }
    
    private void connectToDevice(MeshtasticBleScanner.MeshtasticDevice device) {
        Log.d(TAG, "Connecting to device: " + device.getName() + " (" + device.getAddress() + ")");

        // Store device info for status display
        currentDeviceAddress = device.getAddress();
        currentDeviceName = device.getName();

        // Also store in preferences for future auto-reconnection using ATAK preferences
        String prefKey = "plugin.meshtastic.last_device_name_" + device.getAddress();
        preferences.set(prefKey, device.getName());
        Log.d(TAG, "Stored device name for future auto-reconnection: " + device.getName());

        // Show connecting dialog
        AlertDialog.Builder builder = new AlertDialog.Builder(getMapView().getContext());
        builder.setTitle("Connexion");
        builder.setMessage("Connexion à " + device.getName() + "…");
        builder.setCancelable(false);
        AlertDialog dialog = builder.create();
        dialog.show();

        // Stop scanning
        stopScan();

        // Connect to device
        meshtasticBridge.connectBluetooth(device.getAddress());

        // Dismiss dialog after a short delay
        uiHandler.postDelayed(() -> {
            dialog.dismiss();
            updateConnectionStatus();
        }, 2000);
    }

    private void connectUsb() {
        Log.d(TAG, "Attempting to connect via USB");

        // Check if bridge is properly initialized
        if (meshtasticBridge == null) {
            Log.e(TAG, "MeshtasticBridge is null, cannot connect via USB");
            showError("Le plugin n'a pas démarré correctement. Redémarre ATAK.");
            return;
        }

        // Store device info for status display (USB doesn't have address/name like Bluetooth)
        currentDeviceAddress = "USB";
        currentDeviceName = "Radio USB";

        // Show connecting dialog
        AlertDialog.Builder builder = new AlertDialog.Builder(getMapView().getContext());
        builder.setTitle("Connexion");
        builder.setMessage("Connexion en USB…\n\nBranche la radio avec un câble de données et accepte la demande d'accès USB.");
        builder.setCancelable(false);
        AlertDialog dialog = builder.create();
        dialog.show();

        // Stop scanning if active
        if (isScanning) {
            stopScan();
        }

        // Update status to show connecting
        statusText.setText("Connexion en USB…");

        try {
            // Connect via USB (empty device path means auto-detect)
            meshtasticBridge.connectUsb("");
        } catch (Exception e) {
            Log.e(TAG, "Error connecting via USB: " + e.getMessage(), e);
            dialog.dismiss();
            showError("Échec de la connexion USB : " + e.getMessage());
            return;
        }

        // Dismiss dialog after a short delay
        uiHandler.postDelayed(() -> {
            dialog.dismiss();
            updateConnectionStatus();
        }, 3000); // Longer delay for USB connection
    }
    
    private void updateConnectionStatus() {
        MeshtasticManager.ConnectionState state = meshtasticBridge.getConnectionState();
        
        // Check if connection state has changed or if metadata update is needed
        boolean stateChanged = (lastConnectionState != state);
        // Only check for node info when connected & configured to avoid excessive calls
        boolean hasNodeInfo = false;
        if (state == MeshtasticManager.ConnectionState.CONFIGURED) {
            hasNodeInfo = (getCachedNodeIdHex(state) != null);
        }
        boolean nodeInfoChanged = (lastHadNodeInfo != hasNodeInfo);
        boolean shouldUpdateMetadata = stateChanged || metadataUpdateNeeded || nodeInfoChanged;
        
        String statusMessage;
        String connectionTypeText;
        int statusColor;
        
        // Determine connection type based on current device info
        boolean isUsbConnection = "USB".equals(currentDeviceAddress);
        String connType = isUsbConnection ? "USB" : "Bluetooth";

        switch (state) {
            case CONNECTED:
                statusMessage = "connectée, lecture en cours";
                connectionTypeText = connType;
                statusColor = 0xFF00FF00; // Green
                disconnectButton.setEnabled(true);

                // Show status tab cards
                if (signalInfoCard != null) {
                    // Show signal info for Bluetooth, hide for USB (no RSSI)
                    signalInfoCard.setVisibility(isUsbConnection ? View.GONE : View.VISIBLE);
                }
                if (statsCard != null) statsCard.setVisibility(View.VISIBLE);

                // Force device info update when newly connected
                if (stateChanged) {
                    Log.d(TAG, "State changed to CONNECTED, forcing UI updates");
                    updateDeviceInfoForced();
                    // Force metadata update on connection
                    metadataUpdateNeeded = true;
                }
                break;

            case CONNECTING:
                statusMessage = "connexion…";
                connectionTypeText = connType + " (connexion…)";
                statusColor = 0xFFFFFF00; // Yellow
                disconnectButton.setEnabled(false);

                // Hide status tab cards while connecting
                if (signalInfoCard != null) signalInfoCard.setVisibility(View.GONE);
                if (statsCard != null) statsCard.setVisibility(View.GONE);
                break;

            case CONFIGURED:
                statusMessage = "connectée et prête";
                connectionTypeText = connType + " (prête)";
                statusColor = 0xFF00FF00; // Green
                disconnectButton.setEnabled(true);

                // Show status tab cards
                if (signalInfoCard != null) {
                    // Show signal info for Bluetooth, hide for USB (no RSSI)
                    signalInfoCard.setVisibility(isUsbConnection ? View.GONE : View.VISIBLE);
                }
                if (statsCard != null) statsCard.setVisibility(View.VISIBLE);

                // Force device info update when newly configured
                if (stateChanged) {
                    Log.d(TAG, "State changed to CONFIGURED, forcing UI updates");
                    updateDeviceInfoForced();
                    // Force metadata update on configuration
                    metadataUpdateNeeded = true;
                }
                break;
                
            case DISCONNECTED:
            default:
                statusMessage = "non connectée";
                connectionTypeText = "aucune";
                statusColor = 0xFFFF0000; // Red
                disconnectButton.setEnabled(false);
                
                // Clear device info when disconnected
                currentDeviceAddress = null;
                currentDeviceName = null;
                
                // Clear cached node ID when disconnected
                cachedNodeIdHex = null;
                cachedNodeIdTimestamp = 0;
                
                // Reset test message flag for next connection
                testMessageSent = false;
                
                // Hide status tab cards and device metadata when disconnected
                if (signalInfoCard != null) signalInfoCard.setVisibility(View.GONE);
                if (statsCard != null) statsCard.setVisibility(View.GONE);
                
                // Hide metadata card when disconnected - but only if state actually changed
                if (stateChanged && deviceMetadataCard != null) {
                    deviceMetadataCard.setVisibility(View.GONE);
                    metadataUpdateNeeded = true; // Reset for next connection
                }
                break;
        }
        
        // Update connection tab status
        connectionStatus.setText("État : " + statusMessage);
        connectionStatus.setTextColor(statusColor);
        
        // Update status tab details
        if (connectionType != null) {
            connectionType.setText("Type : " + connectionTypeText);
            connectionType.setTextColor(statusColor);
        }
        
        // For auto-reconnection, try to get device info from saved preferences
        if (currentDeviceAddress == null && (state == MeshtasticManager.ConnectionState.CONNECTED || 
                                             state == MeshtasticManager.ConnectionState.CONFIGURED)) {
            // Auto-connection happened, get device info from bridge or preferences
            String lastConnectionInfo = meshtasticBridge.getLastConnectionInfo();
            if (lastConnectionInfo != null && lastConnectionInfo.startsWith("Bluetooth:")) {
                // Parse the connection info: "Bluetooth: name (address)"
                try {
                    String[] parts = lastConnectionInfo.substring(10).trim().split("\\(");  // Remove "Bluetooth: "
                    if (parts.length == 2) {
                        currentDeviceName = parts[0].trim();
                        currentDeviceAddress = parts[1].replace(")", "").trim();
                        Log.d(TAG, "Auto-connection detected, restored device info from bridge: " + currentDeviceName + " (" + currentDeviceAddress + ")");
                        
                        // Force metadata update since this is a new connection with restored info
                        metadataUpdateNeeded = true;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Failed to parse last connection info: " + lastConnectionInfo);
                }
            }
            
            // Alternative: try to get from stored preferences if bridge info is not available
            if (currentDeviceAddress == null) {
                // Try to get from ATAK preferences using the stored Bluetooth address
                String storedAddress = preferences.get("plugin.meshtastic.last_bluetooth_address", null);
                if (storedAddress != null) {
                    currentDeviceAddress = storedAddress;
                    String prefKey = "plugin.meshtastic.last_device_name_" + storedAddress;
                    currentDeviceName = preferences.get(prefKey, "Meshtastic Device");
                    Log.d(TAG, "Auto-connection detected, restored device info from preferences: " + currentDeviceName + " (" + currentDeviceAddress + ")");
                    
                    // Force metadata update since this is a new connection with restored info
                    metadataUpdateNeeded = true;
                }
            }
        }
        
        if (deviceAddress != null) {
            deviceAddress.setText("Adresse : " + (currentDeviceAddress != null ? currentDeviceAddress : "–"));
        }
        
        if (deviceName != null) {
            deviceName.setText("Nom : " + (currentDeviceName != null ? currentDeviceName : "–"));
        }

        // Update signal strength if connected via Bluetooth - skip for USB
        if (signalStrength != null) {
            if ((state == MeshtasticManager.ConnectionState.CONNECTED ||
                 state == MeshtasticManager.ConnectionState.CONFIGURED) && !isUsbConnection) {
                try {
                    // Throttled RSSI requests to avoid spamming the Bluetooth interface
                    long currentTime = System.currentTimeMillis();
                    if (currentTime - lastRssiRequest > RSSI_REQUEST_INTERVAL_MS) {
                        meshtasticBridge.requestRssi(); // Trigger a fresh RSSI reading
                        lastRssiRequest = currentTime;
                    }

                    // Always get current cached RSSI value
                    int rssiValue = meshtasticBridge.getCurrentRssi();

                    if (rssiValue < 0) { // RSSI values are negative (e.g., -60 dBm)
                        // Show actual RSSI value
                        signalStrength.setText("Signal : " + rssiValue + " dBm");
                    } else if (rssiValue == 0) {
                        // RSSI not available yet
                        signalStrength.setText("Signal : lecture…");
                    } else {
                        // Shouldn't happen, but handle positive values
                        signalStrength.setText("Signal : " + rssiValue + " dBm");
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Failed to get RSSI: " + e.getMessage());
                    signalStrength.setText("Signal : inconnu");
                }
            } else if (isUsbConnection) {
                signalStrength.setText("Signal : – (USB)");
            } else {
                signalStrength.setText("Signal : –");
            }
        }
        
        // Update connection time if connected
        if (connectionTime != null) {
            if (state == MeshtasticManager.ConnectionState.CONNECTED || 
                state == MeshtasticManager.ConnectionState.CONFIGURED) {
                // Show current status instead of hardcoded placeholder
                connectionTime.setText("Connexion : active");
            } else {
                connectionTime.setText("Connexion : –");
            }
        }
        
        // Update message counters with actual stats from bridge
        if (messagesSent != null || messagesReceived != null) {
            try {
                // Get actual message statistics from the bridge including received count
                kotlin.Triple<Integer, Integer, Integer> stats = meshtasticBridge.getDetailedMessageStats();
                if (messagesSent != null) {
                    messagesSent.setText("Messages envoyés : " + stats.component1());
                }
                if (messagesReceived != null) {
                    messagesReceived.setText("Messages reçus : " + stats.component3());
                }
            } catch (Exception e) {
                // Fallback to default values
                if (messagesSent != null) {
                    messagesSent.setText("Messages envoyés : 0");
                }
                if (messagesReceived != null) {
                    messagesReceived.setText("Messages reçus : 0");
                }
            }
        }
        
        // Update device metadata if needed
        if (shouldUpdateMetadata) {
            Log.d(TAG, "Calling updateDeviceMetadata() - shouldUpdateMetadata is true");
            updateDeviceMetadata();
            // The device sends its metadata and LoRa config a few seconds after the link
            // comes up. Until both are in, keep refreshing; otherwise the fields stay on
            // "Retrieving..." for the rest of the connection.
            boolean linkUp = state == MeshtasticManager.ConnectionState.CONNECTED
                    || state == MeshtasticManager.ConnectionState.CONFIGURED;
            metadataUpdateNeeded = linkUp
                    && (meshtasticBridge.getDeviceMetadata() == null || meshtasticBridge.getLoraConfig() == null);
        }

        // Update device metrics (always try to update when connected)
        if (state == MeshtasticManager.ConnectionState.CONNECTED ||
            state == MeshtasticManager.ConnectionState.CONFIGURED) {
            updateDeviceMetrics();
        }

        if (stateChanged) {
            radioSettingsPane.onRadioChanged();
            chatPane.refresh();
        }

        // Update last known connection state and node info status
        lastConnectionState = state;
        lastHadNodeInfo = hasNodeInfo;
    }
    
    private void showError(String message) {
        Toast.makeText(pluginContext, message, Toast.LENGTH_LONG).show();
        statusText.setText("Erreur : " + message);
    }
    
    private void showPermissionDialog() {
        AlertDialog.Builder builder = new AlertDialog.Builder(getMapView().getContext());
        builder.setTitle("Autorisation nécessaire");
        builder.setMessage("Pour trouver les radios, ATAK a besoin de l'autorisation Bluetooth (Appareils à proximité). Donne-la dans les paramètres Android d'ATAK.");
        builder.setPositiveButton("OK", null);
        builder.show();
    }


    @Override
    protected void disposeImpl() {
        if (bleScanner != null) {
            bleScanner.cleanup();
        }
        if (meshtasticBridge != null) {
            meshtasticBridge.setLockdownListener(null);
        }
        dismissPassphraseDialog();
        dismissBackoffDialog();
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = intent.getAction();
        if (SHOW_MESHTASTIC.equals(action)) {
            String conversation = intent.getStringExtra(EXTRA_CONVERSATION);
            if (conversation != null) {
                tabHost.setCurrentTabByTag("chat");
                chatPane.open(conversation);
            }
            showDropDown(templateView, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH,
                    HALF_HEIGHT, false, this);
        }
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void onDropDownVisible(boolean v) {
        visible = v;
        chatPane.setShown(v && "chat".equals(tabHost.getCurrentTabTag()));
        if (v) {
            // Immediately update status when dropdown becomes visible
            updateConnectionStatus();
            // Resume rapid updates when visible (observeScanResults is already running)
        } else {
            // Stop scanning when hidden, but keep status polling running
            if (isScanning) {
                stopScan();
            }
        }
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownClose() {
        visible = false;
        chatPane.setShown(false);
        if (isScanning) {
            stopScan();
        }
    }
    
    /**
     * Called when auto-reconnection completes successfully
     * This ensures UI is updated properly for auto-connections
     */
    public void onAutoReconnectionComplete() {
        Log.d(TAG, "Auto-reconnection completed, forcing complete UI refresh");
        uiHandler.post(() -> {
            // Clear cached device info to force fresh lookup
            currentDeviceAddress = null;
            currentDeviceName = null;
            metadataUpdateNeeded = true;
            
            // Force immediate status update
            updateConnectionStatus();
            updateDeviceInfoForced();
            
            Log.d(TAG, "Auto-reconnection UI refresh completed");
        });
    }
    
    /**
     * Called by the bridge whenever a Config response is parsed and cached. The
     * Device-Information card reads from cached config; this push lets it re-render
     * after a post-reboot reconnect without the user toggling Disconnect/Connect.
     */
    public void onConfigUpdated() {
        uiHandler.post(() -> {
            radioSettingsPane.onRadioChanged();
            updateConnectionStatus();
            updateDeviceInfoForced();
        });
    }

    /**
     * Called when device name is updated (e.g., when NodeInfo is received)
     * This refreshes the UI to show the updated device name
     */
    public void onDeviceNameUpdated() {
        Log.i(TAG, "Device name updated - refreshing UI");
        uiHandler.post(() -> {
            // Reload device name from preferences if we have a device address
            if (currentDeviceAddress != null) {
                String prefKey = "plugin.meshtastic.last_device_name_" + currentDeviceAddress;
                String updatedName = preferences.get(prefKey, "Meshtastic Device");
                Log.i(TAG, "Reloaded device name: " + prefKey + " = " + updatedName);
                currentDeviceName = updatedName;
            } else {
                Log.w(TAG, "Cannot reload device name - currentDeviceAddress is null");
                currentDeviceName = null;
            }
            
            // Force immediate status update to refresh the name display
            updateConnectionStatus();
            updateDeviceInfoForced();
            
            Log.i(TAG, "Device name UI refresh completed");
        });
    }
    
    /**
     * Get the intent filter for this receiver
     */
    public DocumentedIntentFilter getFilter() {
        DocumentedIntentFilter filter = new DocumentedIntentFilter();
        filter.addAction(SHOW_MESHTASTIC);
        return filter;
    }
    
    /**
     * Device list adapter for the ListView
     */
    private class DeviceListAdapter extends BaseAdapter {
        private List<MeshtasticBleScanner.MeshtasticDevice> devices = new ArrayList<>();
        
        public void updateDevices(Map<String, MeshtasticBleScanner.MeshtasticDevice> deviceMap) {
            devices.clear();
            devices.addAll(deviceMap.values());
            
            // Sort by RSSI (strongest signal first) and Meshtastic devices first
            Collections.sort(devices, (d1, d2) -> {
                // Meshtastic devices first
                if (d1.isMeshtastic() && !d2.isMeshtastic()) return -1;
                if (!d1.isMeshtastic() && d2.isMeshtastic()) return 1;
                // Then by RSSI
                return Integer.compare(d2.getRssi(), d1.getRssi());
            });
            
            notifyDataSetChanged();
        }
        
        public void clearDevices() {
            devices.clear();
            notifyDataSetChanged();
        }
        
        @Override
        public int getCount() {
            return devices.size();
        }
        
        @Override
        public MeshtasticBleScanner.MeshtasticDevice getItem(int position) {
            return devices.get(position);
        }
        
        @Override
        public long getItemId(int position) {
            return position;
        }
        
        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = convertView;
            if (view == null) {
                LayoutInflater inflater = LayoutInflater.from(pluginContext);
                view = inflater.inflate(R.layout.device_list_item, parent, false);
            }
            
            MeshtasticBleScanner.MeshtasticDevice device = getItem(position);
            
            TextView nameText = view.findViewById(R.id.device_name);
            TextView addressText = view.findViewById(R.id.device_address);
            TextView rssiText = view.findViewById(R.id.device_rssi);
            ImageView icon = view.findViewById(R.id.device_icon);
            
            nameText.setText(device.getName());
            addressText.setText(device.getAddress());
            rssiText.setText("Signal : " + device.getRssi() + " dBm");
            
            // Highlight Meshtastic devices
            if (device.isMeshtastic()) {
                nameText.setTextColor(0xFF00AA00); // Green for Meshtastic
                icon.setImageResource(R.drawable.ic_meshtastic);
            } else {
                nameText.setTextColor(0xFFFFFFFF); // White for others
                icon.setImageResource(R.drawable.ic_bluetooth);
            }
            
            return view;
        }
    }
}