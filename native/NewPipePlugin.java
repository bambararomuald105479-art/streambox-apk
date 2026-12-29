package com.streambox.app;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

@CapacitorPlugin(name = "NewPipe")
public class NewPipePlugin extends Plugin {
    private static boolean initialized = false;
    private static final OkHttpClient client = new OkHttpClient();

    private static synchronized void ensureInit() {
        if (initialized) return;
        NewPipe.init(new Downloader() {
            @Override
            public Response execute(Request request) throws IOException, ReCaptchaException {
                okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url(request.url());
                for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
                    for (String val : entry.getValue()) {
                        builder.addHeader(entry.getKey(), val);
                    }
                }
                if ("POST".equalsIgnoreCase(request.httpMethod())) {
                    byte[] data = request.dataToSend() != null ? request.dataToSend() : new byte[0];
                    builder.post(RequestBody.create(data));
                } else {
                    builder.get();
                }
                try (okhttp3.Response res = client.newCall(builder.build()).execute()) {
                    String body = res.body() != null ? res.body().string() : "";
                    return new Response(res.code(), res.message(), res.headers().toMultimap(), body, res.request().url().toString());
                }
            }
        });
        initialized = true;
    }

    @PluginMethod
    public void getStreams(PluginCall call) {
        String url = call.getString("url", "");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        new Thread(() -> {
            try {
                ensureInit();
                StreamInfo info = StreamInfo.getInfo(url);
                JSObject ret = new JSObject();
                JSArray formats = new JSArray();
                String bestVideo = "";
                for (VideoStream vs : info.getVideoStreams()) {
                    if (vs.getContent() != null && !vs.getContent().isEmpty()) {
                        if (bestVideo.isEmpty() || "720p".equals(vs.getResolution()) || "360p".equals(vs.getResolution())) {
                            bestVideo = vs.getContent();
                        }
                        JSObject f = new JSObject();
                        f.put("quality", vs.getResolution() != null ? vs.getResolution() : "MP4");
                        f.put("ext", vs.getFormat() != null ? vs.getFormat().getSuffix() : "mp4");
                        f.put("url", vs.getContent());
                        formats.put(f);
                    }
                }
                if (bestVideo.isEmpty() && info.getHlsUrl() != null && !info.getHlsUrl().isEmpty()) {
                    bestVideo = info.getHlsUrl();
                }
                String bestMp4VideoOnly = "";
                for (VideoStream vs : info.getVideoOnlyStreams()) {
                    if (vs.getContent() != null && !vs.getContent().isEmpty()) {
                        String suffix = vs.getFormat() != null ? vs.getFormat().getSuffix() : "";
                        if ("mp4".equalsIgnoreCase(suffix)) {
                            if (bestMp4VideoOnly.isEmpty() || "720p".equals(vs.getResolution()) || "480p".equals(vs.getResolution()) || "360p".equals(vs.getResolution())) {
                                bestMp4VideoOnly = vs.getContent();
                                if ("720p".equals(vs.getResolution())) break;
                            }
                        }
                    }
                }
                if (bestVideo.isEmpty()) {
                    for (VideoStream vs : info.getVideoOnlyStreams()) {
                        if (vs.getContent() != null && !vs.getContent().isEmpty()) {
                            if (bestVideo.isEmpty() || "720p".equals(vs.getResolution())) {
                                bestVideo = vs.getContent();
                            }
                            JSObject f = new JSObject();
                            f.put("quality", (vs.getResolution() != null ? vs.getResolution() : "HD") + " (no-audio)");
                            f.put("ext", vs.getFormat() != null ? vs.getFormat().getSuffix() : "mp4");
                            f.put("url", vs.getContent());
                            formats.put(f);
                        }
                    }
                }
                String bestAudio = "";
                for (AudioStream as : info.getAudioStreams()) {
                    if (as.getContent() != null && !as.getContent().isEmpty()) {
                        String suffix = as.getFormat() != null ? as.getFormat().getSuffix() : "";
                        if (bestAudio.isEmpty() || "m4a".equalsIgnoreCase(suffix) || "mp4".equalsIgnoreCase(suffix)) {
                            bestAudio = as.getContent();
                            if ("m4a".equalsIgnoreCase(suffix) || "mp4".equalsIgnoreCase(suffix)) break;
                        }
                    }
                }
                if (bestVideo.isEmpty() && bestAudio.isEmpty()) {
                    call.reject("0 flux (muxed=" + info.getVideoStreams().size() + ", videoOnly=" + info.getVideoOnlyStreams().size() + ", audio=" + info.getAudioStreams().size() + ")");
                    return;
                }
                ret.put("direct_url", bestVideo);
                ret.put("mp4_video_url", bestMp4VideoOnly);
                ret.put("audio_url", bestAudio);
                ret.put("formats", formats);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur NewPipe: " + e.getMessage());
            }
        }).start();
    }

    @PluginMethod
    public void download(PluginCall call) {
        String url = call.getString("url", "");
        String audioUrl = call.getString("audioUrl", "");
        String filename = call.getString("filename", "streambox_video.mp4");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        new Thread(() -> {
            try {
                if (url.contains(".m3u8")) {
                    boolean audioOnly = filename.endsWith(".m4a") || filename.endsWith(".mp3");
                    java.util.List<String> segments = resolveHlsSegments(url, audioOnly);
                    if (segments.isEmpty()) {
                        call.reject("Aucun segment HLS trouvé");
                        return;
                    }
                    java.util.List<String> audioSegments = (audioOnly || !audioUrl.isEmpty()) ? new java.util.ArrayList<>() : resolveHlsSegments(url, true);
                    boolean hasSeparateAudio = !audioOnly && (!audioUrl.isEmpty() || (!audioSegments.isEmpty() && !audioSegments.equals(segments)));
                    java.io.File cacheDir = getContext().getCacheDir();
                    java.io.File tempVid = new java.io.File(cacheDir, "sb_vid_" + System.currentTimeMillis() + ".mp4");
                    java.io.File tempAud = new java.io.File(cacheDir, "sb_aud_" + System.currentTimeMillis() + ".m4a");
                    java.io.File tempOut = new java.io.File(cacheDir, "sb_out_" + System.currentTimeMillis() + ".mp4");
                    try {
                        int totalSteps = segments.size() + (hasSeparateAudio ? audioSegments.size() : 0);
                        int doneSteps = 0;
                        try (java.io.FileOutputStream vFos = new java.io.FileOutputStream(tempVid)) {
                            for (String seg : segments) {
                                downloadToStream(seg, vFos);
                                doneSteps++;
                                emitProgress(filename, (doneSteps * 95) / Math.max(1, totalSteps));
                            }
                        }
                        java.io.File finalSource = tempVid;
                        if (hasSeparateAudio) {
                            try (java.io.FileOutputStream aFos = new java.io.FileOutputStream(tempAud)) {
                                if (!audioUrl.isEmpty()) {
                                    downloadToStream(audioUrl, aFos);
                                } else {
                                    for (String seg : audioSegments) {
                                        downloadToStream(seg, aFos);
                                        doneSteps++;
                                        emitProgress(filename, (doneSteps * 95) / Math.max(1, totalSteps));
                                    }
                                }
                            }
                            try {
                                muxVideoAndAudio(tempVid, tempAud, tempOut);
                                finalSource = tempOut;
                            } catch (Exception muxErr) {
                                finalSource = tempVid;
                            }
                        }
                        saveFileToDownloads(finalSource, filename, audioOnly ? "audio/mp4" : "video/mp4");
                        emitProgress(filename, 100);
                    } finally {
                        tempVid.delete();
                        tempAud.delete();
                        tempOut.delete();
                    }
                    JSObject ret = new JSObject();
                    ret.put("started", true);
                    ret.put("path", filename);
                    call.resolve(ret);
                    return;
                }
                okhttp3.Request req = new okhttp3.Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                        .build();
                if (!audioUrl.isEmpty() && !filename.endsWith(".m4a") && !filename.endsWith(".mp3")) {
                    java.io.File cacheDir = getContext().getCacheDir();
                    java.io.File tempVid = new java.io.File(cacheDir, "sb_vid_" + System.currentTimeMillis() + ".mp4");
                    java.io.File tempAud = new java.io.File(cacheDir, "sb_aud_" + System.currentTimeMillis() + ".m4a");
                    java.io.File tempOut = new java.io.File(cacheDir, "sb_out_" + System.currentTimeMillis() + ".mp4");
                    try {
                        emitProgress(filename, 10);
                        try (java.io.FileOutputStream vFos = new java.io.FileOutputStream(tempVid)) {
                            downloadToStream(url, vFos);
                        }
                        emitProgress(filename, 50);
                        try (java.io.FileOutputStream aFos = new java.io.FileOutputStream(tempAud)) {
                            downloadToStream(audioUrl, aFos);
                        }
                        emitProgress(filename, 85);
                        muxVideoAndAudio(tempVid, tempAud, tempOut);
                        emitProgress(filename, 95);
                        saveFileToDownloads(tempOut, filename, "video/mp4");
                        emitProgress(filename, 100);
                    } finally {
                        tempVid.delete();
                        tempAud.delete();
                        tempOut.delete();
                    }
                    JSObject ret = new JSObject();
                    ret.put("started", true);
                    ret.put("path", filename);
                    call.resolve(ret);
                    return;
                }
                try (okhttp3.Response res = client.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        call.reject("HTTP " + res.code());
                        return;
                    }
                    long total = res.body().contentLength();
                    java.io.OutputStream fos;
                    String savedPath = filename;
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        android.content.ContentValues cv = new android.content.ContentValues();
                        cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, filename);
                        cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, filename.endsWith(".m4a") ? "audio/mp4" : "video/mp4");
                        cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                        android.net.Uri uri = getContext().getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                        if (uri == null) {
                            call.reject("Impossible de créer le fichier dans Téléchargements");
                            return;
                        }
                        fos = getContext().getContentResolver().openOutputStream(uri);
                    } else {
                        java.io.File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                        if (!dir.exists()) dir.mkdirs();
                        java.io.File outFile = new java.io.File(dir, filename);
                        savedPath = outFile.getAbsolutePath();
                        fos = new java.io.FileOutputStream(outFile);
                    }
                    try (java.io.InputStream is = res.body().byteStream();
                         java.io.OutputStream out = fos) {
                        byte[] buf = new byte[16384];
                        int len;
                        long received = 0;
                        int lastPct = -1;
                        while ((len = is.read(buf)) != -1) {
                            out.write(buf, 0, len);
                            received += len;
                            if (total > 0) {
                                int pct = (int) ((received * 100L) / total);
                                if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                    lastPct = pct;
                                    JSObject prog = new JSObject();
                                    prog.put("filename", filename);
                                    prog.put("progress", pct);
                                    prog.put("kb", received / 1024);
                                    notifyListeners("downloadProgress", prog);
                                }
                            } else if (received % (256 * 1024) < 16384) {
                                JSObject prog = new JSObject();
                                prog.put("filename", filename);
                                prog.put("progress", -1);
                                prog.put("kb", received / 1024);
                                notifyListeners("downloadProgress", prog);
                            }
                        }
                    }
                    JSObject ret = new JSObject();
                    ret.put("started", true);
                    ret.put("path", savedPath);
                    call.resolve(ret);
                }
            } catch (Exception e) {
                call.reject("Erreur téléchargement: " + e.getMessage());
            }
        }).start();
    }

    private java.util.List<String> resolveHlsSegments(String m3u8Url, boolean audioOnly) throws IOException {
        okhttp3.Request req = new okhttp3.Request.Builder()
                .url(m3u8Url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                .build();
        String body;
        String finalUrl;
        try (okhttp3.Response res = client.newCall(req).execute()) {
            if (!res.isSuccessful() || res.body() == null) return new java.util.ArrayList<>();
            body = res.body().string();
            finalUrl = res.request().url().toString();
        }
        String[] lines = body.split("\\r?\\n");
        if (audioOnly && body.contains("TYPE=AUDIO")) {
            String bestAudioUri = "";
            for (String line : lines) {
                line = line.trim();
                if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO")) {
                    int uIdx = line.indexOf("URI=\"");
                    if (uIdx >= 0) {
                        int endIdx = line.indexOf("\"", uIdx + 5);
                        if (endIdx > uIdx + 5) {
                            String uri = resolveUrl(finalUrl, line.substring(uIdx + 5, endIdx));
                            if (bestAudioUri.isEmpty() || line.contains("mp4a")) {
                                bestAudioUri = uri;
                            }
                        }
                    }
                }
            }
            if (!bestAudioUri.isEmpty()) {
                return resolveHlsSegments(bestAudioUri, false);
            }
        }
        if (body.contains("#EXT-X-STREAM-INF")) {
            String bestVariant = "";
            String bestAvcVariant = "";
            boolean nextIsAvc = false;
            for (String line : lines) {
                line = line.trim();
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    nextIsAvc = line.contains("avc1");
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    String vUrl = resolveUrl(finalUrl, line);
                    bestVariant = vUrl;
                    if (nextIsAvc) bestAvcVariant = vUrl;
                }
            }
            String chosen = !bestAvcVariant.isEmpty() ? bestAvcVariant : bestVariant;
            if (!chosen.isEmpty()) {
                return resolveHlsSegments(chosen, false);
            }
        }
        java.util.List<String> segs = new java.util.ArrayList<>();
        for (String line : lines) {
            line = line.trim();
            if (line.startsWith("#EXT-X-MAP:")) {
                int uIdx = line.indexOf("URI=\"");
                if (uIdx >= 0) {
                    int endIdx = line.indexOf("\"", uIdx + 5);
                    if (endIdx > uIdx + 5) {
                        segs.add(resolveUrl(finalUrl, line.substring(uIdx + 5, endIdx)));
                    }
                }
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                segs.add(resolveUrl(finalUrl, line));
            }
        }
        return segs;
    }

    private String resolveUrl(String base, String rel) {
        try {
            return new java.net.URL(new java.net.URL(base), rel).toString();
        } catch (Exception e) {
            return rel;
        }
    }

    private void emitProgress(String filename, int pct) {
        JSObject prog = new JSObject();
        prog.put("filename", filename);
        prog.put("progress", pct);
        notifyListeners("downloadProgress", prog);
    }

    private void downloadToStream(String segUrl, java.io.OutputStream out) throws IOException {
        okhttp3.Request segReq = new okhttp3.Request.Builder()
                .url(segUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                .build();
        try (okhttp3.Response segRes = client.newCall(segReq).execute()) {
            if (segRes.isSuccessful() && segRes.body() != null) {
                out.write(segRes.body().bytes());
            }
        }
    }

    private void saveFileToDownloads(java.io.File src, String filename, String mime) throws IOException {
        java.io.OutputStream fos;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, filename);
            cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri uri = getContext().getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IOException("Impossible de créer le fichier dans Téléchargements");
            fos = getContext().getContentResolver().openOutputStream(uri);
        } else {
            java.io.File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists()) dir.mkdirs();
            fos = new java.io.FileOutputStream(new java.io.File(dir, filename));
        }
        try (java.io.InputStream is = new java.io.FileInputStream(src); java.io.OutputStream out = fos) {
            byte[] buf = new byte[16384];
            int len;
            while ((len = is.read(buf)) != -1) out.write(buf, 0, len);
        }
    }

    private void muxVideoAndAudio(java.io.File videoFile, java.io.File audioFile, java.io.File outFile) throws IOException {
        android.media.MediaExtractor vEx = new android.media.MediaExtractor();
        android.media.MediaExtractor aEx = new android.media.MediaExtractor();
        android.media.MediaMuxer muxer = new android.media.MediaMuxer(outFile.getAbsolutePath(), android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        try {
            vEx.setDataSource(videoFile.getAbsolutePath());
            aEx.setDataSource(audioFile.getAbsolutePath());
            int vTrack = -1, aTrack = -1, muxV = -1, muxA = -1;
            for (int i = 0; i < vEx.getTrackCount(); i++) {
                android.media.MediaFormat fmt = vEx.getTrackFormat(i);
                String mime = fmt.getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    vEx.selectTrack(i);
                    vTrack = i;
                    muxV = muxer.addTrack(fmt);
                    break;
                }
            }
            for (int i = 0; i < aEx.getTrackCount(); i++) {
                android.media.MediaFormat fmt = aEx.getTrackFormat(i);
                String mime = fmt.getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    aEx.selectTrack(i);
                    aTrack = i;
                    muxA = muxer.addTrack(fmt);
                    break;
                }
            }
            muxer.start();
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(1024 * 1024);
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            if (vTrack >= 0) {
                long lastVPts = -1;
                while (true) {
                    int sz = vEx.readSampleData(buf, 0);
                    if (sz < 0) break;
                    long pts = vEx.getSampleTime();
                    if (pts <= lastVPts) pts = lastVPts + 1;
                    lastVPts = pts;
                    info.offset = 0;
                    info.size = sz;
                    info.presentationTimeUs = pts;
                    info.flags = vEx.getSampleFlags();
                    muxer.writeSampleData(muxV, buf, info);
                    vEx.advance();
                }
            }
            if (aTrack >= 0) {
                long lastAPts = -1;
                while (true) {
                    int sz = aEx.readSampleData(buf, 0);
                    if (sz < 0) break;
                    long pts = aEx.getSampleTime();
                    if (pts <= lastAPts) pts = lastAPts + 1;
                    lastAPts = pts;
                    info.offset = 0;
                    info.size = sz;
                    info.presentationTimeUs = pts;
                    info.flags = aEx.getSampleFlags();
                    muxer.writeSampleData(muxA, buf, info);
                    aEx.advance();
                }
            }
        } finally {
            try { muxer.stop(); muxer.release(); } catch (Exception ignored) {}
            try { vEx.release(); } catch (Exception ignored) {}
            try { aEx.release(); } catch (Exception ignored) {}
        }
    }
}
