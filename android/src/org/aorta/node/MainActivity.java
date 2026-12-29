package org.aorta.node;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

public class MainActivity extends Activity implements AortaNodeService.StatusListener {
    private static final int COLOR_BG = Color.parseColor("#0A0A0A");
    private static final int COLOR_SURFACE = Color.parseColor("#111111");
    private static final int COLOR_RAISED = Color.parseColor("#161616");
    private static final int COLOR_BORDER = Color.parseColor("#222222");
    private static final int COLOR_BORDER_STRONG = Color.parseColor("#333333");
    private static final int COLOR_INK = Color.parseColor("#F2F2F2");
    private static final int COLOR_MUTED = Color.parseColor("#9A9A9A");
    private static final int COLOR_ACCENT = Color.parseColor("#DC1F3A");
    private static final int COLOR_WARN = Color.parseColor("#E5A93C");
    private static final int REQ_NOTIFICATIONS = 42;

    private enum Tab {
        DASHBOARD,
        LOGS,
        MAINTENANCE
    }

    private SharedPreferences prefs;
    private AortaNodeService nodeService;
    private boolean bound;
    private NodeNetwork selectedNetwork = NodeNetwork.PREVIEW;
    private PowerMode selectedPowerMode = PowerMode.BURST;
    private Tab activeTab = Tab.DASHBOARD;
    private NodeStatusSnapshot currentSnapshot = NodeStatusSnapshot.idle(NodeNetwork.PREVIEW);
    private String loadedDashboardUrl = "";
    private boolean activityStarted;
    private boolean webViewActive = true;
    private boolean logsDirty;
    private boolean logRefreshScheduled;

    private final Map<NodeNetwork, Button> networkButtons = new EnumMap<>(NodeNetwork.class);
    private final Map<PowerMode, Button> powerModeButtons = new EnumMap<>(PowerMode.class);
    private final Map<Tab, Button> tabButtons = new EnumMap<>(Tab.class);
    private final Map<NodeNetwork, TextView> storageRows = new EnumMap<>(NodeNetwork.class);

    private TextView statusBadge;
    private Button syncNowButton;
    private Button actionButton;
    private FrameLayout contentHost;
    private View dashboardContainer;
    private TextView burstBanner;
    private LinearLayout statusCard;
    private TextView statusCardTitle;
    private TextView statusCardDetail;
    private TextView statusCardError;
    private WebView webView;
    private View logsContainer;
    private TextView logsText;
    private ScrollView logsScroll;
    private View maintenanceContainer;
    private TextView freeSpaceText;
    private CheckBox validateCheck;
    private CheckBox inboundP2pCheck;
    private TextView powerSummaryText;
    private CheckBox unmeteredOnlyCheck;
    private CheckBox lowBatteryCheck;
    private Button batteryButton;
    private Button resetDbButton;

    private final Runnable debouncedLogRefresh = new Runnable() {
        @Override
        public void run() {
            logRefreshScheduled = false;
            if (activeTab == Tab.LOGS && logsDirty) {
                logsDirty = false;
                refreshLogsView();
            }
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            nodeService = ((AortaNodeService.LocalBinder) binder).getService();
            bound = true;
            nodeService.addListener(MainActivity.this);
            NodeStatusSnapshot snap = nodeService.getSnapshot();
            if (snap.state == NodeLifecycleState.SLEEPING_BURST
                    && (System.currentTimeMillis() - BurstSyncCoordinator.getLastBurstSyncMs(MainActivity.this))
                            >= BurstSyncCoordinator.BURST_AUTO_REFRESH_MS) {
                triggerSyncNow();
            }
            refreshLogsView();
            refreshMaintenanceView();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            nodeService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(AortaNodeService.PREFS_NAME, MODE_PRIVATE);
        selectedNetwork = NodeNetwork.fromSlug(prefs.getString(AortaNodeService.PREF_NETWORK, NodeNetwork.PREVIEW.slug));
        selectedPowerMode = PowerMode.fromSlug(prefs.getString(AortaNodeService.PREF_POWER_MODE, PowerMode.BURST.slug));
        currentSnapshot = NodeStatusSnapshot.idle(selectedNetwork);
        requestNotificationPermissionIfNeeded();
        getWindow().setStatusBarColor(COLOR_BG);
        getWindow().setNavigationBarColor(COLOR_BG);
        buildUi();
        renderNetworkButtons();
        renderPowerModeButtons();
        renderTabButtons();
        showActiveTab();
        applySnapshot(currentSnapshot);
        syncWebViewActiveState();
        refreshMaintenanceView();
    }

    @Override
    protected void onStart() {
        super.onStart();
        activityStarted = true;
        Intent intent = new Intent(this, AortaNodeService.class);
        bindService(intent, connection, Context.BIND_AUTO_CREATE);
        syncWebViewActiveState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (activeTab == Tab.MAINTENANCE) {
            refreshMaintenanceView();
        }
        syncWebViewActiveState();
    }

    @Override
    protected void onStop() {
        activityStarted = false;
        syncWebViewActiveState();
        if (logsText != null) {
            logsText.removeCallbacks(debouncedLogRefresh);
            logRefreshScheduled = false;
        }
        if (bound && nodeService != null) {
            nodeService.removeListener(this);
            unbindService(connection);
            bound = false;
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onStatusChanged(final NodeStatusSnapshot snapshot) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                currentSnapshot = snapshot;
                applySnapshot(snapshot);
                if (activeTab == Tab.MAINTENANCE) {
                    refreshMaintenanceView();
                }
            }
        });
    }

    @Override
    public void onLogAppended() {
        if (activeTab != Tab.LOGS) {
            logsDirty = true;
            return;
        }
        logsDirty = true;
        if (!logRefreshScheduled && logsText != null) {
            logRefreshScheduled = true;
            logsText.postDelayed(debouncedLogRefresh, 500L);
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
            }
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets ins = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    v.setPadding(ins.left, ins.top, ins.right, ins.bottom);
                } else {
                    v.setPadding(
                            insets.getSystemWindowInsetLeft(),
                            insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(),
                            insets.getSystemWindowInsetBottom());
                }
                return insets;
            }
        });

        View accentStrip = new View(this);
        accentStrip.setBackgroundColor(COLOR_ACCENT);
        root.addView(accentStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(12), dp(10), dp(12), dp(8));

        TextView title = new TextView(this);
        title.setText("Aorta");
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        statusBadge = new TextView(this);
        statusBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusBadge.setTextColor(COLOR_INK);
        statusBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.leftMargin = dp(10);
        header.addView(statusBadge, badgeLp);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        syncNowButton = makeButton("Sync", false);
        syncNowButton.setVisibility(View.GONE);
        syncNowButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerSyncNow();
            }
        });
        LinearLayout.LayoutParams syncLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        syncLp.rightMargin = dp(6);
        header.addView(syncNowButton, syncLp);

        actionButton = makeButton("Start", true);
        actionButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPrimaryActionClick();
            }
        });
        header.addView(actionButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        root.addView(header);

        LinearLayout netRow = new LinearLayout(this);
        netRow.setOrientation(LinearLayout.HORIZONTAL);
        netRow.setPadding(dp(12), 0, dp(12), dp(8));
        for (final NodeNetwork net : NodeNetwork.values()) {
            Button btn = makeButton(net.displayName, false);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    onNetworkSelected(net);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.rightMargin = net == NodeNetwork.MAINNET ? 0 : dp(6);
            netRow.addView(btn, lp);
            networkButtons.put(net, btn);
        }
        root.addView(netRow);

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(12), 0, dp(12), dp(8));
        String[] tabLabels = {"Dashboard", "Logs", "Maintenance"};
        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            final Tab tab = tabs[i];
            Button btn = makeButton(tabLabels[i], false);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeTab = tab;
                    renderTabButtons();
                    showActiveTab();
                    syncWebViewActiveState();
                    if (tab == Tab.LOGS) {
                        logsDirty = false;
                        refreshLogsView();
                    } else if (tab == Tab.MAINTENANCE) {
                        refreshMaintenanceView();
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            lp.rightMargin = i == tabs.length - 1 ? 0 : dp(6);
            tabRow.addView(btn, lp);
            tabButtons.put(tab, btn);
        }
        root.addView(tabRow);

        View divider = new View(this);
        divider.setBackgroundColor(COLOR_BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        contentHost = new FrameLayout(this);
        root.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        buildDashboardTab();
        buildLogsTab();
        buildMaintenanceTab();

        setContentView(root);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildDashboardTab() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(COLOR_BG);

        webView = new WebView(this);
        webView.setBackgroundColor(COLOR_BG);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && "127.0.0.1".equals(uri.getHost())) {
                    return false;
                }
                if (uri != null && "file".equals(uri.getScheme())) {
                    String path = uri.getPath();
                    String filesRoot = getFilesDir().getAbsolutePath();
                    return path == null || !path.startsWith(filesRoot);
                }
                return true;
            }
        });
        frame.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        burstBanner = new TextView(this);
        burstBanner.setTextColor(COLOR_INK);
        burstBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        burstBanner.setBackground(makeCard(COLOR_RAISED, COLOR_ACCENT, dp(6)));
        burstBanner.setPadding(dp(10), dp(6), dp(10), dp(6));
        burstBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams bannerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        bannerLp.setMargins(dp(10), dp(8), dp(10), 0);
        frame.addView(burstBanner, bannerLp);

        statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(makeCard(COLOR_SURFACE, COLOR_BORDER, dp(8)));
        statusCard.setPadding(dp(16), dp(16), dp(16), dp(16));

        statusCardTitle = new TextView(this);
        statusCardTitle.setTextColor(COLOR_INK);
        statusCardTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        statusCardTitle.setTypeface(Typeface.DEFAULT_BOLD);
        statusCard.addView(statusCardTitle);

        statusCardDetail = new TextView(this);
        statusCardDetail.setTextColor(COLOR_MUTED);
        statusCardDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = dp(8);
        statusCard.addView(statusCardDetail, detailLp);

        statusCardError = new TextView(this);
        statusCardError.setTextColor(COLOR_ACCENT);
        statusCardError.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusCardError.setVisibility(View.GONE);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(10);
        statusCard.addView(statusCardError, errLp);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        cardLp.setMargins(dp(12), dp(12), dp(12), dp(12));
        frame.addView(statusCard, cardLp);

        dashboardContainer = frame;
        contentHost.addView(dashboardContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildLogsTab() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(10), dp(12), dp(12));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button copyBtn = makeButton("Copy Logs", false);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    String text = nodeService != null ? nodeService.getRecentLogs() : "";
                    cm.setPrimaryClip(ClipData.newPlainText("aorta-logs", text));
                    Toast.makeText(MainActivity.this, "Logs copied", Toast.LENGTH_SHORT).show();
                }
            }
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        copyLp.rightMargin = dp(6);
        actions.addView(copyBtn, copyLp);

        Button clearBtn = makeButton("Clear Logs", false);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (nodeService != null) {
                    nodeService.clearLogs();
                }
                refreshLogsView();
            }
        });
        actions.addView(clearBtn, new LinearLayout.LayoutParams(0, dp(36), 1f));
        panel.addView(actions);

        logsScroll = new ScrollView(this);
        logsScroll.setBackground(makeCard(COLOR_SURFACE, COLOR_BORDER, dp(6)));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = dp(10);

        logsText = new TextView(this);
        logsText.setTypeface(Typeface.MONOSPACE);
        logsText.setTextColor(COLOR_INK);
        logsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logsText.setPadding(dp(10), dp(10), dp(10), dp(10));
        logsText.setText("No log output yet.");
        logsScroll.addView(logsText);
        panel.addView(logsScroll, scrollLp);

        logsContainer = panel;
        contentHost.addView(logsContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildMaintenanceTab() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(12), dp(12), dp(12), dp(16));

        LinearLayout storageCard = new LinearLayout(this);
        storageCard.setOrientation(LinearLayout.VERTICAL);
        storageCard.setBackground(makeCard(COLOR_SURFACE, COLOR_BORDER, dp(8)));
        storageCard.setPadding(dp(14), dp(14), dp(14), dp(14));

        TextView storageTitle = new TextView(this);
        storageTitle.setText("Storage and databases");
        storageTitle.setTextColor(COLOR_INK);
        storageTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        storageTitle.setTypeface(Typeface.DEFAULT_BOLD);
        storageCard.addView(storageTitle);

        freeSpaceText = new TextView(this);
        freeSpaceText.setTextColor(COLOR_MUTED);
        freeSpaceText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams freeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        freeLp.topMargin = dp(4);
        freeLp.bottomMargin = dp(8);
        storageCard.addView(freeSpaceText, freeLp);

        for (NodeNetwork net : NodeNetwork.values()) {
            TextView row = new TextView(this);
            row.setTextColor(COLOR_INK);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            row.setTypeface(Typeface.MONOSPACE);
            row.setPadding(0, dp(4), 0, dp(4));
            storageCard.addView(row);
            storageRows.put(net, row);
        }
        body.addView(storageCard);

        LinearLayout optionsCard = new LinearLayout(this);
        optionsCard.setOrientation(LinearLayout.VERTICAL);
        optionsCard.setBackground(makeCard(COLOR_SURFACE, COLOR_BORDER, dp(8)));
        optionsCard.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams optLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        optLp.topMargin = dp(12);

        TextView optTitle = new TextView(this);
        optTitle.setText("Runtime options");
        optTitle.setTextColor(COLOR_INK);
        optTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        optTitle.setTypeface(Typeface.DEFAULT_BOLD);
        optionsCard.addView(optTitle);

        validateCheck = makeCheckBox(
                "Validate ChainDB on next start (--validate-db)",
                prefs.getBoolean(AortaNodeService.PREF_VALIDATE_NEXT, false));
        validateCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(AortaNodeService.PREF_VALIDATE_NEXT, isChecked).apply();
            }
        });
        optionsCard.addView(validateCheck);

        inboundP2pCheck = makeCheckBox(
                "Accept inbound P2P connections on port 3001",
                prefs.getBoolean(AortaNodeService.PREF_INBOUND_P2P, false));
        inboundP2pCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(AortaNodeService.PREF_INBOUND_P2P, isChecked).apply();
            }
        });
        optionsCard.addView(inboundP2pCheck);
        body.addView(optionsCard, optLp);

        LinearLayout powerCard = new LinearLayout(this);
        powerCard.setOrientation(LinearLayout.VERTICAL);
        powerCard.setBackground(makeCard(COLOR_SURFACE, COLOR_BORDER, dp(8)));
        powerCard.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams powerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        powerLp.topMargin = dp(12);

        TextView powerTitle = new TextView(this);
        powerTitle.setText("Power and battery");
        powerTitle.setTextColor(COLOR_INK);
        powerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        powerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        powerCard.addView(powerTitle);

        PowerMode[] powerModes = PowerMode.values();
        for (int rowIdx = 0; rowIdx < powerModes.length; rowIdx += 2) {
            LinearLayout powerRow = new LinearLayout(this);
            powerRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams powerRowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            powerRowLp.topMargin = rowIdx == 0 ? dp(10) : dp(6);
            for (int col = 0; col < 2; col++) {
                int idx = rowIdx + col;
                if (idx >= powerModes.length) {
                    powerRow.addView(new View(this), new LinearLayout.LayoutParams(0, dp(34), 1f));
                    continue;
                }
                final PowerMode mode = powerModes[idx];
                Button btn = makeButton(mode.displayName, false);
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onPowerModeSelected(mode);
                    }
                });
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, dp(34), 1f);
                mlp.rightMargin = col == 0 ? dp(6) : 0;
                powerRow.addView(btn, mlp);
                powerModeButtons.put(mode, btn);
            }
            powerCard.addView(powerRow, powerRowLp);
        }

        powerSummaryText = new TextView(this);
        powerSummaryText.setTextColor(COLOR_MUTED);
        powerSummaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams psumLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        psumLp.topMargin = dp(8);
        psumLp.bottomMargin = dp(4);
        powerCard.addView(powerSummaryText, psumLp);

        unmeteredOnlyCheck = makeCheckBox(
                "Wi-Fi / unmetered network only (pause on cellular)",
                prefs.getBoolean(AortaNodeService.PREF_UNMETERED_ONLY, false));
        unmeteredOnlyCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(AortaNodeService.PREF_UNMETERED_ONLY, isChecked).apply();
                pushPowerPrefsToService();
            }
        });
        powerCard.addView(unmeteredOnlyCheck);

        lowBatteryCheck = makeCheckBox(
                "Auto-stop below 15% battery when unplugged",
                prefs.getBoolean(AortaNodeService.PREF_AUTO_STOP_LOW_BATTERY, true));
        lowBatteryCheck.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(AortaNodeService.PREF_AUTO_STOP_LOW_BATTERY, isChecked).apply();
                pushPowerPrefsToService();
            }
        });
        powerCard.addView(lowBatteryCheck);
        body.addView(powerCard, powerLp);

        batteryButton = makeButton("Exempt from Android battery optimization", false);
        batteryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestBatteryExemption();
            }
        });
        LinearLayout.LayoutParams batLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        batLp.topMargin = dp(12);
        body.addView(batteryButton, batLp);

        resetDbButton = makeButton("Reset selected network ChainDB", false);
        resetDbButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmResetSelectedDatabase();
            }
        });
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        rstLp.topMargin = dp(10);
        body.addView(resetDbButton, rstLp);

        scroll.addView(body);
        maintenanceContainer = scroll;
        contentHost.addView(maintenanceContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void onNetworkSelected(final NodeNetwork net) {
        if (net == selectedNetwork) {
            return;
        }
        if (currentSnapshot.state.isActive() && currentSnapshot.activeNetwork != net) {
            new AlertDialog.Builder(this)
                    .setTitle("Switch active network")
                    .setMessage("Switch active node from "
                            + currentSnapshot.activeNetwork.displayName
                            + " to "
                            + net.displayName
                            + "?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Switch", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            selectedNetwork = net;
                            prefs.edit().putString(AortaNodeService.PREF_NETWORK, net.slug).apply();
                            renderNetworkButtons();
                            startNodeService(net);
                        }
                    })
                    .show();
            return;
        }
        selectedNetwork = net;
        prefs.edit().putString(AortaNodeService.PREF_NETWORK, net.slug).apply();
        renderNetworkButtons();
        applySnapshot(currentSnapshot);
        refreshMaintenanceView();
    }

    private void onPrimaryActionClick() {
        boolean active = currentSnapshot.state.isActive();
        if (!active) {
            startNodeService(selectedNetwork);
            return;
        }
        if (currentSnapshot.activeNetwork != selectedNetwork) {
            startNodeService(selectedNetwork);
            return;
        }
        Intent stopIntent = new Intent(this, AortaNodeService.class);
        stopIntent.setAction(AortaNodeService.ACTION_STOP);
        startService(stopIntent);
    }

    private void onPowerModeSelected(PowerMode mode) {
        if (mode == selectedPowerMode) {
            return;
        }
        selectedPowerMode = mode;
        prefs.edit().putString(AortaNodeService.PREF_POWER_MODE, mode.slug).apply();
        renderPowerModeButtons();
        pushPowerPrefsToService();
        refreshMaintenanceView();
    }

    private void pushPowerPrefsToService() {
        if (bound && nodeService != null) {
            nodeService.updatePowerPreferences(
                    selectedPowerMode,
                    unmeteredOnlyCheck != null && unmeteredOnlyCheck.isChecked(),
                    lowBatteryCheck == null || lowBatteryCheck.isChecked());
        }
    }

    private void triggerSyncNow() {
        Intent syncIntent = new Intent(this, AortaNodeService.class);
        syncIntent.setAction(AortaNodeService.ACTION_SYNC_NOW);
        startForegroundService(syncIntent);
    }

    private void syncWebViewActiveState() {
        if (webView == null) {
            return;
        }
        boolean shouldRun = activityStarted
                && activeTab == Tab.DASHBOARD
                && (currentSnapshot.state == NodeLifecycleState.RUNNING
                        || currentSnapshot.state == NodeLifecycleState.SLEEPING_BURST);
        if (shouldRun && !webViewActive) {
            webView.onResume();
            webView.resumeTimers();
            webViewActive = true;
        } else if (!shouldRun && webViewActive) {
            webView.onPause();
            webView.pauseTimers();
            webViewActive = false;
        }
    }

    private void startNodeService(NodeNetwork net) {
        Intent startIntent = new Intent(this, AortaNodeService.class);
        startIntent.setAction(AortaNodeService.ACTION_START);
        startIntent.putExtra(AortaNodeService.EXTRA_NETWORK, net.slug);
        startIntent.putExtra(AortaNodeService.EXTRA_VALIDATE_DB, validateCheck.isChecked());
        startIntent.putExtra(AortaNodeService.EXTRA_INBOUND_P2P, inboundP2pCheck.isChecked());
        startIntent.putExtra(AortaNodeService.EXTRA_POWER_MODE, selectedPowerMode.slug);
        startIntent.putExtra(AortaNodeService.EXTRA_UNMETERED_ONLY, unmeteredOnlyCheck.isChecked());
        startIntent.putExtra(AortaNodeService.EXTRA_AUTO_STOP_LOW_BATTERY, lowBatteryCheck.isChecked());
        startForegroundService(startIntent);
    }

    private void requestBatteryExemption() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, "Already exempt from battery optimization", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.parse("package:" + getPackageName()));
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Battery settings screen unavailable", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmResetSelectedDatabase() {
        final NodeNetwork target = selectedNetwork;
        if (currentSnapshot.state.isActive() && currentSnapshot.activeNetwork == target) {
            Toast.makeText(this, "Stop " + target.displayName + " before resetting ChainDB", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Reset " + target.displayName + " ChainDB")
                .setMessage("Delete local ChainDB files for "
                        + target.displayName
                        + "? The next start will re-bootstrap via Mithril.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            NodeStorageManager.resetNetworkDatabase(getFilesDir(), target);
                            Toast.makeText(MainActivity.this, target.displayName + " ChainDB reset", Toast.LENGTH_SHORT).show();
                        } catch (IOException e) {
                            Toast.makeText(MainActivity.this, "Reset failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                        refreshMaintenanceView();
                        applySnapshot(currentSnapshot);
                    }
                })
                .show();
    }

    private void applySnapshot(NodeStatusSnapshot snap) {
        String badgeText = snap.state.isActive()
                ? snap.activeNetwork.displayName + " · " + snap.state.label
                : snap.state.label;
        int badgeStroke = COLOR_BORDER_STRONG;
        if (snap.state == NodeLifecycleState.RUNNING) {
            badgeStroke = snap.synced ? COLOR_ACCENT : COLOR_WARN;
        } else if (snap.state == NodeLifecycleState.SLEEPING_BURST) {
            badgeStroke = COLOR_ACCENT;
        } else if (snap.state == NodeLifecycleState.ERROR) {
            badgeStroke = COLOR_ACCENT;
        } else if (snap.state == NodeLifecycleState.BOOTSTRAPPING_MITHRIL
                || snap.state == NodeLifecycleState.STARTING_RUNTIME
                || snap.state == NodeLifecycleState.PROVISIONING) {
            badgeStroke = COLOR_WARN;
        }
        statusBadge.setText(badgeText);
        statusBadge.setBackground(makeCard(COLOR_RAISED, badgeStroke, dp(99)));

        if (!snap.state.isActive()) {
            actionButton.setText("Start");
            actionButton.setEnabled(true);
        } else if (snap.activeNetwork != selectedNetwork) {
            actionButton.setText("Switch");
            actionButton.setEnabled(true);
        } else {
            actionButton.setText(snap.state == NodeLifecycleState.STOPPING ? "Stopping" : "Stop");
            actionButton.setEnabled(snap.state != NodeLifecycleState.STOPPING);
        }

        syncNowButton.setVisibility(snap.state == NodeLifecycleState.SLEEPING_BURST ? View.VISIBLE : View.GONE);

        if (snap.state == NodeLifecycleState.RUNNING) {
            burstBanner.setVisibility(View.GONE);
            statusCard.setVisibility(View.GONE);
            webView.setVisibility(View.VISIBLE);
            syncWebViewActiveState();
            String url = "http://127.0.0.1:" + snap.metricsPort + "/";
            if (!url.equals(loadedDashboardUrl)) {
                loadedDashboardUrl = url;
                webView.loadUrl(url);
            }
        } else if (snap.state == NodeLifecycleState.SLEEPING_BURST) {
            burstBanner.setText("5G Burst · 0 open sockets · " + snap.statusMessage);
            burstBanner.setVisibility(View.VISIBLE);
            File burstFile = NodeStorageManager.burstDashboardFile(getFilesDir(), snap.activeNetwork);
            if (burstFile.isFile()) {
                statusCard.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
                syncWebViewActiveState();
                String url = "file://" + burstFile.getAbsolutePath() + "?t=" + snap.updatedUnixMs;
                if (!url.equals(loadedDashboardUrl)) {
                    loadedDashboardUrl = url;
                    webView.loadUrl(url);
                }
            } else {
                loadedDashboardUrl = "";
                webView.setVisibility(View.GONE);
                statusCard.setVisibility(View.VISIBLE);
                File dbDir = NodeStorageManager.databaseDir(getFilesDir(), selectedNetwork);
                boolean init = NodeStorageManager.isDatabaseInitialized(dbDir);
                long free = NodeStorageManager.availableBytes(getFilesDir());
                statusCardTitle.setText(selectedNetwork.displayName + " · " + snap.state.label);
                statusCardDetail.setText(
                        "Magic: " + selectedNetwork.networkMagic
                                + "\nPower profile: " + selectedPowerMode.displayName
                                + "\nExpected disk: " + selectedNetwork.approxDiskLabel
                                + "\nFree storage: " + NodeStorageManager.formatBytes(free)
                                + "\nDatabase: " + (init ? "Initialized" : "Mithril bootstrap on first start")
                                + "\nStatus: " + snap.statusMessage);
                statusCardError.setVisibility(View.GONE);
                syncWebViewActiveState();
            }
        } else {
            burstBanner.setVisibility(View.GONE);
            loadedDashboardUrl = "";
            webView.setVisibility(View.GONE);
            statusCard.setVisibility(View.VISIBLE);
            File dbDir = NodeStorageManager.databaseDir(getFilesDir(), selectedNetwork);
            boolean init = NodeStorageManager.isDatabaseInitialized(dbDir);
            long free = NodeStorageManager.availableBytes(getFilesDir());
            statusCardTitle.setText(selectedNetwork.displayName + " · " + snap.state.label);
            statusCardDetail.setText(
                    "Magic: " + selectedNetwork.networkMagic
                            + "\nPower profile: " + selectedPowerMode.displayName
                            + "\nExpected disk: " + selectedNetwork.approxDiskLabel
                            + "\nFree storage: " + NodeStorageManager.formatBytes(free)
                            + "\nDatabase: " + (init ? "Initialized" : "Mithril bootstrap on first start")
                            + "\nStatus: " + snap.statusMessage);
            if (!snap.lastError.isEmpty()) {
                statusCardError.setText(snap.lastError);
                statusCardError.setVisibility(View.VISIBLE);
            } else {
                statusCardError.setVisibility(View.GONE);
            }
            syncWebViewActiveState();
        }
    }

    private void refreshLogsView() {
        if (logsText == null) {
            return;
        }
        String text = nodeService != null ? nodeService.getRecentLogs() : "";
        logsText.setText(text.isEmpty() ? "No log output yet." : text);
        logsScroll.post(new Runnable() {
            @Override
            public void run() {
                logsScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void refreshMaintenanceView() {
        if (freeSpaceText == null) {
            return;
        }
        File filesDir = getFilesDir();
        long free = NodeStorageManager.availableBytes(filesDir);
        freeSpaceText.setText("Internal free storage: " + NodeStorageManager.formatBytes(free));
        for (NodeNetwork net : NodeNetwork.values()) {
            TextView row = storageRows.get(net);
            if (row == null) {
                continue;
            }
            File dbDir = NodeStorageManager.databaseDir(filesDir, net);
            boolean init = NodeStorageManager.isDatabaseInitialized(dbDir);
            long bytes = NodeStorageManager.computeDirectoryBytes(dbDir);
            row.setText(String.format(
                    "%-8s  %-16s  %s",
                    net.displayName,
                    init ? "Initialized" : "Not bootstrapped",
                    NodeStorageManager.formatBytes(bytes)));
        }
        boolean runningSelected = currentSnapshot.state.isActive()
                && currentSnapshot.activeNetwork == selectedNetwork;
        resetDbButton.setEnabled(!runningSelected);
        resetDbButton.setAlpha(runningSelected ? 0.5f : 1f);
        resetDbButton.setText("Reset " + selectedNetwork.displayName + " ChainDB");

        if (validateCheck != null) {
            boolean savedValidate = prefs.getBoolean(AortaNodeService.PREF_VALIDATE_NEXT, false);
            if (validateCheck.isChecked() != savedValidate) {
                validateCheck.setChecked(savedValidate);
            }
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerSummaryText != null) {
            String note = selectedPowerMode.summary;
            if (pm != null && pm.isPowerSaveMode() && selectedPowerMode == PowerMode.BALANCED) {
                note = note + " (Battery Saver active: using Eco)";
            }
            powerSummaryText.setText(note);
        }
        renderPowerModeButtons();
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            batteryButton.setText("Battery optimization already ignored");
        } else if (selectedPowerMode.isBurst || selectedPowerMode == PowerMode.ECO) {
            batteryButton.setText("Exempt from battery optimization (optional for " + selectedPowerMode.displayName + ")");
        } else {
            batteryButton.setText("Exempt from Android battery optimization");
        }
    }

    private void renderPowerModeButtons() {
        for (Map.Entry<PowerMode, Button> entry : powerModeButtons.entrySet()) {
            boolean selected = entry.getKey() == selectedPowerMode;
            Button btn = entry.getValue();
            btn.setBackground(makeCard(
                    selected ? COLOR_ACCENT : COLOR_SURFACE,
                    selected ? COLOR_ACCENT : COLOR_BORDER,
                    dp(6)));
            btn.setTextColor(COLOR_INK);
        }
    }

    private void renderNetworkButtons() {
        for (Map.Entry<NodeNetwork, Button> entry : networkButtons.entrySet()) {
            boolean selected = entry.getKey() == selectedNetwork;
            Button btn = entry.getValue();
            btn.setBackground(makeCard(
                    selected ? COLOR_ACCENT : COLOR_SURFACE,
                    selected ? COLOR_ACCENT : COLOR_BORDER,
                    dp(6)));
            btn.setTextColor(COLOR_INK);
        }
    }

    private void renderTabButtons() {
        for (Map.Entry<Tab, Button> entry : tabButtons.entrySet()) {
            boolean selected = entry.getKey() == activeTab;
            Button btn = entry.getValue();
            btn.setBackground(makeCard(
                    selected ? COLOR_RAISED : COLOR_BG,
                    selected ? COLOR_BORDER_STRONG : COLOR_BORDER,
                    dp(6)));
            btn.setTextColor(selected ? COLOR_INK : COLOR_MUTED);
        }
    }

    private void showActiveTab() {
        dashboardContainer.setVisibility(activeTab == Tab.DASHBOARD ? View.VISIBLE : View.GONE);
        logsContainer.setVisibility(activeTab == Tab.LOGS ? View.VISIBLE : View.GONE);
        maintenanceContainer.setVisibility(activeTab == Tab.MAINTENANCE ? View.VISIBLE : View.GONE);
    }

    private Button makeButton(String label, boolean primary) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setTextColor(COLOR_INK);
        btn.setPadding(dp(12), dp(4), dp(12), dp(4));
        btn.setBackground(makeCard(
                primary ? COLOR_ACCENT : COLOR_SURFACE,
                primary ? COLOR_ACCENT : COLOR_BORDER,
                dp(6)));
        return btn;
    }

    private CheckBox makeCheckBox(String label, boolean checked) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setChecked(checked);
        cb.setTextColor(COLOR_INK);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cb.setPadding(dp(4), dp(8), dp(4), dp(8));
        return cb;
    }

    private GradientDrawable makeCard(int fill, int stroke, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setStroke(dp(1), stroke);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
