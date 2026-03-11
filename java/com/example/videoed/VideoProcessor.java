package com.example.videoed;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.MediaInformation;
import com.arthenica.ffmpegkit.MediaInformationSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * VideoProcessor — FFmpegKit operations.
 *
 * MODE: STREAM COPY (-c copy)
 * Fast processing, no quality loss.
 * LIMITATION: Cuts snap to the nearest Keyframe (accuracy error of 2-4s is expected).
 */
public class VideoProcessor {

    private static final String TAG = "VideoProcessor";

    public interface ProgressCallback {
        void onProgress(int percent);
    }

    // ── Trim / Cut entry point ────────────────────────────────────────────────────

    public static void processVideoSync(Context          context,
                                        Uri              sourceUri,
                                        File             outputFile,
                                        double           startSec,
                                        double           endSec,
                                        double           totalDurationSec,
                                        boolean          isTrimMode,
                                        ProgressCallback progress) throws Exception {

        String inputPath = resolveInputPath(context, sourceUri);
        if (inputPath == null) throw new IOException("Cannot resolve path for: " + sourceUri);

        safeDelete(outputFile);
        report(progress, 5);

        if (isTrimMode) {
            trim(inputPath, outputFile, startSec, endSec, progress);
        } else {
            double total = totalDurationSec > 0 ? totalDurationSec : probeDuration(inputPath);
            if (total <= 0) throw new IOException("Could not determine video duration.");
            cut(inputPath, outputFile, startSec, endSec, total, progress);
        }

        if (!outputFile.exists() || outputFile.length() == 0)
            throw new IOException("FFmpeg produced no output.");

        report(progress, 100);
    }

    // ── Remove audio ──────────────────────────────────────────────────────────────

    public static void removeAudio(Context          context,
                                   Uri              sourceUri,
                                   File             outputFile,
                                   double           startSec,
                                   double           endSec,
                                   double           totalDurationSec,
                                   ProgressCallback progress) throws Exception {

        String inputPath = resolveInputPath(context, sourceUri);
        if (inputPath == null) throw new IOException("Cannot resolve path for: " + sourceUri);

        safeDelete(outputFile);
        report(progress, 5);

        double duration = endSec - startSec;

        // Using -ss before -i for speed. -c:v copy for no re-encode.
        executeSync(new String[]{
                "-y",
                "-ss",    fmt(startSec),
                "-i",     inputPath,
                "-t",     fmt(duration),
                "-an",                     // Remove audio
                "-c:v",   "copy",           // Stream copy (Fast)
                "-avoid_negative_ts", "make_zero",
                "-movflags", "+faststart",
                outputFile.getAbsolutePath()
        }, duration, progress, 5, 98);

        if (!outputFile.exists() || outputFile.length() == 0)
            throw new IOException("FFmpeg produced no output (removeAudio).");

        report(progress, 100);
    }

    // ── Extract audio as MP3 ──────────────────────────────────────────────────────

    public static void extractAudioMp3(Context          context,
                                       Uri              sourceUri,
                                       File             outputFile,
                                       double           startSec,
                                       double           endSec,
                                       ProgressCallback progress) throws Exception {

        String inputPath = resolveInputPath(context, sourceUri);
        if (inputPath == null) throw new IOException("Cannot resolve path for: " + sourceUri);

        safeDelete(outputFile);
        report(progress, 5);

        double duration = endSec - startSec;
        boolean fullVideo = (duration <= 0);

        String[] args;
        if (fullVideo) {
            args = new String[]{
                    "-y",
                    "-i",      inputPath,
                    "-vn",
                    "-acodec", "libmp3lame",
                    "-q:a",    "2",
                    outputFile.getAbsolutePath()
            };
            duration = probeDuration(inputPath);
        } else {
            args = new String[]{
                    "-y",
                    "-ss",     fmt(startSec),
                    "-i",      inputPath,
                    "-t",      fmt(duration),
                    "-vn",
                    "-acodec", "libmp3lame",
                    "-q:a",    "2",
                    outputFile.getAbsolutePath()
            };
        }

        executeSync(args, Math.max(1, duration), progress, 5, 98);

        if (!outputFile.exists() || outputFile.length() == 0)
            throw new IOException("FFmpeg produced no output (extractAudioMp3). Does the video have audio?");

        report(progress, 100);
    }

    // ── Trim (Stream Copy) ────────────────────────────────────────────────────────

    private static void trim(String           inputPath,
                             File             output,
                             double           startSec,
                             double           endSec,
                             ProgressCallback progress) throws Exception {
        double duration = endSec - startSec;

        // STREAM COPY MODE (Fast, No Re-encode)
        // -ss BEFORE -i: Seeks to nearest keyframe instantly.
        // Result: The video will start at the nearest keyframe (could be 0s-4s off target).
        executeSync(new String[]{
                "-y",
                "-ss",    fmt(startSec),      // Seek to nearest keyframe
                "-i",     inputPath,
                "-t",     fmt(duration),      // Duration
                "-c",     "copy",             // Copy streams (NO RE-ENCODE)
                "-avoid_negative_ts", "make_zero",
                "-movflags", "+faststart",
                output.getAbsolutePath()
        }, duration, progress, 5, 98);
    }

    // ── Cut (Remove Middle) ───────────────────────────────────────────────────────

    private static void cut(String           inputPath,
                            File             output,
                            double           startSec,
                            double           endSec,
                            double           totalDuration,
                            ProgressCallback progress) throws Exception {

        boolean hasBefore = startSec > 0.05;
        boolean hasAfter  = (totalDuration - endSec) > 0.05;

        if (!hasBefore && !hasAfter)
            throw new IOException("Nothing left after cut — selection covers entire video.");

        if (hasBefore && !hasAfter) { trim(inputPath, output, 0, startSec, progress); return; }
        if (!hasBefore)             { trim(inputPath, output, endSec, totalDuration, progress); return; }

        File cacheDir = output.getParentFile();
        long ts       = System.currentTimeMillis();
        File tempA    = new File(cacheDir, "cut_a_" + ts + ".mp4");
        File tempB    = new File(cacheDir, "cut_b_" + ts + ".mp4");
        File listFile = new File(cacheDir, "concat_" + ts + ".txt");

        try {
            double durA = startSec;
            double durB = totalDuration - endSec;

            // Segment A: 0 → startSec
            executeSync(new String[]{
                    "-y",
                    "-i",  inputPath,
                    "-t",  fmt(startSec),
                    "-c",  "copy",
                    "-avoid_negative_ts", "make_zero",
                    tempA.getAbsolutePath()
            }, durA, progress, 5, 40);
            if (!tempA.exists() || tempA.length() == 0)
                throw new IOException("Failed to extract segment before cut point.");

            // Segment B: endSec → end
            executeSync(new String[]{
                    "-y",
                    "-ss", fmt(endSec),
                    "-i",  inputPath,
                    "-t",  fmt(totalDuration - endSec),
                    "-c",  "copy",
                    "-avoid_negative_ts", "make_zero",
                    tempB.getAbsolutePath()
            }, durB, progress, 40, 80);
            if (!tempB.exists() || tempB.length() == 0)
                throw new IOException("Failed to extract segment after cut point.");

            report(progress, 82);
            writeTextFile(listFile,
                    "file '" + tempA.getAbsolutePath().replace("'", "\\'") + "'\n" +
                            "file '" + tempB.getAbsolutePath().replace("'", "\\'") + "'\n");

            executeSync(new String[]{
                    "-y", "-f", "concat", "-safe", "0",
                    "-i", listFile.getAbsolutePath(),
                    "-c", "copy", "-movflags", "+faststart",
                    output.getAbsolutePath()
            }, durA + durB, progress, 82, 98);

        } finally {
            safeDelete(tempA); safeDelete(tempB); safeDelete(listFile);
        }
    }

    // ── Execute FFmpeg ─────────────────────────────────────────────────────────────

    private static void executeSync(String[]         args,
                                    double           expectedDurationSec,
                                    ProgressCallback progress,
                                    int              fromPct,
                                    int              toPct) throws Exception {

        final long expectedMs = Math.max(1L, (long)(expectedDurationSec * 1000.0));
        final int  span       = toPct - fromPct;
        final CountDownLatch                 latch      = new CountDownLatch(1);
        final AtomicReference<FFmpegSession> sessionRef = new AtomicReference<>();

        FFmpegKit.executeWithArgumentsAsync(
                args,
                session -> { sessionRef.set(session); latch.countDown(); },
                log    -> Log.v(TAG, "[ffmpeg] " + log.getMessage()),
                stats  -> {
                    if (stats == null) return;
                    long timeMs = (long) stats.getTime();
                    if (timeMs >= 0 && span > 0) {
                        int pct = (int) Math.min(toPct - 1,
                                fromPct + (int)(timeMs * span / expectedMs));
                        report(progress, pct);
                    }
                }
        );

        latch.await();
        FFmpegSession session = sessionRef.get();
        if (session == null) throw new IOException("FFmpeg session null after completion.");
        ReturnCode rc = session.getReturnCode();
        if (!ReturnCode.isSuccess(rc)) {
            Log.e(TAG, "FFmpeg FAILED rc=" + rc + "\n" + session.getOutput());
            throw new IOException("FFmpeg failed (rc=" + rc + "). See logcat.");
        }
    }

    // ── FFprobe ───────────────────────────────────────────────────────────────────

    private static double probeDuration(String inputPath) {
        try {
            MediaInformationSession s    = FFprobeKit.getMediaInformation(inputPath);
            MediaInformation        info = s.getMediaInformation();
            if (info != null) {
                String dur = info.getDuration();
                if (dur != null && !dur.isEmpty()) {
                    double d = Double.parseDouble(dur);
                    if (d > 0) return d;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "probeDuration: " + e.getMessage());
        }
        return 0;
    }

    // ── Path resolution ───────────────────────────────────────────────────────────

    public static String resolveInputPath(Context context, Uri uri) {
        if (uri == null) return null;
        if ("file".equals(uri.getScheme())) return uri.getPath();

        if ("content".equals(uri.getScheme())) {
            try (android.database.Cursor c = context.getContentResolver().query(
                    uri, new String[]{android.provider.MediaStore.Video.Media.DATA},
                    null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int col = c.getColumnIndex(android.provider.MediaStore.Video.Media.DATA);
                    if (col >= 0) {
                        String p = c.getString(col);
                        if (p != null && new File(p).exists()) return p;
                    }
                }
            } catch (Exception ignored) {}

            try {
                String saf = FFmpegKitConfig.getSafParameterForRead(context, uri);
                if (saf != null) return saf;
            } catch (Exception e) {
                Log.w(TAG, "getSafParameterForRead: " + e.getMessage());
            }
        }
        return null;
    }

    // ── Utilities ─────────────────────────────────────────────────────────────────

    private static String fmt(double sec) {
        return String.format("%.6f", sec);
    }

    private static void writeTextFile(File f, String content) throws IOException {
        try (FileWriter fw = new FileWriter(f)) { fw.write(content); }
    }

    private static void report(ProgressCallback cb, int pct) {
        if (cb != null) cb.onProgress(Math.max(0, Math.min(100, pct)));
    }

    public static void safeDelete(File f) {
        if (f != null && f.exists()) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    public static void clearTempFiles(Context context) {
        File[] files = context.getCacheDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith(".mp4") || n.endsWith(".mp3") || n.endsWith(".txt"))
                //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
    }
}