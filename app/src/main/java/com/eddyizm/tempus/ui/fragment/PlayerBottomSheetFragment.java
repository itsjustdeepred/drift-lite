package com.eddyizm.tempus.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.eddyizm.tempus.R;
import com.eddyizm.tempus.databinding.FragmentPlayerBottomSheetBinding;
import com.eddyizm.tempus.glide.CustomGlideRequest;
import com.eddyizm.tempus.service.MediaManager;
import com.eddyizm.tempus.service.MediaService;
import com.eddyizm.tempus.subsonic.models.PlayQueue;
import com.eddyizm.tempus.ui.activity.MainActivity;
import com.eddyizm.tempus.ui.queue.PlayerQueueBridge;
import com.eddyizm.tempus.viewmodel.PlaybackViewModel;
import com.bumptech.glide.Glide;
import com.eddyizm.tempus.util.Constants;
import com.eddyizm.tempus.util.MappingUtil;
import com.eddyizm.tempus.util.MusicUtil;
import com.eddyizm.tempus.util.RadioCoverArtDownloader;
import com.eddyizm.tempus.util.Preferences;
import com.eddyizm.tempus.viewmodel.PlayerBottomSheetViewModel;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Objects;
import java.util.stream.IntStream;

@OptIn(markerClass = UnstableApi.class)
public class PlayerBottomSheetFragment extends Fragment {
    // Drift: the player keeps its dark look also when the app is in the light theme
    @androidx.annotation.NonNull
    @Override
    public android.view.LayoutInflater onGetLayoutInflater(@androidx.annotation.Nullable android.os.Bundle savedInstanceState) {
        return com.eddyizm.tempus.ui.components.DriftPalette.playerInflater(super.onGetLayoutInflater(savedInstanceState));
    }

    private kotlin.jvm.functions.Function1<Integer, kotlin.Unit> coverColorListener;
    private boolean remoteVisible = false;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener lanSwitchListener = (prefs, key) -> {
        if (Preferences.LAN_REMOTE_ENABLED.equals(key)) renderRemote(com.eddyizm.tempus.lan.LanRemoteSession.current());
    };
    private String remoteCover = null;
    private String remoteMediaSignature = null;
    private FragmentPlayerBottomSheetBinding bind;
    private com.eddyizm.tempus.ui.glass.CoverFlight coverFlight;

    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private PlaybackViewModel playbackViewModel;
    private PlayerQueueBridge playerQueueBridge;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private Handler progressBarHandler;
    private Runnable progressBarRunnable;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        bind = FragmentPlayerBottomSheetBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        customizeBottomSheetAction();
        coverFlight = new com.eddyizm.tempus.ui.glass.CoverFlight((ViewGroup) bind.getRoot());
        initPlayerController();
        initQueueBridge(playbackViewModel);
        setHeaderBookmarksButton();
        bind.playerHeaderLayout.playerHeaderDevicesButton.setOnClickListener(v -> com.eddyizm.tempus.helper.DriftDevices.show(requireActivity()));
        tintHeader();
        // Drift: mini player and player background tinted with the cover color
        coverColorListener = color -> {
            if (bind == null) return kotlin.Unit.INSTANCE;
            com.eddyizm.tempus.helper.DriftColors.paintCard(bind.playerHeaderLayout.playerHeaderCard, color);
            com.eddyizm.tempus.helper.DriftColors.paintPlayer(bind.playerBodyLayout.playerBodyRoot, color);
            com.eddyizm.tempus.helper.DriftColors.paintBackdrop(bind.playerBodyLayout.playerBackdrop);
            return kotlin.Unit.INSTANCE;
        };
        com.eddyizm.tempus.helper.DriftColors.addListener(coverColorListener);
        com.eddyizm.tempus.lan.LanRemoteSession.state().observe(getViewLifecycleOwner(), this::renderRemote);
        // Settings is a fragment in this activity, so a flipped switch is heard here rather than on resume.
        com.eddyizm.tempus.App.getInstance().getPreferences().registerOnSharedPreferenceChangeListener(lanSwitchListener);

        if (getActivity() instanceof MainActivity) {
            MainActivity activity = (MainActivity) getActivity();
            if (activity.isBottomSheetExpanded()) {
                bind.playerHeaderLayout.getRoot().setAlpha(0f);
                bind.playerHeaderLayout.getRoot().setVisibility(View.GONE);
            } else {
                // collapsed: the full player stays out of the way until the sheet is dragged (BottomSheetHelper.animate)
                bind.playerBodyLayout.getRoot().setAlpha(0f);
                bind.playerBodyLayout.getRoot().setVisibility(View.INVISIBLE);
            }
        }

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
        bindMediaController();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        com.eddyizm.tempus.helper.DriftColors.removeListener(coverColorListener);
        if (playerQueueBridge != null && playerQueueBridge.isQueueOpen()) {
            playerQueueBridge.closeQueue();
        }
        playerQueueBridge = null;
        // #777: cancel the self-reposting progress updater. Otherwise its pending
        // Handler message keeps this destroyed fragment alive — and, via the
        // MediaBrowser the runnable captures, the whole MainActivity and its
        // cover-art bitmaps — leaking ~3MB per Activity recreation until OOM.
        if (progressBarHandler != null) {
            progressBarHandler.removeCallbacks(progressBarRunnable);
        }
        com.eddyizm.tempus.App.getInstance().getPreferences().unregisterOnSharedPreferenceChangeListener(lanSwitchListener);
        remoteVisible = false;
        remoteCover = null;
        remoteMediaSignature = null;
        bind = null;
    }

    /** Clean look: the mini player follows the light or dark theme, while the full player stays dark. */
    private void tintHeader() {
        if (!com.eddyizm.tempus.ui.components.DriftPalette.clean) return;
        boolean dark = com.eddyizm.tempus.ui.components.DriftPalette.getDark();
        int hi = dark ? 0xFFFFFFFF : 0xFF000000;
        android.content.res.ColorStateList icons = android.content.res.ColorStateList.valueOf(hi);
        com.eddyizm.tempus.databinding.PlayerHeaderBottomSheetBinding h = bind.playerHeaderLayout;
        h.playerHeaderMediaTitleLabel.setTextColor(hi);
        h.playerHeaderMediaArtistLabel.setTextColor(dark ? 0xFF9A9AA1 : 0xFF6A6A70);
        for (View v : new View[]{h.playerHeaderButton, h.playerHeaderNextMediaButton, h.playerHeaderPreviousMediaButton,
                h.playerHeaderRewindMediaButton, h.playerHeaderFastForwardMediaButton, h.playerHeaderBookmarkMediaButton})
            v.setBackgroundTintList(icons);
        h.playerHeaderDevicesButton.setImageTintList(icons);
        h.playerHeaderRemoteButton.setImageTintList(icons);
        h.playerHeaderSeekBar.setProgressTintList(android.content.res.ColorStateList.valueOf(com.eddyizm.tempus.helper.DriftAccent.textColor()));
        h.playerHeaderSeekBar.setProgressBackgroundTintList(icons);
    }

    private void customizeBottomSheetAction() {
        bind.playerHeaderLayout.playerHeaderRemoteButton.setOnClickListener(v -> com.eddyizm.tempus.lan.LanDevicePicker.toggle(requireActivity()));
        bind.playerHeaderLayout.getRoot().setOnClickListener(view -> ((MainActivity) requireActivity()).expandBottomSheet());
        // Drift: swipe the song sideways to skip, as in the big streaming apps
        com.eddyizm.tempus.ui.glass.MiniPlayerSwipe.attach(bind.playerHeaderLayout.getRoot(),
                java.util.Arrays.asList(bind.playerHeaderLayout.playerHeaderMediaCoverImage,
                        bind.playerHeaderLayout.playerHeaderMediaTitleLabel, bind.playerHeaderLayout.playerHeaderMediaArtistLabel),
                () -> skip(true), () -> skip(false));
    }

    private void skip(boolean next) {
        if (bind == null) return;
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) { com.eddyizm.tempus.lan.LanRemoteSession.command(next ? "next" : "previous"); return; }
        // the swipe and the mini player button always change song (the previous button restarts the song after its first seconds)
        if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
            try {
                MediaBrowser browser = mediaBrowserListenableFuture.get();
                if (next && browser.hasNextMediaItem()) browser.seekToNextMediaItem();
                else if (!next && browser.hasPreviousMediaItem()) browser.seekToPreviousMediaItem();
                else if (!next) browser.seekTo(0);
                return;
            } catch (Exception ignored) { }
        }
        View b = bind.getRoot().findViewById(next ? R.id.exo_next : R.id.exo_prev);
        if (b != null) b.performClick();
    }

    /** Drift: the cover flies between the mini player and the full player while the sheet moves. */
    public void animateCover(float slideOffset) {
        if (bind == null || coverFlight == null) return;
        coverFlight.update(slideOffset, bind.playerHeaderLayout.playerHeaderMediaCoverImage,
                bind.getRoot().findViewById(R.id.now_playing_artwork_pager));
    }

    private void initPlayerController() {
        if (getChildFragmentManager().findFragmentById(R.id.player_controller_container) == null) {
            getChildFragmentManager().beginTransaction()
                    .replace(R.id.player_controller_container, new PlayerControllerFragment(), "PlayerControllerFragment")
                    .commit();
        }
    }

    private void initQueueBridge(PlaybackViewModel playbackViewModel) {
        playerQueueBridge = new PlayerQueueBridge(
                bind.playerBodyLayout.playerQueueComposeView,
                this,
                playerBottomSheetViewModel,
                playbackViewModel
        );
        playerQueueBridge.init();
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
            try {
                MediaManager.onBrowserReleased(mediaBrowserListenableFuture.get());
            } catch (Exception ignored) {
            }
        }
        MediaController.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();

                mediaBrowser.setShuffleModeEnabled(Preferences.isShuffleModeEnabled());
                mediaBrowser.setRepeatMode(Preferences.getRepeatMode());

                setMediaControllerListener(mediaBrowser);
                if (playbackViewModel != null) {
                    MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private void setMediaControllerListener(MediaBrowser mediaBrowser) {
        defineProgressBarHandler(mediaBrowser);
        setMediaControllerUI(mediaBrowser);
        setMetadata(mediaBrowser.getMediaMetadata());
        setContentDuration(mediaBrowser);
        // also while paused: the bar tells where the song was left
        setProgress(mediaBrowser);
        setPlayingState(mediaBrowser.isPlaying());
        setHeaderMediaController();
        setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());

        mediaBrowser.addListener(new Player.Listener() {
            @Override
            public void onMediaItemTransition(@Nullable MediaItem mediaItem, int reason) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaBrowser.getMediaMetadata());
                setContentDuration(mediaBrowser);
            }

            @Override
            public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
                setMediaControllerUI(mediaBrowser);
                setContentDuration(mediaBrowser);
                setProgress(mediaBrowser);
            }

            @Override
            public void onMediaMetadataChanged(@NonNull MediaMetadata mediaMetadata) {
                setMediaControllerUI(mediaBrowser);
                setMetadata(mediaMetadata);
                setContentDuration(mediaBrowser);
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                setPlayingState(isPlaying);
            }

            @Override
            public void onSkipSilenceEnabledChanged(boolean skipSilenceEnabled) {
                Player.Listener.super.onSkipSilenceEnabledChanged(skipSilenceEnabled);
            }

            @Override
            public void onEvents(Player player, Player.Events events) {
                setHeaderNextButtonState(mediaBrowser.hasNextMediaItem());
            }

            @Override
            public void onShuffleModeEnabledChanged(boolean shuffleModeEnabled) {
                Preferences.setShuffleModeEnabled(shuffleModeEnabled);
            }

            @Override
            public void onRepeatModeChanged(int repeatMode) {
                Preferences.setRepeatMode(repeatMode);
            }
        });
    }

    private void setMetadata(MediaMetadata mediaMetadata) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        if (mediaMetadata.extras != null) {
            playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("id"),
                    MappingUtil.mapToChild(new MediaItem.Builder().setMediaMetadata(mediaMetadata).build()));
            playerBottomSheetViewModel.setLiveAlbum(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("albumId"));
            playerBottomSheetViewModel.setLiveArtist(getViewLifecycleOwner(), mediaMetadata.extras.getString("type"), mediaMetadata.extras.getString("artistId"));
            playerBottomSheetViewModel.setLiveDescription(mediaMetadata.extras.getString("description", null));

            String type = mediaMetadata.extras.getString("type");

            if (Objects.equals(type, Constants.MEDIA_TYPE_RADIO)) {
                // For radio: keep header consistent with full player
                String stationName = mediaMetadata.extras.getString(
                        "stationName",
                        mediaMetadata.artist != null ? String.valueOf(mediaMetadata.artist) : ""
                );

                String artist = mediaMetadata.extras.getString("radioArtist", "");
                String title = mediaMetadata.extras.getString("radioTitle", "");

                String mainTitle;
                if (!TextUtils.isEmpty(artist) && !TextUtils.isEmpty(title)) {
                    mainTitle = artist + " - " + title;
                } else if (!TextUtils.isEmpty(title)) {
                    mainTitle = title;
                } else if (!TextUtils.isEmpty(artist)) {
                    mainTitle = artist;
                } else {
                    mainTitle = stationName;
                }

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(mainTitle);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(stationName);

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(!TextUtils.isEmpty(mainTitle) ? View.VISIBLE : View.GONE);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(!TextUtils.isEmpty(stationName) ? View.VISIBLE : View.GONE);
            } else {
                // Default (music, podcast, etc.)
                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(mediaMetadata.extras.getString("title"));
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(
                        mediaMetadata.artist != null
                                ? mediaMetadata.artist
                                : ""
                );

                bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(mediaMetadata.extras.getString("title") != null && !Objects.equals(mediaMetadata.extras.getString("title"), "") ? View.VISIBLE : View.GONE);
                bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(
                        mediaMetadata.extras.getString("artist") != null && !Objects.equals(mediaMetadata.extras.getString("artist"), "")
                                ? View.VISIBLE
                                : View.GONE);
            }

            if (Constants.MEDIA_TYPE_RADIO.equals(mediaMetadata.extras.getString("type"))) {
                com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> request = Glide.with(requireContext())
                        .load(mediaMetadata.artworkUri)
                        .apply(CustomGlideRequest.createRequestOptions(requireContext(),
                                mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Radio));
                request = RadioCoverArtDownloader.applyLocalFileSignature(request, mediaMetadata.artworkUri);
                request.into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
            } else {
                CustomGlideRequest.Builder
                        .from(requireContext(), mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Song)
                        .build()
                        .into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
                if (coverFlight != null) CustomGlideRequest.Builder
                        .from(requireContext(), mediaMetadata.extras.getString("coverArtId"), CustomGlideRequest.ResourceType.Song)
                        .build()
                        .override(720, 720)   // the copy is 1x1 until it flies: without a size Glide would load a dot
                        .into(coverFlight.getImage());
                com.eddyizm.tempus.helper.DriftColors.update(requireContext(), mediaMetadata.extras.getString("coverArtId"));
            }
        }
    }


    private void setMediaControllerUI(MediaBrowser mediaBrowser) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        if (mediaBrowser.getMediaMetadata().extras != null) {
            switch (mediaBrowser.getMediaMetadata().extras.getString("type", Constants.MEDIA_TYPE_MUSIC)) {
                case Constants.MEDIA_TYPE_PODCAST:
                    bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.VISIBLE);
                    bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.VISIBLE);
                    bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.GONE);
                    bind.playerHeaderLayout.playerHeaderPreviousMediaButton.setVisibility(View.INVISIBLE);
                    break;
                case Constants.MEDIA_TYPE_MUSIC:
                default:
                    bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
                    bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.GONE);
                    bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
                    bind.playerHeaderLayout.playerHeaderPreviousMediaButton.setVisibility(View.VISIBLE);
                    break;
            }
        }
    }

    private void setContentDuration(MediaBrowser player) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        int max = com.eddyizm.tempus.helper.MiniProgress.seconds(player.getContentDuration(), player.getMediaMetadata());
        if (bind.playerHeaderLayout.playerHeaderSeekBar.getMax() != max) bind.playerHeaderLayout.playerHeaderSeekBar.setMax(max);
    }

    private void setProgress(MediaBrowser mediaBrowser) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) {
            if (bind != null) bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int)
                    (com.eddyizm.tempus.lan.LanRemoteSession.current().positionAt(android.os.SystemClock.elapsedRealtime()) / 1000), true);
            return;
        }
        if (bind == null) return;
        // a speaker or a converted stream tells the length only after the song has started
        setContentDuration(mediaBrowser);
        bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int) (mediaBrowser.getCurrentPosition() / 1000), true);
    }

    private void setPlayingState(boolean isPlaying) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        bind.playerHeaderLayout.playerHeaderButton.setChecked(isPlaying);
        runProgressBarHandler(isPlaying);
    }

    private void setHeaderMediaController() {
        bind.playerHeaderLayout.playerHeaderButton.setOnClickListener(view -> {
            com.eddyizm.tempus.ui.glass.DriftHaptics.tick(view);
            if (com.eddyizm.tempus.lan.LanRemoteSession.isActive())
                com.eddyizm.tempus.lan.LanRemoteSession.command(com.eddyizm.tempus.lan.LanRemoteSession.current().getPlayWhenReady() ? "pause" : "play");
            else bind.getRoot().findViewById(R.id.exo_play_pause).performClick();
        });
        bind.playerHeaderLayout.playerHeaderPreviousMediaButton.setOnClickListener(view -> {
            com.eddyizm.tempus.ui.glass.DriftHaptics.tick(view);
            skip(false);
        });
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setOnClickListener(view -> {
            com.eddyizm.tempus.ui.glass.DriftHaptics.tick(view);
            if (com.eddyizm.tempus.lan.LanRemoteSession.isActive()) com.eddyizm.tempus.lan.LanRemoteSession.command("next");
            else bind.getRoot().findViewById(R.id.exo_next).performClick();
        });
        bind.playerHeaderLayout.playerHeaderRewindMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_rew).performClick());
        bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setOnClickListener(view -> bind.getRoot().findViewById(R.id.exo_ffwd).performClick());
    }

    private void setHeaderNextButtonState(boolean isEnabled) {
        if (com.eddyizm.tempus.lan.LanRemoteSession.isActive() || bind == null) return;
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setEnabled(isEnabled);
        bind.playerHeaderLayout.playerHeaderNextMediaButton.setAlpha(isEnabled ? (float) 1.0 : (float) 0.3);
    }

    public View getPlayerHeader() {
        return bind != null ? bind.playerHeaderLayout.getRoot() : null;
    }

    public View getPlayerBody() {
        return bind != null ? bind.playerBodyLayout.getRoot() : null;
    }

    /** The glass of the mini player samples what is behind it: redraw it when the sheet moves. */
    public void invalidateMiniPlayer() {
        if (bind != null) bind.playerHeaderLayout.playerHeaderCard.invalidate();
    }

    private void renderRemote(com.eddyizm.tempus.lan.LanRemoteState state) {
        if (bind == null) return;
        bind.playerHeaderLayout.playerHeaderRemoteButton.setVisibility(
                com.eddyizm.tempus.lan.LanDevicePicker.isOffered() ? View.VISIBLE : View.GONE);
        bind.playerHeaderLayout.playerHeaderRemoteButton.setSelected(state.getActive());
        bind.playerHeaderLayout.playerHeaderRemoteButton.setContentDescription(
                state.getActive() ? getString(R.string.lan_controlling, state.getName()) : getString(R.string.lan_play_on));
        androidx.appcompat.widget.TooltipCompat.setTooltipText(bind.playerHeaderLayout.playerHeaderRemoteButton,
                bind.playerHeaderLayout.playerHeaderRemoteButton.getContentDescription());
        boolean wasRemote = remoteVisible;
        remoteVisible = state.getActive();
        if (remoteVisible) {
            if (!wasRemote) ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
            com.eddyizm.tempus.subsonic.models.Child song = com.eddyizm.tempus.lan.LanRemoteSession.currentSong();
            String signature = song.getId() + ":" + song.getAlbumId() + ":" + song.getArtistId();
            if (!Objects.equals(remoteMediaSignature, signature)) {
                remoteMediaSignature = signature;
                String type = song.getId().isEmpty() ? null : Constants.MEDIA_TYPE_MUSIC;
                playerBottomSheetViewModel.setLiveMedia(getViewLifecycleOwner(), type, song.getId(), song);
                playerBottomSheetViewModel.setLiveAlbum(getViewLifecycleOwner(), TextUtils.isEmpty(song.getAlbumId()) ? null : type, song.getAlbumId());
                playerBottomSheetViewModel.setLiveArtist(getViewLifecycleOwner(), TextUtils.isEmpty(song.getArtistId()) ? null : type, song.getArtistId());
                playerBottomSheetViewModel.setLiveDescription(null);
            }
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setText(state.getTitle().isEmpty() ? getString(R.string.lan_no_track) : state.getTitle());
            bind.playerHeaderLayout.playerHeaderMediaTitleLabel.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setText(getString(R.string.lan_device_status, state.getName(),
                    getString(state.getError() != 0 ? state.getError() : state.getConnected() ? R.string.lan_remote_active : R.string.lan_connecting)));
            bind.playerHeaderLayout.playerHeaderMediaArtistLabel.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderButton.setChecked(state.getPlayWhenReady());
            bind.playerHeaderLayout.playerHeaderButton.setEnabled(state.getConnected() && state.getCount() > 0);
            bind.playerHeaderLayout.playerHeaderPreviousMediaButton.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setVisibility(View.VISIBLE);
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setEnabled(state.getConnected() && state.getHasNext());
            bind.playerHeaderLayout.playerHeaderNextMediaButton.setAlpha(state.getConnected() ? 1f : .3f);
            bind.playerHeaderLayout.playerHeaderRewindMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderFastForwardMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            bind.playerHeaderLayout.playerHeaderSeekBar.setMax((int) (state.getDuration() / 1000));
            bind.playerHeaderLayout.playerHeaderSeekBar.setProgress((int) (state.getPosition() / 1000));
            if (!Objects.equals(remoteCover, state.getCoverId())) {
                remoteCover = state.getCoverId();
                CustomGlideRequest.Builder.from(requireContext(), remoteCover.isEmpty() ? null : remoteCover,
                        CustomGlideRequest.ResourceType.Song).build().into(bind.playerHeaderLayout.playerHeaderMediaCoverImage);
            }
        } else if (wasRemote) {
            remoteCover = null;
            remoteMediaSignature = null;
            bind.playerHeaderLayout.playerHeaderButton.setEnabled(true);
            if (mediaBrowserListenableFuture != null && mediaBrowserListenableFuture.isDone()) {
                try {
                    MediaBrowser player = mediaBrowserListenableFuture.get();
                    setMediaControllerUI(player); setMetadata(player.getMediaMetadata());
                    setPlayingState(player.isPlaying()); setContentDuration(player);
                    setHeaderNextButtonState(player.hasNextMediaItem()); setProgress(player);
                    if (player.getMediaItemCount() == 0) ((MainActivity) requireActivity()).setBottomSheetInPeek(false);
                } catch (Exception ignored) { }
            }
        }
    }

    public void goBackToFirstPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        if (playerQueueBridge != null && playerQueueBridge.isQueueOpen()) {
            playerQueueBridge.closeQueue();
        }
        goToControllerPage();
    }

    public void goToControllerPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) getChildFragmentManager()
                .findFragmentByTag("PlayerControllerFragment");
        if (playerControllerFragment != null) {
            playerControllerFragment.goToControllerPage();
        }
    }

    public void goToLyricsPage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) getChildFragmentManager()
                .findFragmentByTag("PlayerControllerFragment");
        if (playerControllerFragment != null) {
            playerControllerFragment.goToLyricsPage();
        }
    }

    public void goToQueuePage() {
        if (getContext() == null || !isAdded() || getView() == null) return;
        if (playerQueueBridge != null) {
            playerQueueBridge.openQueue();
        }
    }

    public boolean isLyricsPage() {
        PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) getChildFragmentManager()
                .findFragmentByTag("PlayerControllerFragment");
        return playerControllerFragment != null && playerControllerFragment.isLyricsPage();
    }

    public void updateBottomSheetDraggableState() {
        boolean isQueueOpen = playerQueueBridge != null && playerQueueBridge.isQueueOpen();
        if (getActivity() instanceof MainActivity) {
            MainActivity activity = (MainActivity) getActivity();
            if (isQueueOpen) {
                activity.setBottomSheetDraggableState(false);
            } else {
                activity.setBottomSheetDraggableState(!isLyricsPage());
            }
        }
        PlayerControllerFragment playerControllerFragment = (PlayerControllerFragment) getChildFragmentManager()
                .findFragmentByTag("PlayerControllerFragment");
        if (playerControllerFragment != null) {
            playerControllerFragment.updateQueueButtonTint(isQueueOpen);
        }
    }

    public ListenableFuture<MediaBrowser> getMediaBrowserListenableFuture() {
        return mediaBrowserListenableFuture;
    }

    private void defineProgressBarHandler(MediaBrowser mediaBrowser) {
        progressBarHandler = new Handler();
        progressBarRunnable = () -> {
            setProgress(mediaBrowser);
            progressBarHandler.postDelayed(progressBarRunnable, 1000);
        };
    }

    private void runProgressBarHandler(boolean isPlaying) {
        progressBarHandler.removeCallbacks(progressBarRunnable);  // one updater at a time
        if (isPlaying) {
            progressBarHandler.postDelayed(progressBarRunnable, 1000);
        }
    }

    private void setHeaderBookmarksButton() {
        if (Preferences.isSyncronizationEnabled()) {
            playerBottomSheetViewModel.getPlayQueue().observeForever(new Observer<PlayQueue>() {
                @Override
                public void onChanged(PlayQueue playQueue) {
                    playerBottomSheetViewModel.getPlayQueue().removeObserver(this);

                    if (bind == null || com.eddyizm.tempus.lan.LanRemoteSession.isActive()) return;

                    if (playQueue != null && playQueue.getEntries() != null && !playQueue.getEntries().isEmpty()) {
                        int index = IntStream.range(0, playQueue.getEntries().size()).filter(ix -> playQueue.getEntries().get(ix).getId().equals(playQueue.getCurrent())).findFirst().orElse(-1);

                        if (index != -1) {
                            bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.VISIBLE);
                            bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setOnClickListener(v -> {
                                Long savedPosition = playQueue.getPosition();
                                long startPositionMs = savedPosition != null ? savedPosition : 0L;
                                MediaManager.startQueue(mediaBrowserListenableFuture, playQueue.getEntries(), index, startPositionMs);
                                bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                            });
                        }
                    } else {
                        bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                        bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setOnClickListener(null);
                    }
                }
            });

            bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setOnLongClickListener(v -> {
                bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
                return true;
            });

            new Handler().postDelayed(() -> {
                if (bind != null)
                    bind.playerHeaderLayout.playerHeaderBookmarkMediaButton.setVisibility(View.GONE);
            }, Constants.LOAD_BUTTON_VISIBLE_MS);
        }
    }
}
