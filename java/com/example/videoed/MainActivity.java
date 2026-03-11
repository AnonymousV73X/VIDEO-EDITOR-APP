package com.example.videoed;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.ClippingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@UnstableApi
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";
    private static final int REQUEST_CODE_PERMISSION = 101;
    private static final String OUTPUT_FOLDER = "VideoEd";
    private static final int NUDGE_MS = 100;

    // UI
    private PlayerView playerView;
    private VideoTimelineView timelineView;
    private View playheadCursor;
    private TextView tvStartTime, tvEndTime, tvDuration;
    private TextView tvStartTimeLabel, tvEndTimeLabel, tvStatus;
    private MaterialCardView btnPickVideo;
    private MaterialButton btnTrim, btnCut, btnAudioCut, btnToMp3;
    private View btnPlayPause;
    private ImageView ivPlayPauseIcon;
    private View btnSnapStart, btnSnapEnd;
    private View btnStartMinus, btnStartPlus, btnEndMinus, btnEndPlus;

    // Player
    private ExoPlayer player;

    // State
    private Uri sourceVideoUri;
    private String originalFileName = "video";
    private int videoDurationMs = 0;
    private int lastStartMs = 0;
    private int lastEndMs = 0;
    private boolean isProcessing = false;

    // Track the clipped range currently loaded into ExoPlayer
    private int clippedStartMs = -1;
    private int clippedEndMs   = -1;

    // Whether user is actively dragging (suppress clip rebuild during drag)
    private boolean isDragging = false;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private ExecutorService ffmpegExecutor;
    private ExecutorService thumbExecutor;

    private final Runnable playheadUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            if (player != null && player.isPlaying()) {
                int pos = (int) player.getCurrentPosition();
                int logicPos = lastStartMs + pos;
                timelineView.setPlayheadMs(logicPos);
                updatePlayheadView(logicPos);
            }
            uiHandler.postDelayed(this, 50);
        }
    };

    // Rebuild clip only after user lifts finger (called from timeline drag-end)
    private final Runnable rebuildClipRunnable = () -> {
        isDragging = false;
        applyPreviewClip(lastStartMs, lastEndMs, true);
    };

    private final ActivityResultLauncher<Intent> videoPickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null && result.getData().getData() != null) {
                    loadVideo(result.getData().getData());
                }
            });

    private final ActivityResultLauncher<Intent> manageFilesLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {});

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        ffmpegExecutor = Executors.newSingleThreadExecutor();
        thumbExecutor  = Executors.newSingleThreadExecutor();

        VideoProcessor.clearTempFiles(this);
        initPlayer();
        initViews();
        checkPermissions();

        uiHandler.postDelayed(playheadUpdateRunnable, 50);
    }

    private void initPlayer() {
        player = new ExoPlayer.Builder(this).build();
        playerView = findViewById(R.id.playerView);
        playerView.setPlayer(player);
        playerView.setUseController(false);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) {
                    player.seekTo(0);
                    player.pause();
                    updatePlayPauseIcon(false);
                }
            }
            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayPauseIcon(isPlaying);
            }
        });
    }

    private void initViews() {
        timelineView    = findViewById(R.id.timelineView);
        playheadCursor  = findViewById(R.id.playheadCursor);
        tvStartTime     = findViewById(R.id.tvStartTime);
        tvEndTime       = findViewById(R.id.tvEndTime);
        tvDuration      = findViewById(R.id.tvDuration);
        tvStartTimeLabel = findViewById(R.id.tvStartTimeLabel);
        tvEndTimeLabel  = findViewById(R.id.tvEndTimeLabel);
        tvStatus        = findViewById(R.id.tvStatus);
        btnPickVideo    = findViewById(R.id.btnPickVideo);
        btnTrim         = findViewById(R.id.btnTrim);
        btnCut          = findViewById(R.id.btnCut);
        btnAudioCut     = findViewById(R.id.btnAudioCut);
        btnToMp3        = findViewById(R.id.btnToMp3);
        btnPlayPause    = findViewById(R.id.btnPlayPause);
        ivPlayPauseIcon = findViewById(R.id.ivPlayPauseIcon);
        btnSnapStart    = findViewById(R.id.btnSnapStart);
        btnSnapEnd      = findViewById(R.id.btnSnapEnd);
        btnStartMinus   = findViewById(R.id.btnStartMinus);
        btnStartPlus    = findViewById(R.id.btnStartPlus);
        btnEndMinus     = findViewById(R.id.btnEndMinus);
        btnEndPlus      = findViewById(R.id.btnEndPlus);

        btnPickVideo.setOnClickListener(v -> pickVideo());

        btnPlayPause.setOnClickListener(v -> {
            if (player == null || isProcessing) return;
            if (player.isPlaying()) player.pause();
            else player.play();
        });

        btnSnapStart.setOnClickListener(v -> {
            if (!isProcessing && videoDurationMs > 0) {
                timelineView.snapStartToPlayhead();
                scheduleClipRebuild();
            }
        });

        btnSnapEnd.setOnClickListener(v -> {
            if (!isProcessing && videoDurationMs > 0) {
                timelineView.snapEndToPlayhead();
                scheduleClipRebuild();
            }
        });

        btnStartMinus.setOnClickListener(v -> { timelineView.nudgeStart(-NUDGE_MS); scheduleClipRebuild(); });
        btnStartPlus.setOnClickListener(v ->  { timelineView.nudgeStart(+NUDGE_MS); scheduleClipRebuild(); });
        btnEndMinus.setOnClickListener(v ->   { timelineView.nudgeEnd(-NUDGE_MS);   scheduleClipRebuild(); });
        btnEndPlus.setOnClickListener(v ->    { timelineView.nudgeEnd(+NUDGE_MS);   scheduleClipRebuild(); });

        btnTrim.setOnClickListener(v ->     startProcessing(ProcessMode.TRIM));
        btnCut.setOnClickListener(v ->      startProcessing(ProcessMode.CUT));
        btnAudioCut.setOnClickListener(v -> startProcessing(ProcessMode.AUDIO_CUT));
        btnToMp3.setOnClickListener(v ->    startProcessing(ProcessMode.TO_MP3));

        timelineView.setOnTimelineChangeListener(new VideoTimelineView.OnTimelineChangeListener() {
            @Override
            public void onTimeChanged(int startMs, int endMs, int playheadMs, boolean draggingHandles, boolean draggingPlayhead) {
                lastStartMs = startMs;
                lastEndMs   = endMs;

                tvStartTime.setText(formatTimeFull(startMs));
                tvEndTime.setText(formatTimeFull(endMs));
                tvStartTimeLabel.setText(formatTimeShort(startMs));
                tvEndTimeLabel.setText(formatTimeShort(endMs));
                tvDuration.setText(formatTimeShort(endMs - startMs));

                updatePlayheadView(playheadMs);

                if (draggingHandles) {
                    // Handle moved — rebuild clip is expensive, just seek within current clip
                    // to the new start so the frame shown is meaningful
                    isDragging = true;
                    uiHandler.removeCallbacks(rebuildClipRunnable);
                    if (player != null) {
                        // Show the frame at the new start point as a preview
                        int relative = Math.max(0, startMs - clippedStartMs);
                        player.seekTo(relative);
                    }
                    // Rebuild clip shortly after finger lifts
                    uiHandler.postDelayed(rebuildClipRunnable, 300);

                } else if (draggingPlayhead) {
                    // Playhead scrub — instant seek, no clip rebuild needed
                    if (player != null && !player.isPlaying()) {
                        int relative = Math.max(0, playheadMs - lastStartMs);
                        int clipLen  = lastEndMs - lastStartMs;
                        player.seekTo(Math.min(relative, clipLen));
                    }
                } else {
                    // Nudge or snap from buttons — schedule rebuild
                    scheduleClipRebuild();
                }
            }
        });
    }

    /** Debounced rebuild — used after nudge/snap button presses */
    private void scheduleClipRebuild() {
        uiHandler.removeCallbacks(rebuildClipRunnable);
        uiHandler.postDelayed(rebuildClipRunnable, 120);
    }

    private void updatePlayheadView(int timeMs) {
        if (timelineView.getWidth() > 0 && videoDurationMs > 0) {
            float dp     = getResources().getDisplayMetrics().density;
            float hW     = 18f * dp;
            float strip  = timelineView.getWidth() - 2 * hW;
            float ratio  = (float) timeMs / videoDurationMs;
            // x is within the inner strip [hW .. W-hW]
            float x      = hW + ratio * strip;
            // clamp to current segment inner edges
            float sRatio = (float) lastStartMs / videoDurationMs;
            float eRatio = (float) lastEndMs   / videoDurationMs;
            float sX     = hW + sRatio * strip;
            float eX     = hW + eRatio * strip;
            x = Math.max(sX, Math.min(x, eX));
            playheadCursor.setX(timelineView.getLeft() + x - playheadCursor.getWidth() / 2f);
            playheadCursor.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Rebuild the ClippingMediaSource for [startMs, endMs].
     * @param force  if false, skips rebuild when range hasn't changed.
     */
    private void applyPreviewClip(int startMs, int endMs, boolean force) {
        if (isProcessing || sourceVideoUri == null || videoDurationMs == 0) return;
        if (!force && startMs == clippedStartMs && endMs == clippedEndMs) return;

        clippedStartMs = startMs;
        clippedEndMs   = endMs;

        boolean wasPlaying = player.isPlaying();
        ClippingMediaSource clip = new ClippingMediaSource(
                new ProgressiveMediaSource.Factory(new DefaultDataSource.Factory(this))
                        .createMediaSource(MediaItem.fromUri(sourceVideoUri)),
                startMs * 1000L,
                endMs   * 1000L
        );
        player.setMediaSource(clip);
        player.prepare();
        player.seekTo(0);
        player.setPlayWhenReady(wasPlaying);
    }

    private void pickVideo() {
        if (isProcessing) return;
        videoPickerLauncher.launch(new Intent(Intent.ACTION_PICK, MediaStore.Video.Media.EXTERNAL_CONTENT_URI));
    }

    private void loadVideo(Uri picked) {
        setStatus("Loading…");
        VideoProcessor.clearTempFiles(this);
        originalFileName = getDisplayName(picked);
        sourceVideoUri   = picked;
        clippedStartMs   = -1;
        clippedEndMs     = -1;

        player.setMediaItem(MediaItem.fromUri(sourceVideoUri));
        player.prepare();
        player.setPlayWhenReady(false);

        thumbExecutor.execute(() -> {
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            try {
                mmr.setDataSource(this, picked);
                String durStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                final int durMs = durStr != null ? Integer.parseInt(durStr) : 0;

                runOnUiThread(() -> {
                    videoDurationMs = durMs;
                    timelineView.setDuration(durMs);
                    enableControls(true);
                    lastStartMs = timelineView.getStartTimeMs();
                    lastEndMs   = timelineView.getEndTimeMs();
                    tvStartTime.setText(formatTimeFull(lastStartMs));
                    tvEndTime.setText(formatTimeFull(lastEndMs));
                    tvStartTimeLabel.setText(formatTimeShort(lastStartMs));
                    tvEndTimeLabel.setText(formatTimeShort(durMs));
                    tvDuration.setText(formatTimeShort(durMs));
                    applyPreviewClip(lastStartMs, lastEndMs, true);
                    clearStatus();
                });

                if (durMs > 0) {
                    final int COUNT = 8;
                    List<Bitmap> thumbs = new ArrayList<>(COUNT);
                    for (int i = 0; i < COUNT; i++) {
                        long timeUs = (long) i * durMs * 1000L / COUNT;
                        Bitmap raw = mmr.getFrameAtTime(timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        if (raw != null) {
                            // Scale to 320px wide preserving aspect — large enough to look sharp
                            int tw = 320;
                            int th = (int) (raw.getHeight() * 320f / raw.getWidth());
                            Bitmap scaled = Bitmap.createScaledBitmap(raw, tw, Math.max(1, th), true);
                            if (scaled != raw) raw.recycle();
                            thumbs.add(scaled);
                        } else {
                            thumbs.add(null);
                        }
                    }
                    final List<Bitmap> snap = new ArrayList<>(thumbs);
                    runOnUiThread(() -> timelineView.setThumbnails(snap));
                }
            } catch (Exception e) {
                Log.e(TAG, "loadVideo error", e);
                runOnUiThread(() -> setStatus("Error loading video"));
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
            }
        });
    }

    enum ProcessMode { TRIM, CUT, AUDIO_CUT, TO_MP3 }

    private void startProcessing(ProcessMode mode) {
        if (sourceVideoUri == null) { Toast.makeText(this, "Pick a video first", Toast.LENGTH_SHORT).show(); return; }
        if (isProcessing) return;
        if (lastEndMs <= lastStartMs) { Toast.makeText(this, "Invalid selection", Toast.LENGTH_SHORT).show(); return; }

        final double startSec     = lastStartMs / 1000.0;
        final double endSec       = lastEndMs   / 1000.0;
        final double totalDurSec  = videoDurationMs / 1000.0;

        String labelTmp, suffixTmp; boolean isMp3Tmp = false;
        switch (mode) {
            case TRIM:      labelTmp = "Trimming";   suffixTmp = "_TR";    break;
            case CUT:       labelTmp = "Cutting";    suffixTmp = "_CUT";   break;
            case AUDIO_CUT: labelTmp = "Muting";     suffixTmp = "_MUTED"; break;
            case TO_MP3:    labelTmp = "Extracting"; suffixTmp = "_AUDIO"; isMp3Tmp = true; break;
            default:        labelTmp = "Processing"; suffixTmp = "_OUT";   break;
        }
        final String label    = labelTmp;
        final String suffix   = suffixTmp;
        final boolean isMp3   = isMp3Tmp;
        final String saveName = originalFileName + suffix;
        final String ext      = isMp3 ? ".mp3" : ".mp4";
        final String mimeType = isMp3 ? "audio/mpeg" : "video/mp4";

        player.setPlayWhenReady(false);
        enableControls(false);
        setStatus(label + "… 0%");

        ffmpegExecutor.execute(() -> {
            File tmp = new File(getCacheDir(), "ffmpeg_out_" + System.currentTimeMillis() + ext);
            try {
                switch (mode) {
                    case TRIM:
                        VideoProcessor.processVideoSync(this, sourceVideoUri, tmp, startSec, endSec, totalDurSec, true,  pct -> runOnUiThread(() -> setStatus(label + "… " + pct + "%")));
                        break;
                    case CUT:
                        VideoProcessor.processVideoSync(this, sourceVideoUri, tmp, startSec, endSec, totalDurSec, false, pct -> runOnUiThread(() -> setStatus(label + "… " + pct + "%")));
                        break;
                    case AUDIO_CUT:
                        VideoProcessor.removeAudio(this, sourceVideoUri, tmp, startSec, endSec, totalDurSec, pct -> runOnUiThread(() -> setStatus(label + "… " + pct + "%")));
                        break;
                    case TO_MP3:
                        VideoProcessor.extractAudioMp3(this, sourceVideoUri, tmp, startSec, endSec, pct -> runOnUiThread(() -> setStatus(label + "… " + pct + "%")));
                        break;
                }
                runOnUiThread(() -> { setStatus("Saving…"); saveToGallery(tmp, saveName, ext, mimeType, isMp3); });
            } catch (Exception e) {
                Log.e(TAG, "processing failed", e);
                VideoProcessor.safeDelete(tmp);
                runOnUiThread(() -> { setStatus("Error: " + e.getMessage()); enableControls(true); });
            }
        });
    }

    private void saveToGallery(File tmp, String baseName, String ext, String mime, boolean isAudio) {
        try {
            String fileName = resolveFileName(baseName, ext, isAudio);
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);

            Uri collectionUri;
            if (isAudio) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cv.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/" + OUTPUT_FOLDER);
                    cv.put(MediaStore.Audio.Media.IS_PENDING, 1);
                }
                collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + OUTPUT_FOLDER);
                    cv.put(MediaStore.Video.Media.IS_PENDING, 1);
                }
                collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            }

            ContentResolver cr = getContentResolver();
            Uri out = cr.insert(collectionUri, cv);
            if (out == null) throw new IOException("MediaStore insert returned null");

            try (OutputStream os = cr.openOutputStream(out); FileInputStream fis = new FileInputStream(tmp)) {
                byte[] buf = new byte[256 * 1024]; int n;
                while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cv.clear();
                cv.put(isAudio ? MediaStore.Audio.Media.IS_PENDING : MediaStore.Video.Media.IS_PENDING, 0);
                cr.update(out, cv, null, null);
            }

            Toast.makeText(this, "Saved: " + fileName, Toast.LENGTH_SHORT).show();
            setStatus("Saved!");
            tvStatus.postDelayed(this::clearStatus, 1500);

        } catch (Exception e) {
            Log.e(TAG, "saveToGallery error", e);
            setStatus("Save error: " + e.getMessage());
        } finally {
            VideoProcessor.safeDelete(tmp);
            VideoProcessor.clearTempFiles(this);
            enableControls(true);
        }
    }

    private void enableControls(boolean on) {
        isProcessing = !on;
        btnPickVideo.setEnabled(on);
        btnTrim.setEnabled(on);
        btnCut.setEnabled(on);
        btnAudioCut.setEnabled(on);
        btnToMp3.setEnabled(on);
        timelineView.setEnabled(on);
        btnPlayPause.setEnabled(on);
        btnSnapStart.setEnabled(on);
        btnSnapEnd.setEnabled(on);
    }

    private void updatePlayPauseIcon(boolean isPlaying) {
        if (ivPlayPauseIcon != null)
            ivPlayPauseIcon.setImageResource(isPlaying ? R.drawable.exo_controls_pause : R.drawable.exo_controls_play);
    }

    private String getDisplayName(Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int i = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
                    if (i >= 0) { String n = c.getString(i); return n.contains(".") ? n.substring(0, n.lastIndexOf('.')) : n; }
                }
            } catch (Exception ignored) {}
        }
        return "video";
    }

    private void setStatus(String msg) { tvStatus.setText(msg); tvStatus.setVisibility(View.VISIBLE); }
    private void clearStatus()         { tvStatus.setVisibility(View.GONE); }

    private String formatTimeFull(int ms) {
        return String.format("%02d:%02d:%02d", ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60);
    }

    private String formatTimeShort(int ms) {
        if (ms < 0) ms = 0;
        StringBuilder sb = new StringBuilder();
        sb.append(ms / 60000).append(':');
        int s = (ms / 1000) % 60;
        if (s < 10) sb.append('0');
        sb.append(s).append('.').append((ms / 100) % 10);
        return sb.toString();
    }

    private String resolveFileName(String baseName, String ext, boolean isAudio) {
        String candidate = baseName + ext;
        if (!nameExists(candidate, isAudio)) return candidate;
        int n = 1;
        while (nameExists(baseName + " " + n + ext, isAudio)) n++;
        return baseName + " " + n + ext;
    }

    private boolean nameExists(String fileName, boolean isAudio) {
        Uri col = isAudio
                ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String sel; String[] args;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String rel = (isAudio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES) + "/" + OUTPUT_FOLDER + "/";
            sel  = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            args = new String[]{fileName, rel};
        } else {
            sel  = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
            args = new String[]{fileName};
        }
        try (Cursor c = getContentResolver().query(col, new String[]{MediaStore.MediaColumns._ID}, sel, args, null)) {
            return c != null && c.getCount() > 0;
        } catch (Exception e) { return false; }
    }

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    manageFilesLauncher.launch(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Exception e) {
                    manageFilesLauncher.launch(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_CODE_PERMISSION);
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
        ffmpegExecutor.shutdownNow();
        thumbExecutor.shutdownNow();
    }
}