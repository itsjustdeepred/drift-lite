package com.eddyizm.tempus.ui.activity;

import static com.eddyizm.tempus.navigation.ManualEdgeToEdgeKt.setUpEdgeToEdge;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.Configuration;
import android.graphics.drawable.Icon;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcel;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;

import com.eddyizm.tempus.BuildConfig;
import com.eddyizm.tempus.R;
import com.eddyizm.tempus.broadcast.receiver.ConnectivityStatusBroadcastReceiver;
import com.eddyizm.tempus.databinding.ActivityMainBinding;
import com.eddyizm.tempus.helper.ThemeHelper;
import com.eddyizm.tempus.navigation.NavigationController;
import com.eddyizm.tempus.navigation.NavigationHelper;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.subsonic.models.SubsonicResponse;
import com.eddyizm.tempus.ui.activity.base.BaseActivity;
import com.eddyizm.tempus.navigation.BottomSheetController;
import com.eddyizm.tempus.navigation.BottomSheetHelper;
import com.eddyizm.tempus.ui.components.DriftPalette;
import com.eddyizm.tempus.ui.dialog.ConnectionAlertDialog;
import com.eddyizm.tempus.ui.dialog.ServerUnreachableDialog;
import com.eddyizm.tempus.ui.fragment.PlayerBottomSheetFragment;
import com.eddyizm.tempus.ui.fragment.SettingsFragment;
import com.eddyizm.tempus.ui.login.LoginActivity;
import com.eddyizm.tempus.util.AssetLinkUtil;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.DownloadUtil;
import com.eddyizm.tempus.util.AlbumArtistBackfill;
import com.eddyizm.tempus.util.DownloadRepair;
import com.eddyizm.tempus.repository.PlaylistRepository;
import com.eddyizm.tempus.util.ConnectionUtil;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.MainViewModel;
import com.eddyizm.tempus.util.FavoriteRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.navigation.NavigationView;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

@UnstableApi
public class MainActivity extends BaseActivity {
    private static final String TAG = "MainActivityLogs";
    private static final String SERVER_UNREACHABLE_DIALOG_TAG = "ServerUnreachableDialog";

    private LiveData<SubsonicResponse> outstandingProbe = null;

    public ActivityMainBinding bind;
    private MainViewModel mainViewModel;

    private FragmentManager fragmentManager;
    private NavHostFragment navHostFragment;
    private BottomNavigationView bottomNavigationView;
    private FrameLayout bottomNavigationViewFrame;
    private DrawerLayout drawerLayout;
    private NavigationView navigationView;
    public NavController navController;
    private NavigationController navigationController;
    private BottomSheetController bottomSheetController;
    public BottomSheetBehavior bottomSheetBehavior;
    private boolean isLandscape = false;
    // Drift (dp): mini player 60 + gap 8; with the floating bar also bar 64 + margin 12. Keep in sync with dimens.xml
    private static final int PEEK_MINI = 68;
    private static final int PEEK_MINI_AND_BAR = 144;
    private AssetLinkUtil.AssetLink pendingAssetLink;

    ConnectivityStatusBroadcastReceiver connectivityStatusBroadcastReceiver;
    private Intent pendingDownloadPlaybackIntent;
    private boolean pendingOpenNowPlaying = false;

    public ActivityMainBinding getBinding() {
        return bind;
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (com.eddyizm.tempus.lan.LanRemoteVolume.dispatch(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    // #688: Deep navigation accumulates fragment + back-stack state in the saved
    // instance Bundle. When the activity is stopped (app sent to background) the
    // platform persists it over a Binder transaction that throws
    // TransactionTooLargeException once it passes the buffer limit (~1MB), crashing
    // the app on background. Cap it: if the saved state is dangerously large, drop the
    // restorable fragment state so backgrounding can never crash — worst case the app
    // reopens at the start destination instead of dying.
    private static final int MAX_SAVED_STATE_BYTES = 400 * 1024;

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);

        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(outState);
            int size = parcel.dataSize();
            if (size > MAX_SAVED_STATE_BYTES) {
                Log.w(TAG, "Saved instance state is " + size + " bytes (limit "
                        + MAX_SAVED_STATE_BYTES + "); clearing it to avoid TransactionTooLargeException on background (#688)");
                outState.clear();
            }
        } finally {
            parcel.recycle();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);

        setUpEdgeToEdge(this);
        fixUpEdgeToEdge();
        super.onCreate(savedInstanceState);
        DriftPalette.setFrom(this);

        bind = ActivityMainBinding.inflate(getLayoutInflater());
        View view = bind.getRoot();
        setContentView(view);

        mainViewModel = new ViewModelProvider(this).get(MainViewModel.class);

        connectivityStatusBroadcastReceiver = new ConnectivityStatusBroadcastReceiver(this);
        connectivityStatusReceiverManager(true);

        isLandscape = (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);

        // Drift: reopened from recents or recreated, Android hands back the intent that opened the app the first time:
        // a voice request or a notification already handled then must not run again
        if (savedInstanceState != null || (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0)
            setIntent(new Intent(this, MainActivity.class));

        init();
        checkConnectionType();
        getOpenSubsonicExtensions();

        DownloadRepair.repairIfNeeded(this);
        AlbumArtistBackfill.backfillIfNeeded();

        maybeSchedulePlaybackIntent(getIntent());
        setupLoginActivity();
    }

    @Override
    protected void onStart() {
        super.onStart();
        DownloadUtil.queueDeferredDownloads();
        pingServer();
        initService();
        consumePendingPlaybackIntent();
        consumePendingNowPlayingIntent();
        com.eddyizm.tempus.helper.DriftDevices.startBackgroundDiscovery(this);
        syncFollowedPlaylists();
    }

    private static final java.util.concurrent.atomic.AtomicBoolean followSyncRunning = new java.util.concurrent.atomic.AtomicBoolean();
    private static long followSyncTriedAt = -1;

    /** Drift: followed and saved playlists are resynced every 12 hours; a failed attempt is repeated after 10 minutes. */
    private void syncFollowedPlaylists() {
        android.content.SharedPreferences prefs = com.eddyizm.tempus.App.getInstance().getPreferences();
        long last = prefs.getLong("drift_follow_sync", 0);
        if (!com.eddyizm.tempus.helper.DriftSpotify.getEnabled() || System.currentTimeMillis() - last < 12 * 3600_000L) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (com.eddyizm.tempus.util.NetworkUtil.isOffline()) return;
        if (followSyncTriedAt >= 0 && now - followSyncTriedAt < 10 * 60_000L) return;
        if (!followSyncRunning.compareAndSet(false, true)) return;
        followSyncTriedAt = now;
        android.content.Context context = getApplicationContext();
        com.eddyizm.tempus.helper.DriftIo.run(() -> {
            try {
                Exception failed = null;
                int n = 0;
                try { n = com.eddyizm.tempus.helper.DriftSpotify.syncSaved(); } catch (Exception e) { failed = e; }
                int d = com.eddyizm.tempus.helper.DriftSpotify.downloadFollowed(context, null);
                com.eddyizm.tempus.flavor.FlavorHooks.afterDailySync(context);
                if (failed != null) throw failed;
                // only now: after a failure the next start tries again
                prefs.edit().putLong("drift_follow_sync", System.currentTimeMillis()).apply();
                android.util.Log.i("DriftFollow", "saved playlists updated: " + n + ", songs to keep offline: " + d);
            } catch (Exception e) {
                android.util.Log.w("DriftFollow", "sync", e);
            } finally {
                followSyncRunning.set(false);
            }
            return kotlin.Unit.INSTANCE;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        com.eddyizm.tempus.flavor.FlavorHooks.onResume(this);
        pingServer();
        toggleNavigationDrawerLockOnOrientationChange();
    }

    @Override
    protected void onStop() {
        outstandingProbe = null;
        com.eddyizm.tempus.helper.DriftDevices.stopBackgroundDiscovery(this);
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        boolean wasOpen = isLocalNetworkRequestOpen();
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // On Android 17 a request the user denied for good is answered with no prompt, after onResume.
        if (wasOpen && !isLocalNetworkRequestOpen() && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) pingServer();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        connectivityStatusReceiverManager(false);
        if (isFinishing()) PlaylistRepository.resetKeptSync();
        if (!isChangingConfigurations()) ConnectionUtil.expirePingDeferral();
        bind = null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        maybeSchedulePlaybackIntent(intent);
        consumePendingPlaybackIntent();
        consumePendingNowPlayingIntent();
        if (navController != null && isUserAuthenticated())
            com.eddyizm.tempus.flavor.FlavorHooks.openFromNotification(this, intent);
    }

    public void init() {

        initBottomSheet();
        initNavigation();
        initBackPressedDispatcher();

        // Drift Lite: online only, no server and no login
        if (com.eddyizm.tempus.flavor.FlavorHooks.startWithoutLogin(this)) {
            goFromLogin();
        } else if (Preferences.getPassword() != null || (Preferences.getToken() != null && Preferences.getSalt() != null)) {
            goFromLogin();
        } else {
            goToLogin();
        }

        toggleNavigationDrawerLockOnOrientationChange();

    }

    private void initNavigation() {
        // We link the nav_graph.xml with our navigationController
        NavHostFragment navHostFragment = (NavHostFragment) this
                .getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);
        navController = Objects.requireNonNull(navHostFragment).getNavController();
        /*
        navController is currently global since some legacy code still invokes it directly
        the MainActivity methods that use it must be converted to NavigationHelper methods
        */

        // Helper
        NavigationHelper navigationHelper =
                new NavigationHelper(
                        findViewById(R.id.bottom_navigation),
                        findViewById(R.id.bottom_navigation_frame),
                        findViewById(R.id.drawer_layout),
                        findViewById(R.id.nav_view),
                        navHostFragment,
                        navController
                );

        // Controller
        navigationController = new NavigationController(navigationHelper);
        navigationController.syncWithBottomSheetBehavior(bottomSheetBehavior, navController);
        driftCenterHome();
    }

    // Drift: floating glass bar with four tabs; the selected one takes the accent color picked in Appearance
    private void driftCenterHome() {
        com.google.android.material.bottomnavigation.BottomNavigationView nav = bind.bottomNavigation;
        android.content.res.ColorStateList tabs = new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{com.eddyizm.tempus.helper.DriftAccent.textColor(), androidx.core.content.ContextCompat.getColor(this, R.color.drift_text_lo)});
        nav.setItemIconTintList(tabs);
        nav.setItemTextColor(tabs);
        com.eddyizm.tempus.ui.glass.GlassDrawable glass = com.eddyizm.tempus.ui.glass.GlassDrawable.attach(nav, 32f);
        glass.setGlassTint(androidx.core.content.ContextCompat.getColor(this, R.color.drift_glass_tint));
        glass.setSolid(androidx.core.content.ContextCompat.getColor(this, R.color.drift_glass_solid));
        glass.setStroke(androidx.core.content.ContextCompat.getColor(this, R.color.drift_glass_edge));
        // The bar floats: the system bar inset goes into its bottom margin, not into its height
        int margin = getResources().getDimensionPixelSize(R.dimen.drift_bar_margin);
        ViewCompat.setOnApplyWindowInsetsListener(nav, (v, insets) -> {
            int bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) v.getLayoutParams();
            if (lp.bottomMargin != margin + bottom) {
                lp.bottomMargin = margin + bottom;
                v.setLayoutParams(lp);
            }
            v.setPadding(v.getPaddingLeft(), 0, v.getPaddingRight(), 0);
            return insets;
        });
        ViewCompat.requestApplyInsets(nav);
    }

    public NavigationController getNavigationController() {
        return navigationController;
    }

    private void initBottomSheet() {
        FragmentManager fragmentManager = getSupportFragmentManager();
        View bottomSheetView = findViewById(R.id.player_bottom_sheet);
        bottomSheetBehavior = BottomSheetBehavior.from(bottomSheetView);
        /*
        bottomSheetBehavior is currently global since some legacy code still invokes it directly
        the MainActivity methods that use it must be converted to BottomSheetHelper methods
        */

        // Helper
        BottomSheetHelper bottomSheetHelper =
                new BottomSheetHelper(
                        bottomSheetBehavior,
                        bottomSheetView,
                        fragmentManager
                );

        // Controller
        bottomSheetController = new BottomSheetController(bottomSheetHelper);
        bottomSheetController.addCallback(bottomSheetCallback);
        bottomSheetController.replaceFragment(R.id.player_bottom_sheet);
        bottomSheetController.checkAfterStateChanged(mainViewModel);
    }

    public void initBackPressedDispatcher() {
        OnBackPressedCallback callback = new OnBackPressedCallback(bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            @Override
            public void handleOnBackPressed() {
                collapseBottomSheetDelayed();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, callback);
        bottomSheetBehavior.addBottomSheetCallback(new BottomSheetBehavior.BottomSheetCallback() {
            @Override
            public void onStateChanged(@NonNull View bottomSheet, int newState) {
                callback.setEnabled(newState == BottomSheetBehavior.STATE_EXPANDED);
            }
            @Override
            public void onSlide(@NonNull View bottomSheet, float slideOffset) { }
        });
    }

    public BottomSheetController getBottomSheetController() {
        return bottomSheetController;
    }

    public void setBottomSheetInPeek(Boolean isVisible) {
        bottomSheetController.setStateInPeek(isVisible);
    }

    public void setBottomSheetVisibility(boolean visibility) {
        bottomSheetController.setVisibility(visibility);
    }

    @Nullable
    public View getSnackbarAnchor() {
        int state = bottomSheetBehavior.getState();
        if (bind.playerBottomSheet.getVisibility() == View.VISIBLE && state == BottomSheetBehavior.STATE_COLLAPSED) {
            return bind.playerBottomSheet;
        }
        if (state != BottomSheetBehavior.STATE_EXPANDED && bind.bottomNavigation.getVisibility() == View.VISIBLE) {
            return bind.bottomNavigation;
        }
        return null;
    }

    public void collapseBottomSheetDelayed() {
        bottomSheetController.collapseDelayed();
    }

    public void expandBottomSheet() {
        if (isFinishing() || isDestroyed()) return;
        if (bottomSheetController != null) {
            bottomSheetController.expand();
        }
    }

    public boolean isBottomSheetExpanded() {
        return bottomSheetController != null && bottomSheetController.isExpanded();
    }

    public void setBottomSheetDraggableState(Boolean isDraggable) {
        bottomSheetController.setDraggable(isDraggable);
    }

    private final BottomSheetBehavior.BottomSheetCallback bottomSheetCallback =
            new BottomSheetBehavior.BottomSheetCallback() {
                int navigationHeight;

                @Override
                public void onStateChanged(@NonNull View view, int state) {
                    PlayerBottomSheetFragment playerBottomSheetFragment = (PlayerBottomSheetFragment) getSupportFragmentManager().findFragmentByTag("PlayerBottomSheet");

                    switch (state) {
                        case BottomSheetBehavior.STATE_HIDDEN:
                            resetMusicSession(); // I can't put the callback inside BottomSheetHelper because of this line
                            break;
                        case BottomSheetBehavior.STATE_COLLAPSED:
                            animateBottomSheet(0.0f);
                            animateBottomNavigation(0.0f, navigationHeight);
                            if (playerBottomSheetFragment != null)
                                playerBottomSheetFragment.goBackToFirstPage();
                            break;
                        case BottomSheetBehavior.STATE_EXPANDED:
                            animateBottomSheet(1.0f);
                            animateBottomNavigation(1.0f, navigationHeight);
                            break;
                        case BottomSheetBehavior.STATE_SETTLING:
                        case BottomSheetBehavior.STATE_DRAGGING:
                        case BottomSheetBehavior.STATE_HALF_EXPANDED:
                            break;
                    }
                }

                @Override
                public void onSlide(@NonNull View view, float slideOffset) {
                    animateBottomSheet(slideOffset);
                    animateBottomNavigation(slideOffset, navigationHeight);
                }
            };

    private void animateBottomSheet(float slideOffset) {
        bottomSheetController.animate(slideOffset);
    }

    private void animateBottomNavigation(float slideOffset, int navigationHeight) {
        if (slideOffset < 0) return;

        if (navigationHeight == 0) {
            // the bar floats above the screen edge: slide it out by its height plus the margin under it
            android.view.ViewGroup.MarginLayoutParams lp = (android.view.ViewGroup.MarginLayoutParams) bind.bottomNavigation.getLayoutParams();
            navigationHeight = bind.bottomNavigation.getHeight() + lp.bottomMargin;
        }

        float slideY = navigationHeight - navigationHeight * (1 - slideOffset);

        bind.bottomNavigation.setTranslationY(slideY);
    }

    public void setBottomNavigationBarVisibility(boolean visibility) {
        navigationController.setNavbarVisibility(visibility);
        // the fade belongs to the floating bar (absent in the landscape layout)
        View fade = findViewById(R.id.bottom_fade);
        if (fade != null) fade.setVisibility(visibility ? View.VISIBLE : View.GONE);
    }

    public void toggleBottomNavigationBarVisibilityOnOrientationChange() {
        float displayDensity = getResources().getDisplayMetrics().density;
        // Ignore orientation change, bottom navbar always hidden
        if (Preferences.getHideBottomNavbarOnPortrait()) {
            navigationController.setNavbarVisibility(false);
            bottomSheetController.setPeekHeight(PEEK_MINI, displayDensity);
            navigationController.setSystemBarsVisibility(this, !isLandscape);
            return;
        }

        // Drift: the floating bar stays in landscape too (tablets): without it there was no way to change tab
        if (true) {
            // Show app navbar + show system bars
            bottomSheetController.setPeekHeight(PEEK_MINI_AND_BAR, displayDensity);
            navigationController.setNavbarVisibility(true);
            navigationController.setSystemBarsVisibility(this, true);
        } else {
            // Hide app navbar + hide system bars
            bottomSheetController.setPeekHeight(PEEK_MINI, displayDensity);
            navigationController.setNavbarVisibility(false);
            navigationController.setSystemBarsVisibility(this, false);
        }
    }

    public void setNavigationDrawerLock(boolean locked) {
        navigationController.setDrawerLock(locked);
    }

    public boolean isNavigationDrawerLocked() {
        return navigationController.isNavigationDrawerLocked();
    }

    public void toggleNavigationDrawerLockOnOrientationChange() {
        navigationController.toggleDrawerLockOnOrientation(this);
    }

    public void setSystemBarsVisibility(boolean visibility) {
        navigationController.setSystemBarsVisibility(this, visibility);
    }

    /*
    There are only 4 init functions that must exist up to here
    1. init()
    2. initNavigation()
    3. initBottomSheet()
    4. bottomSheetCallback = new BottomSheetBehavior.BottomSheetCallback() { ... }
     */

    private void initService() {
        MediaManager.check(getMediaBrowserListenableFuture());

        getMediaBrowserListenableFuture().addListener(() -> {
            try {
                getMediaBrowserListenableFuture().get().addListener(new Player.Listener() {
                    @Override
                    public void onIsPlayingChanged(boolean isPlaying) {
                        // music actually started: the moment the battery exemption starts to matter
                        if (isPlaying && !isFinishing() && !isDestroyed() && !getSupportFragmentManager().isStateSaved()) checkBatteryOptimization();
                        if (isPlaying && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
                            setBottomSheetInPeek(true);
                        }
                    }
                });
                // If a session is already active on (re)connect — e.g. radio still playing after
                // the app was swiped away — peek the bar. Radio isn't persisted to the queue DB,
                // so the queue-count check (isQueueLoaded) misses it on reopen. onIsPlayingChanged
                // also won't fire here since playback didn't change state.
                if (getMediaBrowserListenableFuture().get().getCurrentMediaItem() != null
                        && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
                    setBottomSheetInPeek(true);
                }
            } catch (ExecutionException | InterruptedException e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void goToLogin() {
        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_HIDDEN);
        setBottomNavigationBarVisibility(false);
        setBottomSheetVisibility(false);

        NavController nc = navigationController.getNavController();
        int id = nc.getCurrentDestination().getId();

        int action = com.eddyizm.tempus.flavor.FlavorHooks.loginActionFrom(id);
        if (action != 0) nc.navigate(action);
    }

    private void goToHome() {
        setBottomNavigationBarVisibility(true);

        NavController nc = navigationController.getNavController();
        int id = nc.getCurrentDestination().getId();

        int action = com.eddyizm.tempus.flavor.FlavorHooks.homeActionFrom(id);
        if (action != 0) nc.navigate(action);
    }

    // Drift: screen to reopen after a theme change recreates the activity (previous + current destination with their arguments)
    private static int[] recreateDestinations = null;
    private static Bundle[] recreateArgs = null;

    public void rememberScreenForRecreate() {
        if (navController == null) return;
        androidx.navigation.NavBackStackEntry cur = navController.getCurrentBackStackEntry();
        androidx.navigation.NavBackStackEntry prev = navController.getPreviousBackStackEntry();
        if (cur == null || cur.getDestination().getId() == R.id.homeFragment) return;
        if (prev != null && prev.getDestination().getId() != R.id.homeFragment && prev.getDestination() instanceof androidx.navigation.fragment.FragmentNavigator.Destination) {
            recreateDestinations = new int[]{prev.getDestination().getId(), cur.getDestination().getId()};
            recreateArgs = new Bundle[]{prev.getArguments(), cur.getArguments()};
        } else {
            recreateDestinations = new int[]{cur.getDestination().getId()};
            recreateArgs = new Bundle[]{cur.getArguments()};
        }
    }

    private void reopenRememberedScreen() {
        int[] ids = recreateDestinations;
        Bundle[] args = recreateArgs;
        recreateDestinations = null;
        recreateArgs = null;
        if (ids == null || navController == null) return;
        // the restored back stack already has the screens, unless the saved state was dropped (then this is home)
        androidx.navigation.NavDestination current = navController.getCurrentDestination();
        if (current == null || current.getId() != R.id.homeFragment) return;
        for (int i = 0; i < ids.length; i++) {
            try { navController.navigate(ids[i], args[i]); } catch (RuntimeException e) { break; }
        }
    }

    public void goFromLogin() {
        setBottomSheetInPeek(mainViewModel.isQueueLoaded());
        // right after the first sign-in too, not only at startup: synced lyrics and the other OpenSubsonic features
        // depend on the server's OpenSubsonic flag (ping) and on its list of extensions
        pingServer();
        getOpenSubsonicExtensions();
        if (!com.eddyizm.tempus.BuildConfig.LITE) new PlaylistRepository().syncKeptPlaylists(getApplicationContext());
        goToHome();
        if (recreateDestinations != null) bind.getRoot().post(this::reopenRememberedScreen);
        consumePendingAssetLink();
        consumePendingNowPlayingIntent();
        // Cold start from a new-release notification: after home, so back returns there
        bind.getRoot().post(() -> com.eddyizm.tempus.flavor.FlavorHooks.openFromNotification(this, getIntent()));
    }

    public void openAssetLink(@NonNull AssetLinkUtil.AssetLink assetLink) {
        openAssetLink(assetLink, true);
    }

    public void openAssetLink(@NonNull AssetLinkUtil.AssetLink assetLink, boolean collapsePlayer) {
        if (!isUserAuthenticated()) {
            pendingAssetLink = assetLink;
            return;
        }
        if (collapsePlayer) {
            setBottomSheetInPeek(true);
        }
        if (navigationController != null) {
            com.eddyizm.tempus.flavor.FlavorHooks.openAssetLink(this, assetLink);
        }
    }

    public void quit() {
        com.eddyizm.tempus.lan.LanRemoteSession.disconnect();
        stopService(new Intent(this, com.eddyizm.tempus.lan.LanReceiverService.class));
        resetUserSession();
        resetMusicSession();
        resetViewModel();
        goToLogin();
    }

    private void resetUserSession() {
        FavoriteRegistry.clear();

        PlaylistRepository.resetKeptSync();
        Preferences.setServerId(null);
        Preferences.setSalt(null);
        Preferences.setToken(null);
        Preferences.setPassword(null);
        Preferences.setServer(null);
        Preferences.setLocalAddress(null);
        Preferences.setUser(null);
        Preferences.setClientCert(null);
        Preferences.setCustomHeaders(null);

        // TODO Enter all settings to be reset
        Preferences.setOpenSubsonic(false);
        Preferences.setPlaybackSpeed(1.0f);
        Preferences.setSkipSilenceMode(false);
        Preferences.setDataSavingMode(false);
        Preferences.setStarredSyncEnabled(false);
        Preferences.setStarredAlbumsSyncEnabled(false);
    }

    private void resetMusicSession() {
        com.eddyizm.tempus.lan.LanRemoteSession.disconnect();
        MediaManager.reset(getMediaBrowserListenableFuture());
    }

    private void hideMusicSession() {
        MediaManager.hide(getMediaBrowserListenableFuture());
    }

    private void resetViewModel() {
        this.getViewModelStore().clear();
    }

    // CONNECTION
    private void connectivityStatusReceiverManager(boolean isActive) {
        if (isActive) {
            IntentFilter filter = new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION);
            registerReceiver(connectivityStatusBroadcastReceiver, filter);
        } else {
            unregisterReceiver(connectivityStatusBroadcastReceiver);
        }
    }

    private void pingServer() {
        if (Preferences.getToken() == null && Preferences.getPassword() == null) return;
        if (isLocalNetworkRequestOpen()) {
            ConnectionUtil.deferPing();
            return;
        }

        ConnectionUtil.markPingIssued();
        ConnectionUtil.endPingDeferral();

        if (Preferences.isInUseServerAddressLocal()) {
            mainViewModel.ping().observe(this, subsonicResponse -> {
                if (subsonicResponse == null) {
                    ConnectionUtil.markPingAnswered();
                    if (!Preferences.isInUseServerAddressLocal()) return;

                    // Switching only helps when remote and local are different addresses. When
                    // they're equal (issue #242) the switch is a no-op, so we'd
                    // re-enter this branch forever (ping/refresh/resetView loop). Treat that case
                    // like an unreachable server instead of looping.
                    String server = Preferences.getServer();
                    if (server != null && !server.equals(Preferences.getLocalAddress())) {
                        Preferences.setServerSwitchableTimer();
                        ConnectionUtil.useServerAddress(server);
                        pingServer();
                        resetView();
                    } else if (Preferences.showServerUnreachableDialog()) {
                        showServerUnreachableDialog();
                    }
                } else {
                    ConnectionUtil.markPingAnswered();
                    Preferences.setOpenSubsonic(subsonicResponse.getOpenSubsonic() != null && subsonicResponse.getOpenSubsonic());
                }
            });
        } else {
            if (outstandingProbe != null) {
                ConnectionUtil.markPingAnswered();
            } else if (Preferences.isServerSwitchable()) {
                probeLocalAddress();
            } else {
                mainViewModel.ping().observe(this, subsonicResponse -> {
                    ConnectionUtil.markPingAnswered();
                    if (subsonicResponse == null) {
                        if (Preferences.isInUseServerAddressLocal() || outstandingProbe != null) return;

                        if (Preferences.showServerUnreachableDialog()) {
                            showServerUnreachableDialog();
                        }
                    } else {
                        Preferences.setOpenSubsonic(subsonicResponse.getOpenSubsonic() != null && subsonicResponse.getOpenSubsonic());
                    }
                });
            }
        }
    }

    private void showServerUnreachableDialog() {
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.findFragmentByTag(SERVER_UNREACHABLE_DIALOG_TAG) != null) return;

        new ServerUnreachableDialog().showNow(fragmentManager, SERVER_UNREACHABLE_DIALOG_TAG);
    }

    private void probeLocalAddress() {
        String probedAddress = Preferences.getLocalAddress();
        LiveData<SubsonicResponse> probe = mainViewModel.pingLocalAddress();
        outstandingProbe = probe;

        probe.observe(this, subsonicResponse -> {
            boolean isCurrentProbe = probe == outstandingProbe;
            if (isCurrentProbe) outstandingProbe = null;

            if (!isCurrentProbe
                    || subsonicResponse == null
                    || !probedAddress.equals(Preferences.getLocalAddress())) {
                ConnectionUtil.markPingAnswered();

                if (isCurrentProbe && subsonicResponse == null) {
                    Preferences.setServerSwitchableTimer();
                    pingServer();
                }
                return;
            }

            ConnectionUtil.useServerAddress(probedAddress);

            ConnectionUtil.markPingAnswered();

            resetView();
        });
    }

    private void resetView() {
        resetViewModel();

        NavController nc = navigationController.getNavController();
        int id = nc.getCurrentDestination().getId();
        
        // pages such as an album or a playlist need the arguments they were opened with
        androidx.navigation.NavBackStackEntry entry = nc.getCurrentBackStackEntry();
        Bundle args = entry != null ? entry.getArguments() : null;
        nc.popBackStack(id, true);
        nc.navigate(id, args);
    }

    private void getOpenSubsonicExtensions() {
        if (Preferences.getToken() != null || Preferences.getPassword() != null) {
            mainViewModel.getOpenSubsonicExtensions().observe(this, openSubsonicExtensions -> {
                if (openSubsonicExtensions != null) {
                    Preferences.setOpenSubsonicExtensions(openSubsonicExtensions);
                }
            });
        }
    }


    private void checkConnectionType() {
        if (Preferences.isWifiOnly()) {
            ConnectivityManager connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo networkInfo = connectivityManager.getActiveNetworkInfo();

            if (networkInfo != null && networkInfo.getType() != ConnectivityManager.TYPE_WIFI) {
                ConnectionAlertDialog dialog = new ConnectionAlertDialog();
                dialog.show(getSupportFragmentManager(), null);
            }
        }
    }

    private void maybeSchedulePlaybackIntent(Intent intent) {
        if (intent == null) return;
        if (android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH.equals(intent.getAction())) {
            String query = intent.getStringExtra(android.app.SearchManager.QUERY);
            intent.setAction(null);
            playVoiceQuery(query == null ? "" : query);
        }
        if (Constants.ACTION_OPEN_NOW_PLAYING.equals(intent.getAction())) {
            pendingOpenNowPlaying = true;
            intent.setAction(null);
        }
        if (Constants.ACTION_PLAY_EXTERNAL_DOWNLOAD.equals(intent.getAction())
                || intent.hasExtra(Constants.EXTRA_DOWNLOAD_URI)) {
            pendingDownloadPlaybackIntent = new Intent(intent);
        }
        handleAssetLinkIntent(intent);
    }

    /**
     * Drift: passes the voice request to the service as an item without id with searchQuery,
     * the same path Android Auto uses (MediaLibraryServiceCallback.resolveVoiceQuery).
     */
    private void playVoiceQuery(String query) {
        // voice search from the phone: Drift only
        if (com.eddyizm.tempus.BuildConfig.LITE) return;
        com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController> future =
                new androidx.media3.session.MediaController.Builder(this,
                        new androidx.media3.session.SessionToken(this,
                                new android.content.ComponentName(this, com.eddyizm.tempus.service.MediaService.class)))
                        .buildAsync();
        future.addListener(() -> {
            try {
                androidx.media3.session.MediaController controller = future.get();
                androidx.media3.common.MediaItem item = new androidx.media3.common.MediaItem.Builder()
                        .setMediaId("")
                        .setRequestMetadata(new androidx.media3.common.MediaItem.RequestMetadata.Builder()
                                .setSearchQuery(query).build())
                        .build();
                controller.setMediaItem(item);
                controller.prepare();
                controller.play();
                setBottomSheetInPeek(true);
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(() -> androidx.media3.session.MediaController.releaseFuture(future), 15000);
            } catch (Exception e) {
                android.util.Log.w("Drift", "voice query failed", e);
                androidx.media3.session.MediaController.releaseFuture(future);
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(this));
    }

    private void consumePendingPlaybackIntent() {
        if (pendingDownloadPlaybackIntent == null) return;
        Intent intent = pendingDownloadPlaybackIntent;
        pendingDownloadPlaybackIntent = null;
        playDownloadedMedia(intent);
    }

    private void consumePendingNowPlayingIntent() {
        if (!pendingOpenNowPlaying) return;
        if (!isUserAuthenticated()) return;
        pendingOpenNowPlaying = false;
        if (navController != null && navController.getCurrentDestination() != null
                && navController.getCurrentDestination().getId() == R.id.settingsFragment) {
            navController.popBackStack(R.id.settingsFragment, true);
        }
        expandNowPlaying();
    }

    private void expandNowPlaying() {
        View bottomSheetView = findViewById(R.id.player_bottom_sheet);
        if (bottomSheetView != null && !bottomSheetView.isLaidOut()) {
            // On cold start, wait for CoordinatorLayout to complete its initial layout pass
            bottomSheetView.post(this::expandBottomSheet);
        } else {
            expandBottomSheet();
        }
    }

    private void handleAssetLinkIntent(Intent intent) {
        AssetLinkUtil.AssetLink assetLink = AssetLinkUtil.parse(intent);
        if (assetLink == null) {
            return;
        }
        if (!isUserAuthenticated()) {
            pendingAssetLink = assetLink;
            intent.setData(null);
            return;
        }
        if (navigationController != null) {
            com.eddyizm.tempus.flavor.FlavorHooks.openAssetLink(this, assetLink);
        }
        intent.setData(null);
    }

    private boolean isUserAuthenticated() {
        return Preferences.getPassword() != null
                || (Preferences.getToken() != null && Preferences.getSalt() != null);
    }

    private void consumePendingAssetLink() {
        if (pendingAssetLink == null || navigationController == null) {
            return;
        }
        com.eddyizm.tempus.flavor.FlavorHooks.openAssetLink(this, pendingAssetLink);
        pendingAssetLink = null;
    }

    private void playDownloadedMedia(Intent intent) {
        String uriString = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_URI);
        if (TextUtils.isEmpty(uriString)) {
            return;
        }

        Uri uri = Uri.parse(uriString);
        String mediaId = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_MEDIA_ID);
        if (TextUtils.isEmpty(mediaId)) {
            mediaId = uri.toString();
        }

        String title = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_TITLE);
        String artist = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_ARTIST);
        String album = intent.getStringExtra(Constants.EXTRA_DOWNLOAD_ALBUM);
        int duration = intent.getIntExtra(Constants.EXTRA_DOWNLOAD_DURATION, 0);

        Bundle extras = new Bundle();
        extras.putString("id", mediaId);
        extras.putString("title", title);
        extras.putString("artist", artist);
        extras.putString("album", album);
        extras.putString("uri", uri.toString());
        extras.putString("type", Constants.MEDIA_TYPE_MUSIC);
        extras.putInt("duration", duration);

        MediaMetadata.Builder metadataBuilder = new MediaMetadata.Builder()
                .setExtras(extras)
                .setIsBrowsable(false)
                .setIsPlayable(true);

        if (!TextUtils.isEmpty(title)) metadataBuilder.setTitle(title);
        if (!TextUtils.isEmpty(artist)) metadataBuilder.setArtist(artist);
        if (!TextUtils.isEmpty(album)) metadataBuilder.setAlbumTitle(album);

        MediaItem mediaItem = new MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadataBuilder.build())
                .setUri(uri)
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .setRequestMetadata(new MediaItem.RequestMetadata.Builder()
                        .setMediaUri(uri)
                        .setExtras(extras)
                        .build())
                .build();

        MediaManager.playDownloadedMediaItem(getMediaBrowserListenableFuture(), mediaItem);
    }

    private void fixUpEdgeToEdge() {
        View rootView = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(rootView, (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets displayCutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());

            int topPadding = Math.max(systemBars.top, displayCutout.top);

            // the strip behind the system navigation buttons follows their height (absent in the landscape layout)
            View navScrim = findViewById(R.id.system_nav_scrim);
            if (navScrim != null && navScrim.getLayoutParams().height != systemBars.bottom) {
                navScrim.getLayoutParams().height = systemBars.bottom;
                navScrim.requestLayout();
            }

            rootView.setPadding(
                    systemBars.left,
                    topPadding,
                    systemBars.right,
                    0
            );

            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(systemBars.left, 0, systemBars.right, systemBars.bottom))
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.NONE)
                    .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(displayCutout.left, 0, displayCutout.right, displayCutout.bottom))
                    .build();
        });
    }

    private void setupLoginActivity() {
        String triggerArg = getIntent().getStringExtra("LOGIN_ACTIVITY_INTENT");
        if ("open_legacy_login_fragment".equals(triggerArg)) {
            goToLogin();
        } else if ("open_legacy_settings_fragment".equals(triggerArg)) {
            goToHome();
        }

        new Thread(() -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
                ShortcutManager shortcutManager = getSystemService(ShortcutManager.class);
                // Drift Lite has no server to sign in to: no "Login" shortcut (and drop the one older versions added)
                if (com.eddyizm.tempus.BuildConfig.LITE) {
                    if (shortcutManager != null) shortcutManager.removeAllDynamicShortcuts();
                    return;
                }

                Intent intent = new Intent(this, LoginActivity.class);
                intent.setAction(Intent.ACTION_VIEW);

                ShortcutInfo shortcut = new ShortcutInfo.Builder(this, "login_activity_shortcut")
                        .setShortLabel(getString(R.string.la_shortcut_label))
                        .setLongLabel(getString(R.string.la_shortcut_label))
                        .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                        .setIntents(new Intent[]{intent})
                        .build();

                if (shortcutManager != null) {
                    shortcutManager.setDynamicShortcuts(Collections.singletonList(shortcut));
                }
            }
        }).start();
    }
}
