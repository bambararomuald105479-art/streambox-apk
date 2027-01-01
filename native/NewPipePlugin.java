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
    private static final OkHttpClient bootstrapClient = new OkHttpClient();
    private static final okhttp3.dnsoverhttps.DnsOverHttps dohDns;
    static {
        okhttp3.dnsoverhttps.DnsOverHttps d = null;
        try {
            d = new okhttp3.dnsoverhttps.DnsOverHttps.Builder()
                    .client(bootstrapClient)
                    .url(okhttp3.HttpUrl.get("https://cloudflare-dns.com/dns-query"))
                    .bootstrapDnsHosts(
                            java.net.InetAddress.getByAddress(new byte[]{1, 1, 1, 1}),
                            java.net.InetAddress.getByAddress(new byte[]{1, 0, 0, 1})
                    )
                    .build();
        } catch (Exception ignored) {}
        dohDns = d;
    }
    private static final OkHttpClient client = new OkHttpClient.Builder()
            .dns(dohDns != null ? dohDns : okhttp3.Dns.SYSTEM)
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build();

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
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(getContext(), android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(getActivity(), new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9002);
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
                ret.put("uploader_name", info.getUploaderName() != null ? info.getUploaderName() : "");
                ret.put("uploader_url", info.getUploaderUrl() != null ? info.getUploaderUrl() : "");
                ret.put("uploader_avatar", info.getUploaderAvatars() != null && !info.getUploaderAvatars().isEmpty() ? info.getUploaderAvatars().get(0).getUrl() : "");
                ret.put("formats", formats);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur NewPipe: " + e.getMessage());
            }
        }).start();
    }

    @PluginMethod
    public void playWithReferer(PluginCall call) {
        String url = call.getString("url", "");
        String referer = call.getString("referer", "");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(getContext(), android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(getActivity(), new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9002);
        }
        getActivity().runOnUiThread(() -> {
            try {
                android.app.Dialog dialog = new android.app.Dialog(getActivity(), android.R.style.Theme_Black_NoTitleBar_Fullscreen);
                androidx.media3.ui.PlayerView playerView = new androidx.media3.ui.PlayerView(getActivity());
                dialog.setContentView(playerView);

                java.util.Map<String, String> headers = new java.util.HashMap<>();
                headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                if (!referer.isEmpty()) headers.put("Referer", referer);

                androidx.media3.datasource.okhttp.OkHttpDataSource.Factory dsFactory =
                        new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(client)
                                .setDefaultRequestProperties(headers);

                androidx.media3.exoplayer.ExoPlayer player = new androidx.media3.exoplayer.ExoPlayer.Builder(getActivity())
                        .setMediaSourceFactory(new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dsFactory))
                        .build();

                playerView.setPlayer(player);
                player.setMediaItem(androidx.media3.common.MediaItem.fromUri(Uri.parse(url)));
                player.prepare();
                player.setPlayWhenReady(true);

                dialog.setOnDismissListener(d -> {
                    player.release();
                });
                dialog.show();
                call.resolve();
            } catch (Exception e) {
                call.reject("Erreur ExoPlayer: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void extractVideoFromEmbed(PluginCall call) {
        String embedUrl = call.getString("url", "");
        if (embedUrl.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        getActivity().runOnUiThread(() -> {
            try {
                final android.webkit.WebView wv = new android.webkit.WebView(getContext());
                wv.getSettings().setJavaScriptEnabled(true);
                wv.getSettings().setDomStorageEnabled(true);
                wv.getSettings().setMediaPlaybackRequiresUserGesture(false);
                wv.getSettings().setUserAgentString("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                final boolean[] done = {false};
                final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
                Runnable timeoutTask = () -> {
                    if (!done[0]) {
                        done[0] = true;
                        try { wv.destroy(); } catch (Exception ignored) {}
                        call.reject("Timeout extraction WebView");
                    }
                };
                handler.postDelayed(timeoutTask, 15000);
                wv.setWebViewClient(new android.webkit.WebViewClient() {
                    @Override
                    public android.webkit.WebResourceResponse shouldInterceptRequest(android.webkit.WebView view, android.webkit.WebResourceRequest request) {
                        String u = request.getUrl().toString();
                        if (!done[0] && (u.contains(".mp4") || u.contains(".m3u8")) && !u.contains("favicon")) {
                            done[0] = true;
                            handler.removeCallbacks(timeoutTask);
                            handler.post(() -> {
                                try { wv.destroy(); } catch (Exception ignored) {}
                                JSObject ret = new JSObject();
                                ret.put("url", u);
                                call.resolve(ret);
                            });
                        }
                        return super.shouldInterceptRequest(view, request);
                    }
                });
                java.util.Map<String, String> hdrs = new java.util.HashMap<>();
                hdrs.put("Referer", "https://anime-sama.fr/");
                wv.loadUrl(embedUrl, hdrs);
            } catch (Exception e) {
                call.reject("Erreur WebView: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void getChannel(PluginCall call) {
        String url = call.getString("url", "");
        if (url.isEmpty()) {
            call.reject("URL chaîne manquante");
            return;
        }
        new Thread(() -> {
            try {
                ensureInit();
                org.schabi.newpipe.extractor.channel.ChannelInfo ch = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(url);
                JSObject ret = new JSObject();
                ret.put("name", ch.getName() != null ? ch.getName() : "");
                ret.put("url", ch.getUrl() != null ? ch.getUrl() : url);
                ret.put("subscribers", ch.getSubscriberCount());
                ret.put("avatar", ch.getAvatars() != null && !ch.getAvatars().isEmpty() ? ch.getAvatars().get(0).getUrl() : "");
                ret.put("banner", ch.getBanners() != null && !ch.getBanners().isEmpty() ? ch.getBanners().get(0).getUrl() : "");
                JSArray videos = new JSArray();
                for (org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo tab : ch.getTabs() != null ? java.util.Collections.<org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo>emptyList() : java.util.Collections.<org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo>emptyList()) {}
                if (ch.getTabs() != null) {
                    for (org.schabi.newpipe.extractor.linkhandler.ListLinkHandler tabHandler : ch.getTabs()) {
                        try {
                            org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo tabInfo = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(org.schabi.newpipe.extractor.ServiceList.YouTube, tabHandler);
                            for (org.schabi.newpipe.extractor.InfoItem item : tabInfo.getRelatedItems()) {
                                if (item instanceof org.schabi.newpipe.extractor.stream.StreamInfoItem) {
                                    org.schabi.newpipe.extractor.stream.StreamInfoItem si = (org.schabi.newpipe.extractor.stream.StreamInfoItem) item;
                                    JSObject v = new JSObject();
                                    v.put("title", si.getName());
                                    v.put("url", si.getUrl());
                                    v.put("channel", ch.getName());
                                    v.put("thumbnail", si.getThumbnails() != null && !si.getThumbnails().isEmpty() ? si.getThumbnails().get(0).getUrl() : "");
                                    videos.put(v);
                                }
                            }
                            if (videos.length() > 0) break;
                        } catch (Exception ignored) {}
                    }
                }
                ret.put("videos", videos);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur chaîne: " + e.getMessage());
            }
        }).start();
    }

    @PluginMethod
    public void downloadCompressed(PluginCall call) {
        String url = call.getString("url", "");
        String filename = call.getString("filename", "anime_720p.mp4");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(getContext(), android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(getActivity(), new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9002);
        }
        new Thread(() -> {
            java.io.File cacheDir = getContext().getCacheDir();
            java.io.File tempIn = new java.io.File(cacheDir, "sb_raw_" + System.currentTimeMillis() + ".mp4");
            java.io.File tempOut = new java.io.File(cacheDir, "sb_cmp_" + System.currentTimeMillis() + ".mp4");
            try {
                emitProgress(filename, 5);
                okhttp3.Request.Builder reqB = new okhttp3.Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                if (!referer.isEmpty()) reqB.header("Referer", referer);
                okhttp3.Request req = reqB.build();
                try (okhttp3.Response res = client.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        call.reject("HTTP " + res.code());
                        return;
                    }
                    long total = res.body().contentLength();
                    try (java.io.InputStream is = res.body().byteStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(tempIn)) {
                        byte[] buf = new byte[16384];
                        int len;
                        long received = 0;
                        int lastPct = 5;
                        while ((len = is.read(buf)) != -1) {
                            fos.write(buf, 0, len);
                            received += len;
                            if (total > 0) {
                                int pct = 5 + (int) ((received * 55L) / total);
                                if (pct >= lastPct + 5) {
                                    lastPct = pct;
                                    emitProgress(filename, pct);
                                }
                            }
                        }
                    }
                }
                emitProgress(filename, 65);
                String cmd = String.format("-y -i \"%s\" -vf \"scale=-2:720\" -c:v libx264 -preset veryfast -crf 26 -c:a aac -b:a 128k \"%s\"",
                        tempIn.getAbsolutePath(), tempOut.getAbsolutePath());
                com.arthenica.ffmpegkit.FFmpegSession session = com.arthenica.ffmpegkit.FFmpegKit.execute(cmd);
                if (!com.arthenica.ffmpegkit.ReturnCode.isSuccess(session.getReturnCode())) {
                    call.reject("Erreur compression FFmpeg");
                    return;
                }
                emitProgress(filename, 95);
                saveFileToDownloads(tempOut, filename, "video/mp4");
                emitProgress(filename, 100);
                JSObject ret = new JSObject();
                ret.put("started", true);
                ret.put("path", filename);
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Erreur compression: " + e.getMessage());
            } finally {
                tempIn.delete();
                tempOut.delete();
            }
        }).start();
    }

    @PluginMethod
    public void download(PluginCall call) {
        String url = call.getString("url", "");
        String audioUrl = call.getString("audioUrl", "");
        String referer = call.getString("referer", "");
        String filename = call.getString("filename", "streambox_video.mp4");
        if (url.isEmpty()) {
            call.reject("URL manquante");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(getContext(), android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(getActivity(), new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9002);
        }
        new Thread(() -> {
            android.os.PowerManager.WakeLock wl = null;
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wl = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "StreamBox::DownloadWakeLock");
                    wl.acquire(30 * 60 * 1000L);
                }
                android.content.Intent svcIntent = new android.content.Intent(getContext(), DownloadService.class);
                svcIntent.putExtra("title", filename);
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    getContext().startForegroundService(svcIntent);
                } else {
                    getContext().startService(svcIntent);
                }
                emitProgress(filename, 0);
                if (url.contains(".m3u8")) {
                    boolean audioOnly = filename.endsWith(".m4a") || filename.endsWith(".mp3");
                    java.util.List<String> segments = resolveHlsSegments(url, audioOnly);
                    if (segments.isEmpty()) {
                        call.reject("Aucun segment HLS trouvé");
                        return;
                    }
                    java.util.List<String> audioSegments = audioOnly ? new java.util.ArrayList<>() : resolveHlsSegments(url, true);
                    boolean hasSeparateAudio = !audioOnly && !audioSegments.isEmpty() && !audioSegments.equals(segments);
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
                                for (String seg : audioSegments) {
                                    downloadToStream(seg, aFos);
                                    doneSteps++;
                                    emitProgress(filename, (doneSteps * 95) / Math.max(1, totalSteps));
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
                okhttp3.Request.Builder reqB = new okhttp3.Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                if (!referer.isEmpty()) reqB.header("Referer", referer);
                okhttp3.Request req = reqB.build();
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
                updateDownloadNotification(filename, 0, true, true);
                call.reject("Erreur téléchargement: " + e.getMessage());
            } finally {
                try { getContext().stopService(new android.content.Intent(getContext(), DownloadService.class)); } catch (Exception ignored) {}
                if (wl != null && wl.isHeld()) {
                    try { wl.release(); } catch (Exception ignored) {}
                }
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
        updateDownloadNotification(filename, pct, pct >= 100, false);
    }

    private void updateDownloadNotification(String filename, int pct, boolean done, boolean error) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "streambox_downloads";
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = nm.getNotificationChannel(channelId);
                if (ch == null) {
                    ch = new android.app.NotificationChannel(channelId, "Téléchargements StreamBox", android.app.NotificationManager.IMPORTANCE_LOW);
                    nm.createNotificationChannel(ch);
                }
            }
            android.app.Notification.Builder nb = (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                    ? new android.app.Notification.Builder(getContext(), channelId)
                    : new android.app.Notification.Builder(getContext());
            nb.setSmallIcon(android.R.drawable.stat_sys_download)
              .setContentTitle(filename);
            if (error) {
                nb.setSmallIcon(android.R.drawable.stat_notify_error)
                  .setContentText("❌ Échec du téléchargement")
                  .setOngoing(false)
                  .setProgress(0, 0, false);
            } else if (done) {
                nb.setSmallIcon(android.R.drawable.stat_sys_download_done)
                  .setContentText("✅ Téléchargement terminé")
                  .setOngoing(false)
                  .setProgress(0, 0, false);
            } else {
                nb.setContentText("Téléchargement en cours... " + (pct >= 0 ? pct + "%" : ""))
                  .setOngoing(true)
                  .setProgress(100, Math.max(0, pct), pct < 0);
            }
            int notifId = (done || error) ? Math.abs(filename.hashCode()) : 9001;
            nm.notify(notifId, nb.build());
        } catch (Exception ignored) {}
    }

    private void downloadToStream(String segUrl, java.io.OutputStream out) throws IOException {
        IOException lastErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            okhttp3.Request segReq = new okhttp3.Request.Builder()
                    .url(segUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                    .build();
            try (okhttp3.Response segRes = client.newCall(segReq).execute()) {
                if (segRes.isSuccessful() && segRes.body() != null) {
                    try (java.io.InputStream is = segRes.body().byteStream()) {
                        byte[] buf = new byte[16384];
                        int len;
                        while ((len = is.read(buf)) != -1) {
                            out.write(buf, 0, len);
                        }
                    }
                    return;
                }
            } catch (IOException e) {
                lastErr = e;
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
        }
        if (lastErr != null) throw lastErr;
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
        String cmd = String.format("-y -i \"%s\" -i \"%s\" -c copy -shortest \"%s\"",
                videoFile.getAbsolutePath(), audioFile.getAbsolutePath(), outFile.getAbsolutePath());
        com.arthenica.ffmpegkit.FFmpegSession session = com.arthenica.ffmpegkit.FFmpegKit.execute(cmd);
        if (!com.arthenica.ffmpegkit.ReturnCode.isSuccess(session.getReturnCode())) {
            throw new IOException("FFmpeg error: " + session.getFailStackTrace());
        }
    }
}
